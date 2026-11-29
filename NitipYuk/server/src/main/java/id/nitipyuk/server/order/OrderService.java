package id.nitipyuk.server.order;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import id.nitipyuk.server.persistence.IdempotencyResult;
import id.nitipyuk.server.persistence.IdempotencyStore;
import id.nitipyuk.server.persistence.OperationIdentity;
import id.nitipyuk.server.persistence.SqliteDatabase;
import id.nitipyuk.server.persistence.WriteCoordinator;
import id.nitipyuk.shared.order.OrderHistoryEntry;
import id.nitipyuk.shared.order.DashboardSummary;
import id.nitipyuk.shared.order.OrderListItem;
import id.nitipyuk.shared.order.OrderStatus;
import id.nitipyuk.shared.order.OrderSummary;
import id.nitipyuk.shared.protocol.ProtocolErrorCode;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Server-owned order queries and WP-05 mutations. Each mutation outcome and its SQL effect commit together. */
public final class OrderService {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final int MAX_EXPIRY_BATCH = 200;
    // Reserve the final signed-long version so an OPEN order at MAX-1 can still become EXPIRED.
    private static final long LAST_NORMAL_VERSION = Long.MAX_VALUE - 1;
    private static final String SUMMARY_PROJECTION = """
            SELECT o.id, o.public_code, o.requester_id, requester.display_name AS requester_display_name,
                   o.runner_id, runner.display_name AS runner_display_name, o.title, o.details,
                   o.purchase_location, o.private_delivery_address, o.notes, o.budget_minor,
                   o.fee_minor, o.actual_cost_minor, o.status, o.deadline_ms, o.version,
                   o.created_at_ms, o.updated_at_ms, o.accepted_at_ms
            FROM orders o
            JOIN users requester ON requester.id = o.requester_id
            LEFT JOIN users runner ON runner.id = o.runner_id
            """;
    private static final String LIST_PROJECTION = """
            SELECT o.id, o.public_code, o.requester_id, requester.display_name AS requester_display_name,
                   o.runner_id, runner.display_name AS runner_display_name, o.title, o.purchase_location,
                   o.budget_minor, o.fee_minor, o.actual_cost_minor, o.status, o.deadline_ms,
                   o.version, o.created_at_ms, o.updated_at_ms, o.accepted_at_ms
            FROM orders o
            JOIN users requester ON requester.id = o.requester_id
            LEFT JOIN users runner ON runner.id = o.runner_id
            """;

    private final SqliteDatabase database;
    private final WriteCoordinator writes;
    private final IdempotencyStore operations;
    private final Clock clock;

    public OrderService(SqliteDatabase database, WriteCoordinator writes, IdempotencyStore operations) {
        this(database, writes, operations, Clock.systemUTC());
    }

