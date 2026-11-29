package id.nitipyuk.server.messaging;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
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
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/** Server-side participant chat and notification queries. It performs no network I/O. */
public final class MessagingService {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final int MAX_PAGE = 20_000;
    private static final int MAX_MESSAGE_PAGE_SIZE = 4;
    private static final int MAX_NOTIFICATION_PAGE_SIZE = 10;

    private final SqliteDatabase database;
    private final WriteCoordinator writes;
    private final IdempotencyStore operations;
    private final Clock clock;

    public MessagingService(SqliteDatabase database, IdempotencyStore operations) {
        this(database, new WriteCoordinator(database), operations, Clock.systemUTC());
    }

    public MessagingService(SqliteDatabase database, IdempotencyStore operations, Clock clock) {
        this(database, new WriteCoordinator(database), operations, clock);
    }

    public MessagingService(SqliteDatabase database, WriteCoordinator writes, IdempotencyStore operations) {
        this(database, writes, operations, Clock.systemUTC());
    }

    public MessagingService(SqliteDatabase database, WriteCoordinator writes,
            IdempotencyStore operations, Clock clock) {
        this.database = Objects.requireNonNull(database, "database");
        this.writes = Objects.requireNonNull(writes, "writes");
        this.operations = Objects.requireNonNull(operations, "operations");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Persists a participant message and its operation result in one write transaction. The caller
     * may publish `message` only when `createdNow` is true, after this method returns.
     */
    public SendOutcome send(UUID actorId, UUID operationId, byte[] requestPayload,
            UUID orderId, String rawText) throws SQLException {
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(requestPayload, "requestPayload");
        Objects.requireNonNull(orderId, "orderId");
        String text = normalizeMessage(rawText);
        OperationIdentity identity = OperationIdentity.forCanonicalPayload(
                actorId, operationId, "MESSAGE_SEND", requestPayload);
        IdempotencyResult stored = operations.execute(identity, connection -> {
            ParticipantOrder order = findParticipantOrder(connection, orderId);
            if (order == null) {
                return rejected(ProtocolErrorCode.NOT_FOUND);
            }
            if (!isParticipant(order, actorId)) {
                return rejected(ProtocolErrorCode.NOT_FOUND);
            }
            if (order.runnerId() == null || !isLiveChatState(order.status())) {
                return rejected(ProtocolErrorCode.INVALID_TRANSITION);
            }

            long createdAt = clock.millis();
            if (createdAt < 0) {
                throw new SQLException("Message timestamp must not precede the Unix epoch");
            }
            UUID messageId = UUID.randomUUID();
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO messages(id, order_id, sender_id, text, created_at_ms)
                    VALUES (?, ?, ?, ?, ?)
                    """)) {
                statement.setString(1, messageId.toString());
                statement.setString(2, orderId.toString());
                statement.setString(3, actorId.toString());
                statement.setString(4, text);
                statement.setLong(5, createdAt);
                statement.executeUpdate();
            }
            JsonObject result = messageResult(connection, messageId);
            return committed(result);
        });
        JsonObject outcome = parseOutcome(stored.resultJson());
        if ("REJECTED".equals(string(outcome, "state"))) {
            return new SendOutcome(null, ProtocolErrorCode.valueOf(string(outcome, "errorCode")), false);
        }
        if (!"COMMITTED".equals(string(outcome, "state")) || !outcome.has("result")
                || !outcome.get("result").isJsonObject()) {
            throw new SQLException("Stored message operation result is malformed");
        }
        JsonObject result = outcome.getAsJsonObject("result");
        if (!result.has("message") || !result.get("message").isJsonObject()) {
            throw new SQLException("Stored message response is malformed");
        }
        return new SendOutcome(result.getAsJsonObject("message"), null, !stored.replayed());
    }

    /** Returns one participant-authorized chronological message page from one read snapshot. */
    public Page listMessages(UUID actorId, UUID orderId, int page, int pageSize) throws SQLException {
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(orderId, "orderId");
        validatePage(page, pageSize, MAX_MESSAGE_PAGE_SIZE);
        try (Connection connection = database.openConnection()) {
            connection.setAutoCommit(false);
            try {
                ParticipantOrder order = findParticipantOrder(connection, orderId);
                requireParticipant(order, actorId);
                if (order.runnerId() == null) {
                    throw new MessagingException(ProtocolErrorCode.INVALID_TRANSITION);
                }
                int total = countMessages(connection, orderId);
                JsonObject result = new JsonObject();
                var messages = new com.google.gson.JsonArray();
                long offset = Math.multiplyExact((long) page, pageSize);
                try (PreparedStatement statement = connection.prepareStatement("""
                        SELECT m.id, m.order_id, m.sender_id, u.display_name, m.text, m.created_at_ms
                        FROM messages m JOIN users u ON u.id = m.sender_id
                        WHERE m.order_id = ?
                        ORDER BY m.created_at_ms ASC, m.id ASC LIMIT ? OFFSET ?
                        """)) {
                    statement.setString(1, orderId.toString());
                    statement.setInt(2, pageSize);
                    statement.setLong(3, offset);
                    try (ResultSet rows = statement.executeQuery()) {
                        while (rows.next()) {
                            messages.add(messageDto(rows));
                        }
                    }
                }
                result.add("messages", messages);
                addPageMetadata(result, page, pageSize, total);
                connection.commit();
                return new Page(result);
            } catch (SQLException | RuntimeException failure) {
                rollback(connection, failure);
                throw failure;
            }
        }
    }

    /** Returns a derived participant-authorized view of order, message, receipt, and budget activity. */
    public Page listNotifications(UUID actorId, int page, int pageSize) throws SQLException {
        Objects.requireNonNull(actorId, "actorId");
        validatePage(page, pageSize, MAX_NOTIFICATION_PAGE_SIZE);
        try (Connection connection = database.openConnection()) {
            connection.setAutoCommit(false);
            try {
                int total = countNotifications(connection, actorId);
                JsonObject result = new JsonObject();
                var notifications = new com.google.gson.JsonArray();
                long offset = Math.multiplyExact((long) page, pageSize);
                try (PreparedStatement statement = connection.prepareStatement(notificationQuery())) {
                    for (int index = 1; index <= 10; index++) {
                        statement.setString(index, actorId.toString());
                    }
                    statement.setString(11, actorId.toString());
                    statement.setInt(12, pageSize);
                    statement.setLong(13, offset);
                    try (ResultSet rows = statement.executeQuery()) {
                        while (rows.next()) {
                            notifications.add(notificationDto(rows));
                        }
                    }
                }
                result.add("notifications", notifications);
                addPageMetadata(result, page, pageSize, total);
                connection.commit();
                return new Page(result);
            } catch (SQLException | RuntimeException failure) {
                rollback(connection, failure);
                throw failure;
            }
        }
    }

    /** Marks one server-issued notification as read for this authenticated account. Repeated calls are safe. */
    public void markNotificationRead(UUID actorId, String notificationId) throws SQLException {
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(notificationId, "notificationId");
        if (notificationId.isBlank() || notificationId.length() > 45) {
            throw new MessagingException(ProtocolErrorCode.NOT_FOUND);
        }
        long readAt = clock.millis();
        if (readAt < 0) {
            throw new SQLException("Notification timestamp must not precede the Unix epoch");
        }
        writes.write(connection -> {
            if (!notificationBelongsToActor(connection, actorId, notificationId)) {
                throw new MessagingException(ProtocolErrorCode.NOT_FOUND);
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT OR IGNORE INTO notification_reads(user_id, notification_id, read_at_ms)
                    VALUES (?, ?, ?)
                    """)) {
                statement.setString(1, actorId.toString());
                statement.setString(2, notificationId);
                statement.setLong(3, readAt);
                statement.executeUpdate();
            }
            return null;
        });
    }

    private static boolean notificationBelongsToActor(
            Connection connection, UUID actorId, String notificationId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                WITH authorized_orders AS (
                    SELECT id FROM orders WHERE requester_id = ? OR runner_id = ?
                ), notification_ids AS (
                    SELECT h.id AS item_id FROM order_status_history h JOIN authorized_orders o ON o.id = h.order_id
                    WHERE COALESCE(h.reason, '') NOT IN ('BUDGET_PROPOSED', 'BUDGET_APPROVED', 'BUDGET_REJECTED')
                    UNION ALL
                    SELECT m.id FROM messages m JOIN authorized_orders o ON o.id = m.order_id
                    UNION ALL
                    SELECT a.id FROM attachments a JOIN authorized_orders o ON o.id = a.order_id
                    UNION ALL
                    SELECT b.id || ':PROPOSED' FROM budget_requests b JOIN authorized_orders o ON o.id = b.order_id
                    UNION ALL
                    SELECT b.id || ':DECIDED' FROM budget_requests b JOIN authorized_orders o ON o.id = b.order_id
                        WHERE b.state IN ('APPROVED', 'REJECTED')
                )
                SELECT 1 FROM notification_ids WHERE item_id = ? LIMIT 1
                """)) {
            statement.setString(1, actorId.toString());
            statement.setString(2, actorId.toString());
            statement.setString(3, notificationId);
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private int countNotifications(Connection connection, UUID actorId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT
                  (SELECT COUNT(*) FROM order_status_history h JOIN orders o ON o.id = h.order_id
                   WHERE (o.requester_id = ? OR o.runner_id = ?) AND COALESCE(h.reason, '') NOT IN ('BUDGET_PROPOSED', 'BUDGET_APPROVED', 'BUDGET_REJECTED')) +
                  (SELECT COUNT(*) FROM messages m JOIN orders o ON o.id = m.order_id
                   WHERE o.requester_id = ? OR o.runner_id = ?) +
                  (SELECT COUNT(*) FROM attachments a JOIN orders o ON o.id = a.order_id
                   WHERE o.requester_id = ? OR o.runner_id = ?) +
                  (SELECT COUNT(*) FROM budget_requests b JOIN orders o ON o.id = b.order_id
                   WHERE o.requester_id = ? OR o.runner_id = ?) +
                  (SELECT COUNT(*) FROM budget_requests b JOIN orders o ON o.id = b.order_id
                   WHERE (o.requester_id = ? OR o.runner_id = ?) AND b.state IN ('APPROVED', 'REJECTED'))
                """)) {
            for (int index = 1; index <= 10; index++) {
                statement.setString(index, actorId.toString());
            }
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new SQLException("Notification count query returned no row");
                }
                return result.getInt(1);
            }
        }
    }

    private static String notificationQuery() {
        return """
                SELECT activity.item_id, activity.kind, activity.order_id, activity.public_code,
                       activity.title, activity.actor_display_name, activity.reason, activity.to_status,
                       activity.message_text, activity.occurred_at_ms,
                       CASE WHEN read_state.notification_id IS NOT NULL OR activity.message_sender_id = viewer.id
                            THEN 1 ELSE 0 END AS is_read
                FROM (
                  SELECT h.id AS item_id, 'ORDER_STATUS' AS kind, o.id AS order_id,
                         o.public_code, o.title,
                         COALESCE(actor.display_name, 'Sistem') AS actor_display_name,
                         h.from_status, h.to_status, h.reason, h.occurred_at_ms,
                         NULL AS message_text, NULL AS message_sender_id
                  FROM order_status_history h JOIN orders o ON o.id = h.order_id
                  LEFT JOIN users actor ON actor.id = h.actor_id
                  WHERE (o.requester_id = ? OR o.runner_id = ?) AND COALESCE(h.reason, '') NOT IN ('BUDGET_PROPOSED', 'BUDGET_APPROVED', 'BUDGET_REJECTED')
                  UNION ALL
                  SELECT m.id AS item_id, 'MESSAGE' AS kind, o.id AS order_id,
                         o.public_code, o.title, sender.display_name AS actor_display_name,
                         NULL AS from_status, NULL AS to_status, NULL AS reason, m.created_at_ms AS occurred_at_ms,
                         m.text AS message_text, m.sender_id AS message_sender_id
                  FROM messages m JOIN orders o ON o.id = m.order_id
                  JOIN users sender ON sender.id = m.sender_id
                  WHERE o.requester_id = ? OR o.runner_id = ?
                  UNION ALL
                  SELECT a.id AS item_id, 'RECEIPT' AS kind, o.id AS order_id,
                         o.public_code, o.title, uploader.display_name AS actor_display_name,
                         NULL AS from_status, NULL AS to_status, NULL AS reason, a.created_at_ms AS occurred_at_ms,
                         NULL AS message_text, NULL AS message_sender_id
                  FROM attachments a JOIN orders o ON o.id = a.order_id
                  JOIN users uploader ON uploader.id = a.uploader_id
                  WHERE o.requester_id = ? OR o.runner_id = ?
                  UNION ALL
                  SELECT b.id || ':PROPOSED' AS item_id, 'BUDGET' AS kind, o.id AS order_id,
                         o.public_code, o.title, proposer.display_name AS actor_display_name,
                         NULL AS from_status, NULL AS to_status, 'BUDGET_PROPOSED' AS reason,
                         b.created_at_ms AS occurred_at_ms, NULL AS message_text, NULL AS message_sender_id
                  FROM budget_requests b JOIN orders o ON o.id = b.order_id
                  JOIN users proposer ON proposer.id = b.proposer_id
                  WHERE o.requester_id = ? OR o.runner_id = ?
                  UNION ALL
                  SELECT b.id || ':DECIDED' AS item_id, 'BUDGET' AS kind, o.id AS order_id,
                         o.public_code, o.title, requester.display_name AS actor_display_name,
                         NULL AS from_status, NULL AS to_status,
                         CASE b.state WHEN 'APPROVED' THEN 'BUDGET_APPROVED' ELSE 'BUDGET_REJECTED' END AS reason,
                         b.decision_at_ms AS occurred_at_ms, NULL AS message_text, NULL AS message_sender_id
                  FROM budget_requests b JOIN orders o ON o.id = b.order_id
                  JOIN users requester ON requester.id = o.requester_id
                  WHERE (o.requester_id = ? OR o.runner_id = ?) AND b.state IN ('APPROVED', 'REJECTED')
                ) activity
                CROSS JOIN (SELECT ? AS id) viewer
                LEFT JOIN notification_reads read_state
                  ON read_state.user_id = viewer.id AND read_state.notification_id = activity.item_id
                ORDER BY activity.occurred_at_ms DESC, activity.item_id DESC, activity.kind ASC
                LIMIT ? OFFSET ?
                """;
    }

    private static JsonObject notificationDto(ResultSet row) throws SQLException {
        JsonObject notification = new JsonObject();
        notification.addProperty("id", row.getString("item_id"));
        notification.addProperty("kind", row.getString("kind"));
        notification.addProperty("orderId", row.getString("order_id"));
        notification.addProperty("publicCode", row.getString("public_code"));
        notification.addProperty("title", row.getString("title"));
        notification.addProperty("actorDisplayName", row.getString("actor_display_name"));
        String kind = row.getString("kind");
        String summary = switch (kind) {
            case "ORDER_STATUS" -> statusSummary(row.getString("reason"), row.getString("to_status"));
            case "MESSAGE" -> shortText(row.getString("message_text"), 160);
            case "RECEIPT" -> "Bukti belanja dilampirkan.";
            case "BUDGET" -> statusSummary(row.getString("reason"), null);
            default -> throw new SQLException("Unexpected notification kind");
        };
        notification.addProperty("summary", summary);
        notification.addProperty("occurredAtMs", row.getLong("occurred_at_ms"));
        notification.addProperty("read", row.getInt("is_read") != 0);
        return notification;
    }

    private JsonObject messageResult(Connection connection, UUID messageId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT m.id, m.order_id, m.sender_id, u.display_name, m.text, m.created_at_ms
                FROM messages m JOIN users u ON u.id = m.sender_id WHERE m.id = ?
                """)) {
            statement.setString(1, messageId.toString());
            try (ResultSet row = statement.executeQuery()) {
                if (!row.next()) {
                    throw new SQLException("Inserted message could not be re-read");
                }
                JsonObject result = new JsonObject();
                result.add("message", messageDto(row));
                return result;
            }
        }
    }

    private static JsonObject messageDto(ResultSet row) throws SQLException {
        JsonObject message = new JsonObject();
        message.addProperty("id", row.getString("id"));
        message.addProperty("orderId", row.getString("order_id"));
        message.addProperty("senderId", row.getString("sender_id"));
        message.addProperty("senderDisplayName", row.getString("display_name"));
        message.addProperty("text", row.getString("text"));
        message.addProperty("createdAtMs", row.getLong("created_at_ms"));
        return message;
    }

    private static ParticipantOrder findParticipantOrder(Connection connection, UUID orderId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT requester_id, runner_id, status FROM orders WHERE id = ?
                """)) {
            statement.setString(1, orderId.toString());
            try (ResultSet result = statement.executeQuery()) {
                return result.next()
                        ? new ParticipantOrder(UUID.fromString(result.getString(1)),
                                result.getString(2) == null ? null : UUID.fromString(result.getString(2)),
                                result.getString(3))
                        : null;
            }
        }
    }

    private static void requireParticipant(ParticipantOrder order, UUID actorId) {
        if (order == null || !isParticipant(order, actorId)) {
            throw new MessagingException(ProtocolErrorCode.NOT_FOUND);
        }
    }

    private static boolean isParticipant(ParticipantOrder order, UUID actorId) {
        return actorId.equals(order.requesterId()) || actorId.equals(order.runnerId());
    }

    private static int countMessages(Connection connection, UUID orderId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT COUNT(*) FROM messages WHERE order_id = ?")) {
            statement.setString(1, orderId.toString());
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new SQLException("Message count query returned no row");
                }
                return result.getInt(1);
            }
        }
    }

    private static String normalizeMessage(String raw) {
        Objects.requireNonNull(raw, "rawText");
        if (raw.codePoints().anyMatch(point -> point == 0
                || point >= Character.MIN_SURROGATE && point <= Character.MAX_SURROGATE)) {
            throw new IllegalArgumentException("Message contains invalid text");
        }
        String text = raw.strip();
        int count = text.codePointCount(0, text.length());
        if (count < 1 || count > 2_000) {
            throw new IllegalArgumentException("Message length is outside the supported range");
        }
        return text;
    }

    private static byte[] committed(JsonObject result) {
        JsonObject outcome = new JsonObject();
        outcome.addProperty("state", "COMMITTED");
        outcome.add("result", result);
        return GSON.toJson(outcome).getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] rejected(ProtocolErrorCode code) {
        JsonObject outcome = new JsonObject();
        outcome.addProperty("state", "REJECTED");
        outcome.addProperty("errorCode", code.name());
        return GSON.toJson(outcome).getBytes(StandardCharsets.UTF_8);
    }

    private static JsonObject parseOutcome(byte[] json) throws SQLException {
        try {
            return JsonParser.parseString(new String(json, StandardCharsets.UTF_8)).getAsJsonObject();
        } catch (RuntimeException exception) {
            throw new SQLException("Stored message operation result is invalid", exception);
        }
    }

    private static String string(JsonObject object, String field) throws SQLException {
        if (!object.has(field) || !object.get(field).isJsonPrimitive()
                || !object.getAsJsonPrimitive(field).isString()) {
            throw new SQLException("Stored message operation field is invalid");
        }
        return object.get(field).getAsString();
    }

    private static String statusSummary(String reason, String toStatus) {
        return switch (reason) {
            case "ORDER_UPDATED" -> "Detail titipan diperbarui.";
            case "BUDGET_PROPOSED" -> "Perubahan anggaran diajukan.";
            case "BUDGET_APPROVED" -> "Anggaran baru disetujui.";
            case "BUDGET_REJECTED" -> "Perubahan anggaran ditolak.";
            case "BUDGET_CLEARED" -> "Permintaan anggaran ditutup.";
            default -> switch (toStatus) {
                case "OPEN" -> "Titipan dibuat.";
                case "ACCEPTED" -> "Titipan diambil.";
                case "PURCHASING" -> "Belanja dimulai.";
                case "DELIVERING" -> "Pesanan sedang diantar.";
                case "DELIVERED" -> "Menunggu konfirmasi penerimaan.";
                case "COMPLETED" -> "Pesanan selesai.";
                case "CANCELLED" -> "Titipan dibatalkan.";
                case "EXPIRED" -> "Titipan kedaluwarsa.";
                default -> "Perubahan titipan.";
            };
        };
    }

    private static String shortText(String value, int maxCodePoints) {
        if (value == null) {
            return "Pesan baru.";
        }
        int count = value.codePointCount(0, value.length());
        if (count <= maxCodePoints) {
            return value;
        }
        return value.substring(0, value.offsetByCodePoints(0, maxCodePoints)) + "…";
    }

    private static boolean isLiveChatState(String status) {
        return Set.of("ACCEPTED", "PURCHASING", "DELIVERING", "DELIVERED").contains(status);
    }

    private static void validatePage(int page, int pageSize, int maxPageSize) {
        if (page < 0 || page > MAX_PAGE || pageSize < 1 || pageSize > maxPageSize) {
            throw new IllegalArgumentException("Page is outside the supported range");
        }
    }

    private static void addPageMetadata(JsonObject result, int page, int pageSize, int total) {
        result.addProperty("page", page);
        result.addProperty("pageSize", pageSize);
        result.addProperty("totalItems", total);
        result.addProperty("hasMore", (long) page * pageSize + result.getAsJsonArray(
                result.has("messages") ? "messages" : "notifications").size() < total);
    }

    private static void rollback(Connection connection, Throwable failure) {
        try {
            connection.rollback();
        } catch (SQLException rollbackFailure) {
            failure.addSuppressed(rollbackFailure);
        }
    }

    private record ParticipantOrder(UUID requesterId, UUID runnerId, String status) { }

    public record SendOutcome(JsonObject message, ProtocolErrorCode errorCode, boolean createdNow) {
        public SendOutcome {
            message = message == null ? null : message.deepCopy();
        }

        @Override
        public JsonObject message() {
            return message == null ? null : message.deepCopy();
        }
    }

    public record Page(JsonObject payload) {
        public Page {
            Objects.requireNonNull(payload, "payload");
            payload = payload.deepCopy();
        }

        @Override
        public JsonObject payload() {
            return payload.deepCopy();
        }
    }

    public static final class MessagingException extends RuntimeException {
        private static final long serialVersionUID = 1L;
        private final ProtocolErrorCode code;

        public MessagingException(ProtocolErrorCode code) {
            super("Messaging request rejected");
            this.code = Objects.requireNonNull(code, "code");
        }

        public ProtocolErrorCode code() {
            return code;
        }
    }
}
