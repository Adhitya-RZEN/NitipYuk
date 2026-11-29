package id.nitipyuk.server.attachment;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import id.nitipyuk.server.persistence.IdempotencyConflictException;
import id.nitipyuk.server.persistence.IdempotencyResult;
import id.nitipyuk.server.persistence.IdempotencyStore;
import id.nitipyuk.server.persistence.OperationIdentity;
import id.nitipyuk.server.persistence.SqliteDatabase;
import id.nitipyuk.server.persistence.WriteCoordinator;
import id.nitipyuk.shared.protocol.ProtocolErrorCode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Persists one authorized, integrity-checked receipt per order. Does no network or UI work. */
public final class AttachmentService {
    private static final String UPLOAD_ACTION = "ATTACHMENT_UPLOAD";
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();

    private final SqliteDatabase database;
    private final WriteCoordinator writes;
    private final IdempotencyStore operations;
    private final Clock clock;

    public AttachmentService(SqliteDatabase database, WriteCoordinator writes, IdempotencyStore operations) {
        this(database, writes, operations, Clock.systemUTC());
    }

    public AttachmentService(
            SqliteDatabase database, WriteCoordinator writes, IdempotencyStore operations, Clock clock) {
        this.database = Objects.requireNonNull(database, "database");
        this.writes = Objects.requireNonNull(writes, "writes");
        this.operations = Objects.requireNonNull(operations, "operations");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Validates complete bytes and their digest before the database write lock is acquired.
     * The supplied JSON is the exact action payload used to bind the operation ID to this attempt.
     */
    public UploadOutcome upload(
            UUID actorId,
            UUID operationId,
            byte[] canonicalPayloadJson,
            UUID orderId,
            String contentType,
            String expectedSha256,
            byte[] content) throws SQLException, IdempotencyConflictException {
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(canonicalPayloadJson, "canonicalPayloadJson");
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(content, "content");

        byte[] safeContent = content.clone();
        validatePayload(canonicalPayloadJson, orderId, contentType, expectedSha256, safeContent.length);
        ReceiptValidator.Validated validated = ReceiptValidator.validate(contentType, expectedSha256, safeContent);
        OperationIdentity identity;
        try {
            identity = OperationIdentity.forCanonicalPayload(actorId, operationId, UPLOAD_ACTION, canonicalPayloadJson);
        } catch (IllegalArgumentException invalidPayload) {
            throw new AttachmentFailure(ProtocolErrorCode.INVALID_REQUEST);
        }
        byte[] bytes = validated.bytes();
        long timestamp = clock.millis();
        if (timestamp < 0) {
            throw new SQLException("Attachment timestamp must not precede the Unix epoch");
        }

        IdempotencyResult stored = operations.execute(identity, connection -> {
            OrderAccess order = findOrder(connection, orderId);
            if (order == null) {
                return rejection(ProtocolErrorCode.NOT_FOUND);
            }
            if (!actorId.equals(order.runnerId())) {
                return rejection(actorId.equals(order.requesterId())
                        ? ProtocolErrorCode.FORBIDDEN : ProtocolErrorCode.NOT_FOUND);
            }
            if (!"PURCHASING".equals(order.status()) && !"DELIVERING".equals(order.status())) {
                return rejection(ProtocolErrorCode.INVALID_TRANSITION);
            }
            if (receiptExists(connection, orderId)) {
                return rejection(ProtocolErrorCode.VERSION_CONFLICT);
            }

            UUID attachmentId = UUID.randomUUID();
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO attachments(id, order_id, uploader_id, content_type, size_bytes, sha256, content, created_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                    """)) {
                statement.setString(1, attachmentId.toString());
                statement.setString(2, orderId.toString());
                statement.setString(3, actorId.toString());
                statement.setString(4, contentType);
                statement.setLong(5, bytes.length);
                statement.setString(6, validated.sha256());
                statement.setBytes(7, bytes);
                statement.setLong(8, timestamp);
                statement.executeUpdate();
            }
            return committed(metadata(attachmentId, orderId, contentType, bytes.length,
                    validated.sha256(), timestamp));
        });
        return parseOutcome(stored);
    }

    /** Reads one participant-authorized receipt and closes the SQLite connection before returning. */
    public Optional<Download> download(UUID actorId, UUID orderId) throws SQLException {
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(orderId, "orderId");
        Download row;
        try (Connection connection = database.openConnection();
                PreparedStatement statement = connection.prepareStatement("""
                        SELECT o.requester_id, o.runner_id,
                               a.id AS attachment_id, a.content_type, a.size_bytes, a.sha256,
                               a.content, a.created_at_ms
                        FROM orders o
                        LEFT JOIN attachments a ON a.order_id = o.id
                        WHERE o.id = ?
                        """)) {
            statement.setString(1, orderId.toString());
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return Optional.empty();
                }
                String requester = result.getString("requester_id");
                String runner = result.getString("runner_id");
                if (!actorId.toString().equals(requester)
                        && (runner == null || !actorId.toString().equals(runner))) {
                    return Optional.empty();
                }
                String attachmentId = result.getString("attachment_id");
                if (attachmentId == null) {
                    return Optional.empty();
                }
                byte[] bytes = result.getBytes("content");
                if (bytes == null) {
                    throw new SQLException("Stored receipt content is missing");
                }
                try {
                    row = new Download(UUID.fromString(attachmentId), orderId,
                            result.getString("content_type"), result.getLong("size_bytes"),
                            result.getString("sha256"), bytes, result.getLong("created_at_ms"));
                } catch (IllegalArgumentException malformedRow) {
                    throw new SQLException("Stored receipt metadata is malformed", malformedRow);
                }
            }
        }

        if (row.content().length != row.sizeBytes() || !isDigest(row.sha256(), row.content())) {
            throw new SQLException("Stored receipt integrity check failed");
        }
        return Optional.of(row);
    }

    private static void validatePayload(byte[] payloadJson, UUID orderId, String contentType,
            String sha256, int contentLength) {
        if (payloadJson.length == 0 || payloadJson.length > 16 * 1024) {
            throw new AttachmentFailure(ProtocolErrorCode.INVALID_REQUEST);
        }
        final JsonObject payload;
        try {
            JsonElement parsed = JsonParser.parseString(new String(payloadJson, StandardCharsets.UTF_8));
            if (!parsed.isJsonObject()) {
                throw new IllegalArgumentException("Expected object");
            }
            payload = parsed.getAsJsonObject();
        } catch (RuntimeException invalid) {
            throw new AttachmentFailure(ProtocolErrorCode.INVALID_REQUEST);
        }
        if (!payload.keySet().equals(java.util.Set.of("orderId", "size", "contentType", "sha256"))
                || !string(payload, "orderId", orderId.toString())
                || !string(payload, "contentType", contentType)
                || !string(payload, "sha256", sha256)) {
            throw new AttachmentFailure(ProtocolErrorCode.INVALID_REQUEST);
        }
        JsonElement size = payload.get("size");
        if (size == null || !size.isJsonPrimitive() || !size.getAsJsonPrimitive().isNumber()
                || !Long.toString(contentLength).equals(size.getAsString())) {
            throw new AttachmentFailure(ProtocolErrorCode.INVALID_REQUEST);
        }
    }

    private static boolean string(JsonObject object, String name, String expected) {
        JsonElement value = object.get(name);
        return value != null && value.isJsonPrimitive() && value.getAsJsonPrimitive().isString()
                && expected != null && expected.equals(value.getAsString());
    }

    private static OrderAccess findOrder(Connection connection, UUID orderId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT requester_id, runner_id, status FROM orders WHERE id = ?")) {
            statement.setString(1, orderId.toString());
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? new OrderAccess(UUID.fromString(result.getString("requester_id")),
                        uuidOrNull(result.getString("runner_id")), result.getString("status")) : null;
            }
        }
    }

    private static UUID uuidOrNull(String value) throws SQLException {
        if (value == null) {
            return null;
        }
        try {
            return UUID.fromString(value);
        } catch (IllegalArgumentException malformed) {
            throw new SQLException("Stored order identity is malformed", malformed);
        }
    }

    private static boolean receiptExists(Connection connection, UUID orderId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT 1 FROM attachments WHERE order_id = ?")) {
            statement.setString(1, orderId.toString());
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private static byte[] committed(JsonObject result) {
        JsonObject outcome = new JsonObject();
        outcome.addProperty("state", "COMMITTED");
        outcome.add("result", result);
        return GSON.toJson(outcome).getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] rejection(ProtocolErrorCode code) {
        JsonObject outcome = new JsonObject();
        outcome.addProperty("state", "REJECTED");
        outcome.addProperty("errorCode", code.name());
        return GSON.toJson(outcome).getBytes(StandardCharsets.UTF_8);
    }

    private static JsonObject metadata(UUID attachmentId, UUID orderId, String contentType, long size,
            String sha256, long timestamp) {
        JsonObject result = new JsonObject();
        result.addProperty("attachmentId", attachmentId.toString());
        result.addProperty("orderId", orderId.toString());
        result.addProperty("contentType", contentType);
        result.addProperty("size", size);
        result.addProperty("sha256", sha256);
        result.addProperty("createdAtMs", timestamp);
        return result;
    }

    private static UploadOutcome parseOutcome(IdempotencyResult stored) throws SQLException {
        try {
            JsonObject outcome = JsonParser.parseString(new String(stored.resultJson(), StandardCharsets.UTF_8))
                    .getAsJsonObject();
            String state = outcome.get("state").getAsString();
            if ("REJECTED".equals(state)) {
                return new UploadOutcome(false, stored.replayed(), null,
                        ProtocolErrorCode.valueOf(outcome.get("errorCode").getAsString()));
            }
            if (!"COMMITTED".equals(state)) {
                throw new IllegalStateException("Unknown stored attachment outcome");
            }
            JsonObject result = outcome.getAsJsonObject("result");
            Metadata metadata = new Metadata(
                    UUID.fromString(result.get("attachmentId").getAsString()),
                    UUID.fromString(result.get("orderId").getAsString()),
                    result.get("contentType").getAsString(), result.get("size").getAsLong(),
                    result.get("sha256").getAsString(), result.get("createdAtMs").getAsLong());
            return new UploadOutcome(true, stored.replayed(), metadata, null);
        } catch (RuntimeException malformed) {
            throw new SQLException("Stored attachment operation outcome is malformed", malformed);
        }
    }

    private static boolean isDigest(String expected, byte[] content) throws SQLException {
        try {
            String actual = java.util.HexFormat.of().formatHex(
                    MessageDigest.getInstance("SHA-256").digest(content));
            return expected != null && expected.matches("[0-9a-f]{64}")
                    && MessageDigest.isEqual(expected.getBytes(StandardCharsets.US_ASCII),
                            actual.getBytes(StandardCharsets.US_ASCII));
        } catch (java.security.NoSuchAlgorithmException impossible) {
            throw new SQLException("SHA-256 is unavailable", impossible);
        }
    }

    private record OrderAccess(UUID requesterId, UUID runnerId, String status) { }

    public record Metadata(UUID attachmentId, UUID orderId, String contentType,
            long sizeBytes, String sha256, long createdAtMs) { }

    public record UploadOutcome(boolean committed, boolean replayed, Metadata result, ProtocolErrorCode errorCode) { }

    public record Download(UUID attachmentId, UUID orderId, String contentType,
            long sizeBytes, String sha256, byte[] content, long createdAtMs) {
        public Download {
            Objects.requireNonNull(attachmentId, "attachmentId");
            Objects.requireNonNull(orderId, "orderId");
            Objects.requireNonNull(contentType, "contentType");
            Objects.requireNonNull(sha256, "sha256");
            content = Objects.requireNonNull(content, "content").clone();
        }

        @Override
        public byte[] content() {
            return content.clone();
        }
    }

    public static final class AttachmentFailure extends RuntimeException {
        private final ProtocolErrorCode code;

        AttachmentFailure(ProtocolErrorCode code) {
            super("Receipt upload could not be accepted");
            this.code = Objects.requireNonNull(code, "code");
        }

        public ProtocolErrorCode code() {
            return code;
        }
    }
}
