package id.nitipyuk.server.order;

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
import id.nitipyuk.shared.order.OrderStatus;
import id.nitipyuk.shared.protocol.ProtocolErrorCode;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Objects;
import java.util.UUID;

/** Server-authoritative budget proposal/decision mutations. SQL effects and operation outcomes commit atomically. */
public final class BudgetService {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final long LAST_NORMAL_VERSION = Long.MAX_VALUE - 1;

    private final SqliteDatabase database;
    private final WriteCoordinator writes;
    private final IdempotencyStore operations;
    private final Clock clock;

    public BudgetService(SqliteDatabase database, WriteCoordinator writes, IdempotencyStore operations) {
        this(database, writes, operations, Clock.systemUTC());
    }

    public BudgetService(SqliteDatabase database, WriteCoordinator writes, IdempotencyStore operations, Clock clock) {
        this.database = Objects.requireNonNull(database, "database");
        this.writes = Objects.requireNonNull(writes, "writes");
        this.operations = Objects.requireNonNull(operations, "operations");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /** Returns active budget plus the latest causal request to an authorized participant. */
    public JsonObject get(UUID actorId, UUID orderId) throws SQLException {
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(orderId, "orderId");
        try (Connection connection = database.openConnection();
                PreparedStatement order = connection.prepareStatement("""
                        SELECT o.requester_id, o.runner_id, o.budget_minor, o.fee_minor, o.version,
                               b.id AS request_id, b.proposer_id, u.display_name AS proposer_display_name,
                               b.proposed_budget_minor, b.state AS request_state, b.version AS request_version,
                               b.order_version AS request_order_version, b.created_at_ms, b.decision_at_ms
                        FROM orders o
                        LEFT JOIN budget_requests b ON b.id = (
                            SELECT candidate.id FROM budget_requests candidate WHERE candidate.order_id = o.id
                            ORDER BY candidate.order_version DESC, candidate.id DESC LIMIT 1
                        )
                        LEFT JOIN users u ON u.id = b.proposer_id
                        WHERE o.id = ?
                        """)) {
            order.setString(1, orderId.toString());
            try (ResultSet row = order.executeQuery()) {
                if (!row.next()) {
                    return null;
                }
                String requester = row.getString("requester_id");
                String runner = row.getString("runner_id");
                if (!actorId.toString().equals(requester) && !actorId.toString().equals(runner)) {
                    return null;
                }
                JsonObject response = new JsonObject();
                response.addProperty("orderId", orderId.toString());
                response.addProperty("budgetMinor", row.getLong("budget_minor"));
                response.addProperty("feeMinor", row.getLong("fee_minor"));
                response.addProperty("orderVersion", row.getLong("version"));
                if (row.getString("request_id") != null) response.add("request", requestJson(row));
                return response;
            }
        }
    }

    public MutationOutcome propose(UUID actorId, UUID operationId, byte[] canonicalPayload,
            UUID orderId, long expectedOrderVersion, long proposedBudgetMinor) throws SQLException {
        validateMutation(actorId, operationId, canonicalPayload, orderId, expectedOrderVersion);
        OperationIdentity identity = OperationIdentity.forCanonicalPayload(
                actorId, operationId, "BUDGET_PROPOSE", canonicalPayload);
        IdempotencyResult stored = operations.execute(identity, connection -> {
            OrderRow row = order(connection, orderId);
            if (row == null) return rejected(ProtocolErrorCode.NOT_FOUND);
            if (!actorId.equals(row.runnerId())) {
                return rejected(row.requesterId().equals(actorId)
                        ? ProtocolErrorCode.FORBIDDEN : ProtocolErrorCode.NOT_FOUND);
            }
            if (row.status() != OrderStatus.ACCEPTED && row.status() != OrderStatus.PURCHASING) {
                return rejected(ProtocolErrorCode.INVALID_TRANSITION);
            }
            if (row.version() != expectedOrderVersion || expectedOrderVersion >= LAST_NORMAL_VERSION) {
                return rejected(ProtocolErrorCode.VERSION_CONFLICT);
            }
            if (proposedBudgetMinor <= row.budgetMinor() || proposedBudgetMinor <= 0) {
                return rejected(ProtocolErrorCode.BUDGET_EXCEEDED);
            }
            if (!sumSupported(proposedBudgetMinor, row.feeMinor())) {
                return rejected(ProtocolErrorCode.BUDGET_EXCEEDED);
            }
            if (hasPendingRequest(connection, orderId)) {
                return rejected(ProtocolErrorCode.INVALID_TRANSITION);
            }
            long timestamp = now();
            long resultingVersion = expectedOrderVersion + 1;
            UUID requestId = UUID.randomUUID();
            try (PreparedStatement update = connection.prepareStatement("""
                    UPDATE orders SET version = version + 1, updated_at_ms = MAX(updated_at_ms, ?)
                    WHERE id = ? AND runner_id = ? AND status = ? AND version = ?
                    """)) {
                update.setLong(1, timestamp);
                update.setString(2, orderId.toString());
                update.setString(3, actorId.toString());
                update.setString(4, row.status().name());
                update.setLong(5, expectedOrderVersion);
                if (update.executeUpdate() != 1) return rejected(ProtocolErrorCode.VERSION_CONFLICT);
            }
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO budget_requests(id, order_id, proposer_id, proposed_budget_minor, state,
                        created_at_ms, decision_at_ms, order_version, version)
                    VALUES (?, ?, ?, ?, 'PENDING', ?, NULL, ?, 1)
                    """)) {
                insert.setString(1, requestId.toString());
                insert.setString(2, orderId.toString());
                insert.setString(3, actorId.toString());
                insert.setLong(4, proposedBudgetMinor);
                insert.setLong(5, timestamp);
                insert.setLong(6, resultingVersion);
                insert.executeUpdate();
            }
            insertHistory(connection, orderId, actorId, row.status(), resultingVersion, "BUDGET_PROPOSED", timestamp);
            return committed(proposalResult(orderId, proposedBudgetMinor, resultingVersion, requestId));
        });
        return outcome(stored);
    }

    public MutationOutcome decide(UUID actorId, UUID operationId, byte[] canonicalPayload,
            UUID orderId, long expectedOrderVersion, UUID requestId, long expectedRequestVersion,
            Decision decision) throws SQLException {
        validateMutation(actorId, operationId, canonicalPayload, orderId, expectedOrderVersion);
        Objects.requireNonNull(requestId, "requestId");
        Objects.requireNonNull(decision, "decision");
        if (expectedRequestVersion < 1 || expectedRequestVersion >= LAST_NORMAL_VERSION) {
            return MutationOutcome.rejected(ProtocolErrorCode.INVALID_REQUEST, false);
        }
        OperationIdentity identity = OperationIdentity.forCanonicalPayload(
                actorId, operationId, "BUDGET_DECIDE", canonicalPayload);
        IdempotencyResult stored = operations.execute(identity, connection -> {
            OrderRow row = order(connection, orderId);
            if (row == null) return rejected(ProtocolErrorCode.NOT_FOUND);
            if (!row.requesterId().equals(actorId)) {
                return rejected(actorId.equals(row.runnerId())
                        ? ProtocolErrorCode.FORBIDDEN : ProtocolErrorCode.NOT_FOUND);
            }
            if (row.status() != OrderStatus.ACCEPTED && row.status() != OrderStatus.PURCHASING) {
                return rejected(ProtocolErrorCode.INVALID_TRANSITION);
            }
            if (row.version() != expectedOrderVersion || expectedOrderVersion >= LAST_NORMAL_VERSION) {
                return rejected(ProtocolErrorCode.VERSION_CONFLICT);
            }
            BudgetRow request = budgetRequest(connection, orderId, requestId);
            if (request == null) return rejected(ProtocolErrorCode.NOT_FOUND);
            if (!"PENDING".equals(request.state())) return rejected(ProtocolErrorCode.INVALID_TRANSITION);
            if (request.version() != expectedRequestVersion) return rejected(ProtocolErrorCode.VERSION_CONFLICT);
            long targetBudget = decision == Decision.APPROVE ? request.proposedBudgetMinor() : row.budgetMinor();
            if (decision == Decision.APPROVE && !sumSupported(targetBudget, row.feeMinor())) {
                return rejected(ProtocolErrorCode.BUDGET_EXCEEDED);
            }
            long timestamp = now();
            long resultingVersion = expectedOrderVersion + 1;
            try (PreparedStatement updateOrder = connection.prepareStatement("""
                    UPDATE orders SET budget_minor = ?, version = version + 1,
                        updated_at_ms = MAX(updated_at_ms, ?)
                    WHERE id = ? AND requester_id = ? AND status = ? AND version = ?
                    """)) {
                updateOrder.setLong(1, targetBudget);
                updateOrder.setLong(2, timestamp);
                updateOrder.setString(3, orderId.toString());
                updateOrder.setString(4, actorId.toString());
                updateOrder.setString(5, row.status().name());
                updateOrder.setLong(6, expectedOrderVersion);
                if (updateOrder.executeUpdate() != 1) return rejected(ProtocolErrorCode.VERSION_CONFLICT);
            }
            try (PreparedStatement updateRequest = connection.prepareStatement("""
                    UPDATE budget_requests SET state = ?, decision_at_ms = ?, order_version = ?, version = version + 1
                    WHERE id = ? AND order_id = ? AND state = 'PENDING' AND version = ?
                    """)) {
                updateRequest.setString(1, decision == Decision.APPROVE ? "APPROVED" : "REJECTED");
                updateRequest.setLong(2, timestamp);
                updateRequest.setLong(3, resultingVersion);
                updateRequest.setString(4, requestId.toString());
                updateRequest.setString(5, orderId.toString());
                updateRequest.setLong(6, expectedRequestVersion);
                if (updateRequest.executeUpdate() != 1) return rejected(ProtocolErrorCode.VERSION_CONFLICT);
            }
            String reason = decision == Decision.APPROVE ? "BUDGET_APPROVED" : "BUDGET_REJECTED";
            insertHistory(connection, orderId, actorId, row.status(), resultingVersion, reason, timestamp);
            return committed(decisionResult(orderId, targetBudget, resultingVersion,
                    decision == Decision.APPROVE ? "APPROVED" : "REJECTED"));
        });
        return outcome(stored);
    }

    private static void validateMutation(UUID actorId, UUID operationId, byte[] payload,
            UUID orderId, long expectedVersion) {
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(payload, "canonicalPayload");
        Objects.requireNonNull(orderId, "orderId");
        if (expectedVersion < 1) throw new IllegalArgumentException("Expected order version must be positive");
    }

    private OrderRow order(Connection connection, UUID orderId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT requester_id, runner_id, status, budget_minor, fee_minor, version
                FROM orders WHERE id = ?
                """)) {
            statement.setString(1, orderId.toString());
            try (ResultSet row = statement.executeQuery()) {
                if (!row.next()) return null;
                String runner = row.getString("runner_id");
                return new OrderRow(UUID.fromString(row.getString("requester_id")),
                        runner == null ? null : UUID.fromString(runner),
                        OrderStatus.valueOf(row.getString("status")), row.getLong("budget_minor"),
                        row.getLong("fee_minor"), row.getLong("version"));
            }
        }
    }

    private BudgetRow budgetRequest(Connection connection, UUID orderId, UUID requestId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT proposed_budget_minor, state, version FROM budget_requests WHERE order_id = ? AND id = ?
                """)) {
            statement.setString(1, orderId.toString());
            statement.setString(2, requestId.toString());
            try (ResultSet row = statement.executeQuery()) {
                return row.next() ? new BudgetRow(row.getLong("proposed_budget_minor"),
                        row.getString("state"), row.getLong("version")) : null;
            }
        }
    }

    private static boolean hasPendingRequest(Connection connection, UUID orderId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT 1 FROM budget_requests WHERE order_id = ? AND state = 'PENDING' LIMIT 1")) {
            statement.setString(1, orderId.toString());
            try (ResultSet result = statement.executeQuery()) { return result.next(); }
        }
    }

    private static void insertHistory(Connection connection, UUID orderId, UUID actorId, OrderStatus status,
            long version, String reason, long timestamp) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO order_status_history(id, order_id, actor_id, from_status, to_status,
                    reason, occurred_at_ms, resulting_version)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, UUID.randomUUID().toString());
            statement.setString(2, orderId.toString());
            statement.setString(3, actorId.toString());
            statement.setString(4, status.name());
            statement.setString(5, status.name());
            statement.setString(6, reason);
            statement.setLong(7, timestamp);
            statement.setLong(8, version);
            statement.executeUpdate();
        }
    }

    private long now() throws SQLException {
        long value = clock.millis();
        if (value < 0) throw new SQLException("Server time must not precede the Unix epoch");
        return value;
    }

    private static boolean sumSupported(long amount, long fee) {
        try {
            Math.addExact(amount, fee);
            return amount > 0 && fee >= 0;
        } catch (ArithmeticException exception) {
            return false;
        }
    }

    private static byte[] committed(JsonObject value) {
        JsonObject envelope = new JsonObject();
        envelope.addProperty("state", "COMMITTED");
        envelope.add("result", value);
        return GSON.toJson(envelope).getBytes(StandardCharsets.UTF_8);
    }

    private static byte[] rejected(ProtocolErrorCode value) {
        JsonObject envelope = new JsonObject();
        envelope.addProperty("state", "REJECTED");
        envelope.addProperty("errorCode", value.name());
        return GSON.toJson(envelope).getBytes(StandardCharsets.UTF_8);
    }

    private static MutationOutcome outcome(IdempotencyResult stored) throws SQLException {
        JsonObject envelope = JsonParser.parseString(new String(stored.resultJson(), StandardCharsets.UTF_8))
                .getAsJsonObject();
        if ("COMMITTED".equals(string(envelope, "state"))) {
            return MutationOutcome.committed(envelope.getAsJsonObject("result"), stored.replayed());
        }
        if ("REJECTED".equals(string(envelope, "state"))) {
            try {
                return MutationOutcome.rejected(ProtocolErrorCode.valueOf(string(envelope, "errorCode")),
                        stored.replayed());
            } catch (IllegalArgumentException exception) {
                throw new SQLException("Stored budget operation has invalid error code", exception);
            }
        }
        throw new SQLException("Stored budget operation has invalid outcome");
    }

    private static String string(JsonObject value, String name) throws SQLException {
        if (!value.has(name) || !value.get(name).isJsonPrimitive()
                || !value.getAsJsonPrimitive(name).isString()) throw new SQLException("Malformed budget outcome");
        return value.get(name).getAsString();
    }

    private static JsonObject proposalResult(UUID orderId, long proposedBudgetMinor, long version, UUID requestId) {
        JsonObject result = new JsonObject();
        result.addProperty("orderId", orderId.toString());
        result.addProperty("budgetRequestId", requestId.toString());
        result.addProperty("state", "PENDING");
        result.addProperty("proposedBudgetMinor", proposedBudgetMinor);
        result.addProperty("requestVersion", 1);
        result.addProperty("version", version);
        return result;
    }

    private static JsonObject decisionResult(UUID orderId, long budgetMinor, long version, String state) {
        JsonObject result = new JsonObject();
        result.addProperty("orderId", orderId.toString());
        result.addProperty("state", state);
        result.addProperty("budgetMinor", budgetMinor);
        result.addProperty("version", version);
        return result;
    }

    private static JsonObject requestJson(ResultSet request) throws SQLException {
        JsonObject result = new JsonObject();
        result.addProperty("id", request.getString("request_id"));
        result.addProperty("proposerId", request.getString("proposer_id"));
        result.addProperty("proposerDisplayName", request.getString("proposer_display_name"));
        result.addProperty("proposedBudgetMinor", request.getLong("proposed_budget_minor"));
        result.addProperty("state", request.getString("request_state"));
        result.addProperty("requestVersion", request.getLong("request_version"));
        result.addProperty("orderVersion", request.getLong("request_order_version"));
        result.addProperty("createdAtMs", request.getLong("created_at_ms"));
        long decision = request.getLong("decision_at_ms");
        if (!request.wasNull()) result.addProperty("decisionAtMs", decision);
        return result;
    }

    public enum Decision { APPROVE, REJECT }
    private record OrderRow(UUID requesterId, UUID runnerId, OrderStatus status,
            long budgetMinor, long feeMinor, long version) { }
    private record BudgetRow(long proposedBudgetMinor, String state, long version) { }

    public record MutationOutcome(boolean committed, JsonObject result, ProtocolErrorCode errorCode, boolean replayed) {
        static MutationOutcome committed(JsonObject result, boolean replayed) {
            return new MutationOutcome(true, result.deepCopy(), null, replayed);
        }
        static MutationOutcome rejected(ProtocolErrorCode code, boolean replayed) {
            return new MutationOutcome(false, null, Objects.requireNonNull(code), replayed);
        }
        @Override public JsonObject result() { return result == null ? null : result.deepCopy(); }
    }
}