    public OrderService(SqliteDatabase database, WriteCoordinator writes, IdempotencyStore operations, Clock clock) {
        this.database = Objects.requireNonNull(database, "database");
        this.writes = Objects.requireNonNull(writes, "writes");
        this.operations = Objects.requireNonNull(operations, "operations");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    public Page<OrderListItem> list(int page, int pageSize) throws SQLException {
        return list(page, pageSize, "");
    }

    public Page<OrderListItem> list(int page, int pageSize, String query) throws SQLException {
        validatePage(page, pageSize);
        String available = "WHERE o.status = 'OPEN' AND o.deadline_ms > ?";
        QueryFilter filter = query.isBlank() ? new QueryFilter(available, List.of(now()))
                : new QueryFilter(available + """
                         AND (instr(lower(o.title), lower(?)) > 0
                           OR instr(lower(o.purchase_location), lower(?)) > 0)
                        """, List.of(now(), query, query));
        return pageOrders(filter, page, pageSize);
    }

    /** Reads all dashboard counts in one SQLite statement so they describe the same server snapshot. */
    public DashboardSummary dashboardSummary(UUID actorId) throws SQLException {
        Objects.requireNonNull(actorId, "actorId");
        long timestamp = now();
        try (Connection connection = database.openConnection();
                PreparedStatement statement = connection.prepareStatement("""
                        SELECT
                            SUM(CASE WHEN requester_id = ?
                                AND status IN ('OPEN', 'ACCEPTED', 'PURCHASING', 'DELIVERING', 'DELIVERED')
                                AND (status <> 'OPEN' OR deadline_ms > ?) THEN 1 ELSE 0 END),
                            SUM(CASE WHEN runner_id = ?
                                AND status IN ('ACCEPTED', 'PURCHASING', 'DELIVERING', 'DELIVERED') THEN 1 ELSE 0 END),
                            SUM(CASE WHEN status = 'OPEN' AND deadline_ms > ? THEN 1 ELSE 0 END)
                        FROM orders
                        """)) {
            statement.setString(1, actorId.toString());
            statement.setLong(2, timestamp);
            statement.setString(3, actorId.toString());
            statement.setLong(4, timestamp);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new SQLException("Dashboard summary query returned no row");
                }
                return new DashboardSummary(result.getLong(1), result.getLong(2), result.getLong(3));
            }
        }
    }

    public Page<OrderListItem> myOrders(
            UUID actorId, String scope, String statusGroup, int page, int pageSize) throws SQLException {
        Objects.requireNonNull(actorId, "actorId");
        validatePage(page, pageSize);
        long viewTimestamp = now();
        expireDueForActor(actorId, viewTimestamp);
        List<Object> parameters = new ArrayList<>();
        List<String> predicates = new ArrayList<>();
        switch (scope) {
            case "ALL" -> {
                predicates.add("(o.requester_id = ? OR o.runner_id = ?)");
                parameters.add(actorId.toString());
                parameters.add(actorId.toString());
            }
            case "REQUESTED" -> {
                predicates.add("o.requester_id = ?");
                parameters.add(actorId.toString());
            }
            case "HELPED" -> {
                predicates.add("o.runner_id = ?");
                parameters.add(actorId.toString());
            }
            default -> throw new IllegalArgumentException("Unsupported order relationship scope");
        }
        switch (statusGroup) {
            case "ALL" -> { }
            case "ACTIVE" -> {
                predicates.add("o.status IN ('OPEN', 'ACCEPTED', 'PURCHASING', 'DELIVERING', 'DELIVERED')");
            }
            case "HISTORY" -> predicates.add("o.status IN ('COMPLETED', 'CANCELLED', 'EXPIRED')");
            default -> throw new IllegalArgumentException("Unsupported order status group");
        }
        // Due OPEN rows stay hidden even when one bounded request-side sweep cannot drain every row.
        predicates.add("(o.status <> 'OPEN' OR o.deadline_ms > ?)");
        parameters.add(viewTimestamp);
        return pageOrders(new QueryFilter("WHERE " + String.join(" AND ", predicates), parameters), page, pageSize);
    }

    public Optional<OrderSummary> get(UUID actorId, UUID orderId) throws SQLException {
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(orderId, "orderId");
        long timestamp = now();
        expireDueForOrder(actorId, orderId, timestamp);
        try (Connection connection = database.openConnection();
                PreparedStatement statement = connection.prepareStatement(SUMMARY_PROJECTION + " WHERE o.id = ?")) {
            statement.setString(1, orderId.toString());
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return Optional.empty();
                }
                OrderSummary full = readSummary(result);
                boolean requester = actorId.equals(full.requesterId());
                boolean runner = actorId.equals(full.runnerId());
                boolean publicOffer = full.status() == OrderStatus.OPEN && full.deadlineMs() > timestamp;
                if (!requester && !runner && !publicOffer) {
                    return Optional.empty();
                }
                return Optional.of(requester || runner ? full : withoutPrivateAddress(full));
            }
        }
    }

    public Optional<Page<OrderHistoryEntry>> history(UUID actorId, UUID orderId, int page, int pageSize)
            throws SQLException {
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(orderId, "orderId");
        validatePage(page, pageSize);
        expireDueForOrder(actorId, orderId, now());
        try (Connection connection = database.openConnection()) {
            connection.setAutoCommit(false);
            try {
                boolean participant;
                try (PreparedStatement access = connection.prepareStatement(
                        "SELECT requester_id, runner_id FROM orders WHERE id = ?")) {
                    access.setString(1, orderId.toString());
                    try (ResultSet result = access.executeQuery()) {
                        participant = result.next() && (actorId.toString().equals(result.getString("requester_id"))
                                || actorId.toString().equals(result.getString("runner_id")));
                    }
                }
                if (!participant) {
                    connection.commit();
                    return Optional.empty();
                }
                int total = count(connection,
                        "SELECT COUNT(*) FROM order_status_history WHERE order_id = ?", List.of(orderId.toString()));
                long offset = offset(page, pageSize);
                List<OrderHistoryEntry> entries = new ArrayList<>();
                try (PreparedStatement statement = connection.prepareStatement("""
                        SELECT h.id, h.actor_id, u.display_name AS actor_display_name, h.from_status,
                               h.to_status, h.reason, h.occurred_at_ms, h.resulting_version
                        FROM order_status_history h
                        LEFT JOIN users u ON u.id = h.actor_id
                        WHERE h.order_id = ?
                        ORDER BY h.resulting_version ASC, h.id ASC
                        LIMIT ? OFFSET ?
                        """)) {
                    statement.setString(1, orderId.toString());
                    statement.setInt(2, pageSize + 1);
                    statement.setLong(3, offset);
                    try (ResultSet result = statement.executeQuery()) {
                        while (result.next() && entries.size() < pageSize) {
                            String actor = result.getString("actor_id");
                            String from = result.getString("from_status");
                            entries.add(new OrderHistoryEntry(
                                    UUID.fromString(result.getString("id")),
                                    actor == null ? null : UUID.fromString(actor),
                                    actor == null ? "Sistem" : result.getString("actor_display_name"),
                                    from == null ? null : OrderStatus.valueOf(from),
                                    OrderStatus.valueOf(result.getString("to_status")),
                                    result.getString("reason"), result.getLong("occurred_at_ms"),
                                    result.getLong("resulting_version")));
                        }
                    }
                }
                connection.commit();
                return Optional.of(new Page<>(entries, page, pageSize, total, offset + entries.size() < total));
            } catch (SQLException | RuntimeException | Error failure) {
                rollback(connection, failure);
                throw failure;
            }
        }
    }

    public MutationOutcome create(UUID actorId, UUID operationId, byte[] payload, Draft draft) throws SQLException {
        Objects.requireNonNull(draft, "draft");
        return mutate(actorId, operationId, "ORDER_CREATE", payload, connection -> {
            long timestamp = now();
            if (draft.deadlineMs() <= timestamp) {
                return rejected(ProtocolErrorCode.INVALID_REQUEST);
            }
            UUID orderId = UUID.randomUUID();
            String publicCode = publicCode(orderId);
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO orders(id, public_code, requester_id, title, details, purchase_location,
                        private_delivery_address, notes, budget_minor, fee_minor, status, deadline_ms,
                        version, created_at_ms, updated_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'OPEN', ?, 1, ?, ?)
                    """)) {
                statement.setString(1, orderId.toString());
                statement.setString(2, publicCode);
                statement.setString(3, actorId.toString());
                statement.setString(4, draft.title());
                statement.setString(5, draft.details());
                statement.setString(6, draft.purchaseLocation());
                statement.setString(7, draft.privateDeliveryAddress());
                statement.setString(8, draft.notes());
                statement.setLong(9, draft.budgetMinor());
                statement.setLong(10, draft.feeMinor());
                statement.setLong(11, draft.deadlineMs());
                statement.setLong(12, timestamp);
                statement.setLong(13, timestamp);
                statement.executeUpdate();
            }
            insertHistory(connection, orderId, actorId, null, OrderStatus.OPEN, "", timestamp, 1);
            JsonObject result = new JsonObject();
            result.addProperty("orderId", orderId.toString());
            result.addProperty("publicCode", publicCode);
            result.addProperty("status", OrderStatus.OPEN.name());
            result.addProperty("version", 1);
            return committed(result);
        });
    }

    public MutationOutcome update(
            UUID actorId, UUID operationId, byte[] payload, UUID orderId, long expectedVersion, Draft draft)
            throws SQLException {
        Objects.requireNonNull(draft, "draft");
        return mutate(actorId, operationId, "ORDER_UPDATE", payload, connection -> {
            OrderRow current = findRow(connection, orderId);
            long timestamp = now();
            if (current == null) {
                return rejected(ProtocolErrorCode.NOT_FOUND);
            }
            if (!current.requesterId().equals(actorId)) {
                return rejected(ProtocolErrorCode.NOT_FOUND);
            }
            if (current.status() != OrderStatus.OPEN || current.deadlineMs() <= timestamp) {
                return rejected(ProtocolErrorCode.ORDER_NOT_AVAILABLE);
            }
            if (current.version() != expectedVersion || expectedVersion >= LAST_NORMAL_VERSION) {
                return rejected(ProtocolErrorCode.VERSION_CONFLICT);
            }
            if (draft.deadlineMs() <= timestamp) {
                return rejected(ProtocolErrorCode.INVALID_REQUEST);
            }
            long resultingVersion = expectedVersion + 1;
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE orders SET title = ?, details = ?, purchase_location = ?,
                        private_delivery_address = ?, notes = ?, budget_minor = ?, fee_minor = ?,
                        deadline_ms = ?, version = version + 1, updated_at_ms = MAX(updated_at_ms, ?)
                    WHERE id = ? AND requester_id = ? AND status = 'OPEN' AND runner_id IS NULL
                        AND deadline_ms > ? AND version = ?
                    """)) {
                statement.setString(1, draft.title());
                statement.setString(2, draft.details());
                statement.setString(3, draft.purchaseLocation());
                statement.setString(4, draft.privateDeliveryAddress());
                statement.setString(5, draft.notes());
                statement.setLong(6, draft.budgetMinor());
                statement.setLong(7, draft.feeMinor());
                statement.setLong(8, draft.deadlineMs());
                statement.setLong(9, timestamp);
                statement.setString(10, orderId.toString());
                statement.setString(11, actorId.toString());
                statement.setLong(12, timestamp);
                statement.setLong(13, expectedVersion);
                if (statement.executeUpdate() != 1) {
                    return rejected(ProtocolErrorCode.VERSION_CONFLICT);
                }
            }
            insertHistory(connection, orderId, actorId, OrderStatus.OPEN, OrderStatus.OPEN,
                    "ORDER_UPDATED", timestamp, resultingVersion);
            return committed(orderResult(orderId, OrderStatus.OPEN, resultingVersion));
        });
    }

    public MutationOutcome accept(UUID actorId, UUID operationId, byte[] payload, UUID orderId, long expectedVersion)
            throws SQLException {
        return mutate(actorId, operationId, "ORDER_ACCEPT", payload, connection -> {
            OrderRow current = findRow(connection, orderId);
            long timestamp = now();
            if (current == null) {
                return rejected(ProtocolErrorCode.ORDER_NOT_AVAILABLE);
            }
            if (current.requesterId().equals(actorId) || current.status() != OrderStatus.OPEN
                    || current.runnerId() != null || current.deadlineMs() <= timestamp) {
                return rejected(ProtocolErrorCode.ORDER_NOT_AVAILABLE);
            }
            if (current.version() != expectedVersion || expectedVersion >= LAST_NORMAL_VERSION) {
                return rejected(ProtocolErrorCode.VERSION_CONFLICT);
            }
            long resultingVersion = expectedVersion + 1;
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE orders SET runner_id = ?, status = 'ACCEPTED', accepted_at_ms = ?,
                        version = version + 1, updated_at_ms = MAX(updated_at_ms, ?)
                    WHERE id = ? AND requester_id <> ? AND runner_id IS NULL AND status = 'OPEN'
                        AND deadline_ms > ? AND version = ?
                    """)) {
                statement.setString(1, actorId.toString());
                statement.setLong(2, timestamp);
                statement.setLong(3, timestamp);
                statement.setString(4, orderId.toString());
                statement.setString(5, actorId.toString());
                statement.setLong(6, timestamp);
                statement.setLong(7, expectedVersion);
                if (statement.executeUpdate() != 1) {
                    return rejected(ProtocolErrorCode.VERSION_CONFLICT);
                }
            }
            insertHistory(connection, orderId, actorId, OrderStatus.OPEN, OrderStatus.ACCEPTED,
                    "", timestamp, resultingVersion);
            return committed(orderResult(orderId, OrderStatus.ACCEPTED, resultingVersion));
        });
    }

    public MutationOutcome transition(
            UUID actorId, UUID operationId, byte[] payload, UUID orderId, long expectedVersion,
            OrderStatus target, Long actualCostMinor) throws SQLException {
        Objects.requireNonNull(target, "target");
        return mutate(actorId, operationId, "ORDER_TRANSITION", payload, connection -> {
            OrderRow current = findRow(connection, orderId);
            if (current == null) {
                return rejected(ProtocolErrorCode.NOT_FOUND);
            }
            if (!actorId.equals(current.runnerId())) {
                return rejected(current.requesterId().equals(actorId)
                        ? ProtocolErrorCode.FORBIDDEN : ProtocolErrorCode.NOT_FOUND);
            }
            if (current.version() != expectedVersion || expectedVersion >= LAST_NORMAL_VERSION) {
                return rejected(ProtocolErrorCode.VERSION_CONFLICT);
            }
            boolean legalEdge = switch (current.status()) {
                case ACCEPTED -> target == OrderStatus.PURCHASING;
                case PURCHASING -> target == OrderStatus.DELIVERING;
                case DELIVERING -> target == OrderStatus.DELIVERED;
                default -> false;
            };
            if (!legalEdge) {
                return rejected(ProtocolErrorCode.INVALID_TRANSITION);
            }
            boolean recordsActualCost = current.status() == OrderStatus.PURCHASING
                    && target == OrderStatus.DELIVERING;
            if (recordsActualCost != (actualCostMinor != null)) {
                return rejected(ProtocolErrorCode.INVALID_REQUEST);
            }
            if (actualCostMinor != null && actualCostMinor < 0) {
                return rejected(ProtocolErrorCode.INVALID_REQUEST);
            }
            if (recordsActualCost && actualCostMinor > current.budgetMinor()) {
                return rejected(ProtocolErrorCode.BUDGET_EXCEEDED);
            }

            long timestamp = now();
            long resultingVersion = expectedVersion + 1;
            int updated;
            if (recordsActualCost) {
                try (PreparedStatement statement = connection.prepareStatement("""
                        UPDATE orders SET status = ?, actual_cost_minor = ?, version = version + 1,
                            updated_at_ms = MAX(updated_at_ms, ?)
                        WHERE id = ? AND runner_id = ? AND status = ? AND version = ? AND budget_minor >= ?
                        """)) {
                    statement.setString(1, target.name());
                    statement.setLong(2, actualCostMinor);
                    statement.setLong(3, timestamp);
                    statement.setString(4, orderId.toString());
                    statement.setString(5, actorId.toString());
                    statement.setString(6, current.status().name());
                    statement.setLong(7, expectedVersion);
                    statement.setLong(8, actualCostMinor);
                    updated = statement.executeUpdate();
                }
            } else {
                try (PreparedStatement statement = connection.prepareStatement("""
                        UPDATE orders SET status = ?, version = version + 1,
                            updated_at_ms = MAX(updated_at_ms, ?)
                        WHERE id = ? AND runner_id = ? AND status = ? AND version = ?
                        """)) {
                    statement.setString(1, target.name());
                    statement.setLong(2, timestamp);
                    statement.setString(3, orderId.toString());
                    statement.setString(4, actorId.toString());
                    statement.setString(5, current.status().name());
                    statement.setLong(6, expectedVersion);
                    updated = statement.executeUpdate();
                }
            }
            if (updated != 1) {
                return rejected(ProtocolErrorCode.VERSION_CONFLICT);
            }
            if (target == OrderStatus.DELIVERING || target == OrderStatus.DELIVERED) {
                clearPendingBudgetRequest(connection, orderId, resultingVersion, timestamp);
            }
            insertHistory(connection, orderId, actorId, current.status(), target,
                    transitionReason(current.status(), target), timestamp, resultingVersion);
            return committed(orderResult(orderId, target, resultingVersion));
        });
    }

    public MutationOutcome confirm(
            UUID actorId, UUID operationId, byte[] payload, UUID orderId, long expectedVersion)
            throws SQLException {
        return mutate(actorId, operationId, "ORDER_CONFIRM", payload, connection -> {
            OrderRow current = findRow(connection, orderId);
            if (current == null) {
                return rejected(ProtocolErrorCode.NOT_FOUND);
            }
            if (!actorId.equals(current.requesterId())) {
                return rejected(actorId.equals(current.runnerId())
                        ? ProtocolErrorCode.FORBIDDEN : ProtocolErrorCode.NOT_FOUND);
            }
            if (current.version() != expectedVersion || expectedVersion >= LAST_NORMAL_VERSION) {
                return rejected(ProtocolErrorCode.VERSION_CONFLICT);
            }
            if (current.status() != OrderStatus.DELIVERED) {
                return rejected(ProtocolErrorCode.INVALID_TRANSITION);
            }

            long timestamp = now();
            long resultingVersion = expectedVersion + 1;
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE orders SET status = 'COMPLETED', version = version + 1,
                        updated_at_ms = MAX(updated_at_ms, ?)
                    WHERE id = ? AND requester_id = ? AND status = 'DELIVERED' AND version = ?
                    """)) {
                statement.setLong(1, timestamp);
                statement.setString(2, orderId.toString());
                statement.setString(3, actorId.toString());
                statement.setLong(4, expectedVersion);
                if (statement.executeUpdate() != 1) {
                    return rejected(ProtocolErrorCode.VERSION_CONFLICT);
                }
            }
            clearPendingBudgetRequest(connection, orderId, resultingVersion, timestamp);
            insertHistory(connection, orderId, actorId, OrderStatus.DELIVERED, OrderStatus.COMPLETED,
                    "REQUESTER_CONFIRMED_DELIVERY", timestamp, resultingVersion);
            return committed(orderResult(orderId, OrderStatus.COMPLETED, resultingVersion));
        });
    }

    private static String transitionReason(OrderStatus from, OrderStatus to) {
        if (from == OrderStatus.ACCEPTED && to == OrderStatus.PURCHASING) {
            return "RUNNER_STARTED_PURCHASE";
        }
        if (from == OrderStatus.PURCHASING && to == OrderStatus.DELIVERING) {
            return "RUNNER_RECORDED_PURCHASE_COST";
        }
        return "RUNNER_REPORTED_DELIVERY";
    }

    public MutationOutcome cancel(
            UUID actorId, UUID operationId, byte[] payload, UUID orderId, long expectedVersion,
            String reason, Boolean purchaseFailed) throws SQLException {
        return mutate(actorId, operationId, "ORDER_CANCEL", payload, connection -> {
            OrderRow current = findRow(connection, orderId);
            long timestamp = now();
            if (current == null) {
                return rejected(ProtocolErrorCode.NOT_FOUND);
            }
            boolean requesterCancel = current.requesterId().equals(actorId)
                    && current.status() == OrderStatus.OPEN && current.deadlineMs() > timestamp
                    && purchaseFailed == null;
            boolean runnerAcceptedCancel = actorId.equals(current.runnerId())
                    && current.status() == OrderStatus.ACCEPTED && purchaseFailed == null
                    && reason != null && !reason.isBlank();
            boolean runnerFailedPurchaseCancel = actorId.equals(current.runnerId())
                    && current.status() == OrderStatus.PURCHASING && Boolean.TRUE.equals(purchaseFailed)
                    && reason != null && !reason.isBlank();
            if (!requesterCancel && !runnerAcceptedCancel && !runnerFailedPurchaseCancel) {
                if (!current.requesterId().equals(actorId) && !actorId.equals(current.runnerId())) {
                    return rejected(ProtocolErrorCode.NOT_FOUND);
                }
                if (current.status() == OrderStatus.OPEN && current.deadlineMs() <= timestamp) {
                    return rejected(ProtocolErrorCode.ORDER_NOT_AVAILABLE);
                }
                return rejected(ProtocolErrorCode.INVALID_TRANSITION);
            }
            if (current.version() != expectedVersion || expectedVersion >= LAST_NORMAL_VERSION) {
                return rejected(ProtocolErrorCode.VERSION_CONFLICT);
            }
            long resultingVersion = expectedVersion + 1;
            String actorPredicate = requesterCancel
                    ? "requester_id = ? AND runner_id IS NULL AND status = 'OPEN' AND deadline_ms > ?"
                    : "runner_id = ? AND status = ?";
            try (PreparedStatement statement = connection.prepareStatement("""
                    UPDATE orders SET status = 'CANCELLED', version = version + 1,
                        updated_at_ms = MAX(updated_at_ms, ?)
                    WHERE id = ? AND version = ? AND %s
                    """.formatted(actorPredicate))) {
                statement.setLong(1, timestamp);
                statement.setString(2, orderId.toString());
                statement.setLong(3, expectedVersion);
                statement.setString(4, actorId.toString());
                if (requesterCancel) {
                    statement.setLong(5, timestamp);
                } else {
                    statement.setString(5, current.status().name());
                }
                if (statement.executeUpdate() != 1) {
                    return rejected(ProtocolErrorCode.VERSION_CONFLICT);
                }
            }
            clearPendingBudgetRequest(connection, orderId, resultingVersion, timestamp);
            insertHistory(connection, orderId, actorId, current.status(), OrderStatus.CANCELLED,
                    reason == null ? "" : reason, timestamp, resultingVersion);
            return committed(orderResult(orderId, OrderStatus.CANCELLED, resultingVersion));
        });
    }

    /** Expires a bounded due batch; the application repeats this on a single scheduled worker. */
    public int expireDue() throws SQLException {
        long timestamp = now();
        return writes.write(connection -> expireDueInTransaction(connection,
                "WHERE status = 'OPEN' AND deadline_ms <= ?", List.of(timestamp), timestamp));
    }

    /** A cancellable variant used only by the scheduled maintenance worker. */
    public int expireDueInterruptibly() throws SQLException, InterruptedException {
        long timestamp = now();
        return writes.writeInterruptibly(connection -> expireDueInTransaction(connection,
                "WHERE status = 'OPEN' AND deadline_ms <= ?", List.of(timestamp), timestamp));
    }

    private void expireDueForActor(UUID actorId, long timestamp) throws SQLException {
        List<Object> values = List.of(actorId.toString(), timestamp);
        if (!hasDueOrders("SELECT 1 FROM orders WHERE status = 'OPEN' AND requester_id = ? AND deadline_ms <= ? LIMIT 1",
                values)) {
            return;
        }
        writes.write(connection -> expireDueInTransaction(connection,
                "WHERE status = 'OPEN' AND requester_id = ? AND deadline_ms <= ?", values, timestamp));
    }

    private void expireDueForOrder(UUID actorId, UUID orderId, long timestamp) throws SQLException {
        List<Object> probeValues = List.of(orderId.toString(), actorId.toString(), timestamp);
        if (!hasDueOrders("SELECT 1 FROM orders WHERE status = 'OPEN' AND id = ? AND requester_id = ? "
                + "AND deadline_ms <= ? LIMIT 1",
                probeValues)) {
            return;
        }
        List<Object> expiryValues = List.of(orderId.toString(), timestamp);
        writes.write(connection -> expireDueInTransaction(connection,
                "WHERE status = 'OPEN' AND id = ? AND deadline_ms <= ?", expiryValues, timestamp));
    }

    private boolean hasDueOrders(String sql, List<Object> values) throws SQLException {
        try (Connection connection = database.openConnection(); PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, values);
            try (ResultSet result = statement.executeQuery()) {
                return result.next();
            }
        }
    }

    private int expireDueInTransaction(
            Connection connection, String filter, List<Object> values, long timestamp) throws SQLException {
        List<DueOrder> due = new ArrayList<>();
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT id, version FROM orders %s ORDER BY deadline_ms ASC, id ASC LIMIT ?
                """.formatted(filter))) {
            bind(statement, values);
            statement.setInt(values.size() + 1, MAX_EXPIRY_BATCH);
            try (ResultSet result = statement.executeQuery()) {
                while (result.next()) {
                    due.add(new DueOrder(UUID.fromString(result.getString("id")), result.getLong("version")));
                }
            }
        }
        int changed = 0;
        for (DueOrder order : due) {
            if (order.version() >= Long.MAX_VALUE) {
                continue;
            }
            long resultingVersion = order.version() + 1;
            try (PreparedStatement update = connection.prepareStatement("""
                    UPDATE orders SET status = 'EXPIRED', version = version + 1,
                        updated_at_ms = MAX(updated_at_ms, ?)
                    WHERE id = ? AND status = 'OPEN' AND deadline_ms <= ? AND version = ?
                    """)) {
                    update.setLong(1, timestamp);
                update.setString(2, order.id().toString());
                    update.setLong(3, timestamp);
                update.setLong(4, order.version());
                if (update.executeUpdate() == 1) {
                    clearPendingBudgetRequest(connection, order.id(), resultingVersion, timestamp);
                    insertHistory(connection, order.id(), null, OrderStatus.OPEN, OrderStatus.EXPIRED,
                            "Tenggat penerimaan telah berakhir.", timestamp, resultingVersion);
                    changed++;
                }
            }
        }
        return changed;
    }

    public Optional<JsonObject> operationStatus(UUID actorId, UUID operationId) throws SQLException {
        return operations.find(actorId, operationId).map(bytes -> JsonParser.parseString(
                new String(bytes, StandardCharsets.UTF_8)).getAsJsonObject());
    }

    private MutationOutcome mutate(
            UUID actorId, UUID operationId, String action, byte[] payload, Mutation mutation) throws SQLException {
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(payload, "payload");
        OperationIdentity identity = OperationIdentity.forCanonicalPayload(actorId, operationId, action, payload);
        IdempotencyResult stored = operations.execute(identity, mutation::execute);
        JsonObject envelope = JsonParser.parseString(new String(stored.resultJson(), StandardCharsets.UTF_8))
                .getAsJsonObject();
        String state = requiredString(envelope, "state");
        if ("COMMITTED".equals(state)) {
            JsonObject result = envelope.getAsJsonObject("result");
            if (result == null) {
                throw new SQLException("Stored order operation has no result");
            }
            return MutationOutcome.committed(result, stored.replayed());
        }
        if ("REJECTED".equals(state)) {
            try {
                return MutationOutcome.rejected(
                        ProtocolErrorCode.valueOf(requiredString(envelope, "errorCode")), stored.replayed());
            } catch (IllegalArgumentException exception) {
                throw new SQLException("Stored order operation has an invalid error code", exception);
            }
        }
        throw new SQLException("Stored order operation has an invalid outcome");
    }

    private Page<OrderListItem> pageOrders(QueryFilter filter, int page, int pageSize) throws SQLException {
        try (Connection connection = database.openConnection()) {
            connection.setAutoCommit(false);
            try {
                int total = count(connection, "SELECT COUNT(*) FROM orders o " + filter.sql(), filter.values());
                long offset = offset(page, pageSize);
                List<OrderListItem> orders = new ArrayList<>();
                try (PreparedStatement statement = connection.prepareStatement(LIST_PROJECTION + " " + filter.sql()
                        + " ORDER BY o.created_at_ms DESC, o.id DESC LIMIT ? OFFSET ?")) {
                    bind(statement, filter.values());
                    statement.setInt(filter.values().size() + 1, pageSize + 1);
                    statement.setLong(filter.values().size() + 2, offset);
                    try (ResultSet result = statement.executeQuery()) {
                        while (result.next() && orders.size() < pageSize) {
                            orders.add(readListItem(result));
                        }
                    }
                }
                connection.commit();
                return new Page<>(orders, page, pageSize, total, offset + orders.size() < total);
            } catch (SQLException | RuntimeException | Error failure) {
                rollback(connection, failure);
                throw failure;
            }
        }
    }

    private static int count(Connection connection, String sql, List<Object> values) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            bind(statement, values);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new SQLException("Count query returned no row");
                }
                long count = result.getLong(1);
                if (count > Integer.MAX_VALUE) {
                    throw new SQLException("Page count exceeds the supported range");
                }
                return Math.toIntExact(count);
            }
        }
    }

    private static void bind(PreparedStatement statement, List<Object> values) throws SQLException {
        for (int index = 0; index < values.size(); index++) {
            Object value = values.get(index);
            int parameter = index + 1;
            if (value instanceof String string) {
                statement.setString(parameter, string);
            } else if (value instanceof Long number) {
                statement.setLong(parameter, number);
            } else {
                throw new SQLException("Unsupported internal order query parameter");
            }
        }
    }

    private static OrderListItem readListItem(ResultSet result) throws SQLException {
        String runner = result.getString("runner_id");
        long actualValue = result.getLong("actual_cost_minor");
        Long actual = result.wasNull() ? null : actualValue;
        long acceptedValue = result.getLong("accepted_at_ms");
        Long accepted = result.wasNull() ? null : acceptedValue;
        return new OrderListItem(
                UUID.fromString(result.getString("id")), result.getString("public_code"),
                UUID.fromString(result.getString("requester_id")), result.getString("requester_display_name"),
                runner == null ? null : UUID.fromString(runner), result.getString("runner_display_name"),
                result.getString("title"), result.getString("purchase_location"),
                result.getLong("budget_minor"), result.getLong("fee_minor"), actual,
                OrderStatus.valueOf(result.getString("status")), result.getLong("deadline_ms"),
                result.getLong("version"), result.getLong("created_at_ms"),
                result.getLong("updated_at_ms"), accepted);
    }

    private static OrderSummary readSummary(ResultSet result) throws SQLException {
        String runner = result.getString("runner_id");
        long actualValue = result.getLong("actual_cost_minor");
        Long actual = result.wasNull() ? null : actualValue;
        long acceptedValue = result.getLong("accepted_at_ms");
        Long accepted = result.wasNull() ? null : acceptedValue;
        return new OrderSummary(
                UUID.fromString(result.getString("id")), result.getString("public_code"),
                UUID.fromString(result.getString("requester_id")), result.getString("requester_display_name"),
                runner == null ? null : UUID.fromString(runner), result.getString("runner_display_name"),
                result.getString("title"), result.getString("details"), result.getString("purchase_location"),
                result.getString("private_delivery_address"), result.getString("notes"),
                result.getLong("budget_minor"), result.getLong("fee_minor"), actual,
                OrderStatus.valueOf(result.getString("status")), result.getLong("deadline_ms"),
                result.getLong("version"), result.getLong("created_at_ms"), result.getLong("updated_at_ms"),
                accepted);
    }

    private static OrderSummary withoutPrivateAddress(OrderSummary order) {
        return new OrderSummary(order.id(), order.publicCode(), order.requesterId(), order.requesterDisplayName(),
                order.runnerId(), order.runnerDisplayName(), order.title(), order.details(), order.purchaseLocation(),
                null, order.notes(), order.budgetMinor(), order.feeMinor(), order.actualCostMinor(), order.status(),
                order.deadlineMs(), order.version(), order.createdAtMs(), order.updatedAtMs(), order.acceptedAtMs());
    }

    private static OrderRow findRow(Connection connection, UUID orderId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT requester_id, runner_id, status, deadline_ms, version, budget_minor
                FROM orders WHERE id = ?
                """)) {
            statement.setString(1, orderId.toString());
            try (ResultSet result = statement.executeQuery()) {
                return result.next() ? new OrderRow(UUID.fromString(result.getString("requester_id")),
                        nullableUuid(result.getString("runner_id")), OrderStatus.valueOf(result.getString("status")),
                        result.getLong("deadline_ms"), result.getLong("version"), result.getLong("budget_minor")) : null;
            }
        }
    }

    private static UUID nullableUuid(String value) {
        return value == null ? null : UUID.fromString(value);
    }

    private static void insertHistory(
            Connection connection, UUID orderId, UUID actorId, OrderStatus from, OrderStatus to,
            String reason, long timestamp, long resultingVersion) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO order_status_history(id, order_id, actor_id, from_status, to_status, reason,
                    occurred_at_ms, resulting_version)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, UUID.randomUUID().toString());
            statement.setString(2, orderId.toString());
            if (actorId == null) {
                statement.setNull(3, java.sql.Types.VARCHAR);
            } else {
                statement.setString(3, actorId.toString());
            }
            if (from == null) {
                statement.setNull(4, java.sql.Types.VARCHAR);
            } else {
                statement.setString(4, from.name());
            }
            statement.setString(5, to.name());
            statement.setString(6, reason);
            statement.setLong(7, timestamp);
            statement.setLong(8, resultingVersion);
            statement.executeUpdate();
        }
    }

    /** Clears any still-pending proposal as part of the same order-state transaction and version. */
    private static void clearPendingBudgetRequest(
            Connection connection, UUID orderId, long resultingOrderVersion, long timestamp) throws SQLException {
        int cleared;
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE budget_requests SET state = 'CLEARED', decision_at_ms = ?, order_version = ?,
                    version = version + 1
                WHERE order_id = ? AND state = 'PENDING' AND version < ?
                """)) {
            statement.setLong(1, timestamp);
            statement.setLong(2, resultingOrderVersion);
            statement.setString(3, orderId.toString());
            statement.setLong(4, Long.MAX_VALUE);
            cleared = statement.executeUpdate();
        }
        if (cleared == 0) {
            try (PreparedStatement statement = connection.prepareStatement(
                    "SELECT 1 FROM budget_requests WHERE order_id = ? AND state = 'PENDING' LIMIT 1")) {
                statement.setString(1, orderId.toString());
                try (ResultSet row = statement.executeQuery()) {
                    if (row.next()) {
                        throw new SQLException("Pending budget request version is exhausted");
                    }
                }
            }
        }
    }

    private static JsonObject orderResult(UUID orderId, OrderStatus status, long version) {
        JsonObject result = new JsonObject();
        result.addProperty("orderId", orderId.toString());
        result.addProperty("status", status.name());
        result.addProperty("version", version);
        return result;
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

    private static String requiredString(JsonObject object, String key) throws SQLException {
        if (!object.has(key) || !object.get(key).isJsonPrimitive()
                || !object.getAsJsonPrimitive(key).isString()) {
            throw new SQLException("Stored order outcome is malformed");
        }
        return object.get(key).getAsString();
    }

    private long now() throws SQLException {
        long timestamp = clock.millis();
        if (timestamp < 0) {
            throw new SQLException("Server time must not precede the Unix epoch");
        }
        return timestamp;
    }

    private static String publicCode(UUID id) {
        return "NY-" + id.toString().replace("-", "").substring(0, 26).toUpperCase(java.util.Locale.ROOT);
    }

    private static long offset(int page, int pageSize) {
        return Math.multiplyExact((long) page, pageSize);
    }

    private static void validatePage(int page, int pageSize) {
        if (page < 0 || page > 20_000 || pageSize < 1 || pageSize > 10) {
            throw new IllegalArgumentException("Page is outside the supported range");
        }
    }

    private static void rollback(Connection connection, Throwable failure) {
        try {
            connection.rollback();
        } catch (SQLException rollbackFailure) {
            failure.addSuppressed(rollbackFailure);
        }
    }

    @FunctionalInterface
    private interface Mutation {
        byte[] execute(Connection connection) throws SQLException;
    }

    private record OrderRow(
            UUID requesterId, UUID runnerId, OrderStatus status, long deadlineMs, long version, long budgetMinor) { }
    private record DueOrder(UUID id, long version) { }
    private record QueryFilter(String sql, List<Object> values) {
        private QueryFilter {
            values = List.copyOf(values);
        }
    }

    public record Draft(
            String title, String details, String purchaseLocation, String privateDeliveryAddress,
            String notes, long budgetMinor, long feeMinor, long deadlineMs) { }

    public record MutationOutcome(
            boolean committed, boolean replayed, JsonObject result, ProtocolErrorCode errorCode) {
        static MutationOutcome committed(JsonObject result, boolean replayed) {
            return new MutationOutcome(true, replayed, result.deepCopy(), null);
        }

        static MutationOutcome rejected(ProtocolErrorCode code, boolean replayed) {
            return new MutationOutcome(false, replayed, null, Objects.requireNonNull(code, "code"));
        }

        @Override
        public JsonObject result() {
            return result == null ? null : result.deepCopy();
        }
    }

    public record Page<T>(List<T> items, int page, int pageSize, int totalItems, boolean hasMore) {
        public Page {
            items = List.copyOf(items);
        }
    }
}
