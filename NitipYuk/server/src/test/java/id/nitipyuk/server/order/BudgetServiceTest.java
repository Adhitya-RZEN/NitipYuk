package id.nitipyuk.server.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.Gson;
import id.nitipyuk.server.persistence.IdempotencyConflictException;
import id.nitipyuk.server.persistence.IdempotencyStore;
import id.nitipyuk.server.persistence.SqliteDatabase;
import id.nitipyuk.server.persistence.WriteCoordinator;
import id.nitipyuk.server.security.SessionRegistry;
import id.nitipyuk.shared.order.OrderStatus;
import id.nitipyuk.shared.protocol.P1Actions;
import id.nitipyuk.shared.protocol.ProtocolErrorCode;
import id.nitipyuk.shared.protocol.ProtocolEnvelope;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class BudgetServiceTest {
    private static final long NOW = 1_800_000_000_000L;
    @TempDir Path temp;

    @Test
    void proposalAndApprovalAreAtomicVersionedAndIdempotent() throws Exception {
        try (Fixture fixture = new Fixture(temp.resolve("budget-approve.sqlite"))) {
            JsonObject initial = fixture.service.get(fixture.requester, fixture.order);
            assertEquals(1000, initial.get("budgetMinor").getAsLong());
            assertFalse(initial.has("request"));
            assertNull(fixture.service.get(fixture.outsider, fixture.order));

            UUID proposalOperation = UUID.randomUUID();
            byte[] proposalPayload = payload("proposal-1500");
            BudgetService.MutationOutcome proposed = fixture.service.propose(fixture.runner, proposalOperation,
                    proposalPayload, fixture.order, 2, 1500);
            assertTrue(proposed.committed());
            assertFalse(proposed.replayed());
            UUID requestId = UUID.fromString(proposed.result().get("budgetRequestId").getAsString());
            assertEquals(1500, proposed.result().get("proposedBudgetMinor").getAsLong());
            assertEquals(1, proposed.result().get("requestVersion").getAsLong());
            assertEquals(3, proposed.result().get("version").getAsLong());
            assertEquals(3, fixture.version());
            assertEquals(1000, fixture.activeBudget());
            assertEquals("PENDING", fixture.requestState(requestId));

            BudgetService.MutationOutcome replayedProposal = fixture.service.propose(fixture.runner,
                    proposalOperation, proposalPayload, fixture.order, 2, 1500);
            assertTrue(replayedProposal.committed());
            assertTrue(replayedProposal.replayed());
            assertEquals(requestId, UUID.fromString(replayedProposal.result().get("budgetRequestId").getAsString()));
            assertEquals(1, fixture.count("SELECT COUNT(*) FROM budget_requests"));

            JsonObject requesterView = fixture.service.get(fixture.requester, fixture.order);
            assertEquals(1000, requesterView.get("budgetMinor").getAsLong());
            JsonObject pending = requesterView.getAsJsonObject("request");
            assertEquals(1500, pending.get("proposedBudgetMinor").getAsLong());
            assertEquals("PENDING", pending.get("state").getAsString());
            assertEquals(3, pending.get("orderVersion").getAsLong());

            UUID decisionOperation = UUID.randomUUID();
            byte[] decisionPayload = payload("approve-1500");
            BudgetService.MutationOutcome approved = fixture.service.decide(fixture.requester, decisionOperation,
                    decisionPayload, fixture.order, 3, requestId, 1, BudgetService.Decision.APPROVE);
            assertTrue(approved.committed());
            assertFalse(approved.replayed());
            assertEquals(4, fixture.version());
            assertEquals(1500, fixture.activeBudget());
            assertEquals("APPROVED", fixture.requestState(requestId));
            assertEquals(4, fixture.requestOrderVersion(requestId));
            assertEquals("BUDGET_PROPOSED", fixture.historyReason(3));
            assertEquals("BUDGET_APPROVED", fixture.historyReason(4));

            BudgetService.MutationOutcome decisionReplay = fixture.service.decide(fixture.requester,
                    decisionOperation, decisionPayload, fixture.order, 3, requestId, 1, BudgetService.Decision.APPROVE);
            assertTrue(decisionReplay.committed());
            assertTrue(decisionReplay.replayed());
            assertEquals(4, fixture.version());
            assertEquals(2, fixture.count("SELECT COUNT(*) FROM processed_operations"));
        }
    }

    @Test
    void unauthorizedActorsStaleVersionsAndIllegalAmountsCannotMutate() throws Exception {
        try (Fixture fixture = new Fixture(temp.resolve("budget-rejections.sqlite"))) {
            BudgetService.MutationOutcome wrongRole = fixture.service.propose(fixture.requester, UUID.randomUUID(),
                    payload("wrong-role"), fixture.order, 2, 1500);
            assertRejected(wrongRole, ProtocolErrorCode.FORBIDDEN);
            BudgetService.MutationOutcome outsider = fixture.service.propose(fixture.outsider, UUID.randomUUID(),
                    payload("outsider"), fixture.order, 2, 1500);
            assertRejected(outsider, ProtocolErrorCode.NOT_FOUND);
            BudgetService.MutationOutcome notAnIncrease = fixture.service.propose(fixture.runner,
                    UUID.randomUUID(), payload("not-increase"), fixture.order, 2, 1000);
            assertRejected(notAnIncrease, ProtocolErrorCode.BUDGET_EXCEEDED);
            BudgetService.MutationOutcome stale = fixture.service.propose(fixture.runner,
                    UUID.randomUUID(), payload("stale"), fixture.order, 1, 1500);
            assertRejected(stale, ProtocolErrorCode.VERSION_CONFLICT);

            UUID requestId = fixture.addPendingRequest(1500, 1, 1);
            BudgetService.MutationOutcome wrongDecider = fixture.service.decide(fixture.runner, UUID.randomUUID(),
                    payload("wrong-decider"), fixture.order, 2, requestId, 1, BudgetService.Decision.APPROVE);
            assertRejected(wrongDecider, ProtocolErrorCode.FORBIDDEN);
            BudgetService.MutationOutcome staleRequest = fixture.service.decide(fixture.requester,
                    UUID.randomUUID(), payload("stale-request"), fixture.order, 2, requestId, 2,
                    BudgetService.Decision.APPROVE);
            assertRejected(staleRequest, ProtocolErrorCode.VERSION_CONFLICT);
            assertEquals(2, fixture.version());
            assertEquals(1000, fixture.activeBudget());
            assertEquals("PENDING", fixture.requestState(requestId));
        }
    }

    @Test
    void pendingDoesNotChangeActiveBudgetAndRejectRecordsVersionedHistory() throws Exception {
        try (Fixture fixture = new Fixture(temp.resolve("budget-reject.sqlite"))) {
            UUID pending = fixture.addPendingRequest(1700, 1, 1);
            assertEquals(1000, fixture.activeBudget());
            BudgetService.MutationOutcome rejected = fixture.service.decide(fixture.requester, UUID.randomUUID(),
                    payload("reject"), fixture.order, 2, pending, 1, BudgetService.Decision.REJECT);
            assertTrue(rejected.committed());
            assertEquals(1000, fixture.activeBudget());
            assertEquals("REJECTED", fixture.requestState(pending));
            assertEquals("BUDGET_REJECTED", fixture.historyReason(3));
            JsonObject result = fixture.service.get(fixture.runner, fixture.order);
            assertEquals("REJECTED", result.getAsJsonObject("request").get("state").getAsString());
        }
    }

    @Test
    void integerOverflowIsRejectedWithoutChangingOrder() throws Exception {
        try (Fixture fixture = new Fixture(temp.resolve("budget-overflow.sqlite"))) {
            fixture.setFee(Long.MAX_VALUE - 999);
            BudgetService.MutationOutcome overflow = fixture.service.propose(fixture.runner,
                    UUID.randomUUID(), payload("overflow"), fixture.order, 2, 1001);
            assertRejected(overflow, ProtocolErrorCode.BUDGET_EXCEEDED);
            assertEquals(2, fixture.version());
            assertEquals(1000, fixture.activeBudget());
            assertEquals(0, fixture.count("SELECT COUNT(*) FROM budget_requests"));
            // No product-specific Rupiah ceiling is inferred: a bounded, non-overflowing signed-long amount is valid.
            fixture.setFee(0);
            BudgetService.MutationOutcome high = fixture.service.propose(fixture.runner,
                    UUID.randomUUID(), payload("large-valid"), fixture.order, 2, Long.MAX_VALUE - 1);
            assertTrue(high.committed());
        }
    }

    @Test
    void requestInsertFailureRollsBackVersionHistoryAndIdempotency() throws Exception {
        try (Fixture fixture = new Fixture(temp.resolve("budget-rollback.sqlite"))) {
            try (Connection connection = fixture.database.openConnection(); Statement statement = connection.createStatement()) {
                statement.execute("CREATE TRIGGER reject_budget_insert BEFORE INSERT ON budget_requests "
                        + "BEGIN SELECT RAISE(ABORT, 'synthetic rollback'); END");
            }
            UUID operation = UUID.randomUUID();
            byte[] samePayload = payload("rollback");
            assertThrows(java.sql.SQLException.class, () -> fixture.service.propose(fixture.runner, operation,
                    samePayload, fixture.order, 2, 1500));
            assertEquals(2, fixture.version());
            assertEquals(2, fixture.historyCount());
            assertEquals(0, fixture.count("SELECT COUNT(*) FROM processed_operations"));
            assertEquals(0, fixture.count("SELECT COUNT(*) FROM budget_requests"));
            try (Connection connection = fixture.database.openConnection(); Statement statement = connection.createStatement()) {
                statement.execute("DROP TRIGGER reject_budget_insert");
            }
            assertTrue(fixture.service.propose(fixture.runner, operation, samePayload,
                    fixture.order, 2, 1500).committed());
        }
    }

    @Test
    void reusedOperationIdWithChangedPayloadConflicts() throws Exception {
        try (Fixture fixture = new Fixture(temp.resolve("budget-op-conflict.sqlite"))) {
            UUID operation = UUID.randomUUID();
            assertTrue(fixture.service.propose(fixture.runner, operation, payload("first"),
                    fixture.order, 2, 1500).committed());
            assertThrows(IdempotencyConflictException.class, () -> fixture.service.propose(fixture.runner,
                    operation, payload("different"), fixture.order, 2, 1500));
            assertEquals(3, fixture.version());
        }
    }

    @Test
    void handlerPublishesOnlyFreshCommittedMutationsAndIsolatesPublisherFailure() throws Exception {
        try (Fixture fixture = new Fixture(temp.resolve("budget-hints.sqlite"))) {
            SessionRegistry sessions = new SessionRegistry(java.time.Duration.ofHours(12), 10,
                    Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC));
            UUID connection = UUID.randomUUID();
            sessions.openConnection(connection);
            sessions.issueForLiveConnection(connection, fixture.runner).orElseThrow();
            AtomicInteger published = new AtomicInteger();
            BudgetRequestHandler handler = new BudgetRequestHandler(fixture.service, sessions, (actor, result) -> {
                assertEquals(fixture.runner, actor);
                assertEquals(fixture.order.toString(), result.get("orderId").getAsString());
                published.incrementAndGet();
                throw new IllegalStateException("synthetic fanout failure");
            });
            JsonObject body = new JsonObject();
            body.addProperty("orderId", fixture.order.toString());
            body.addProperty("expectedVersion", 2);
            body.addProperty("proposedBudgetMinor", 1500);
            UUID operationId = UUID.randomUUID();
            ProtocolEnvelope request = ProtocolEnvelope.request(UUID.randomUUID().toString(),
                    operationId.toString(), P1Actions.BUDGET_PROPOSE, body);
            JsonObject response = handler.handle(connection.toString(), request);
            assertEquals(3, response.get("version").getAsLong());
            JsonObject replay = handler.handle(connection.toString(), request);
            assertEquals(response, replay);
            assertEquals(1, published.get());
        }
    }

    @Test
    void fulfillmentTransitionAtomicallyClearsPendingProposalWithoutUsingItAsActiveBudget() throws Exception {
        try (Fixture fixture = new Fixture(temp.resolve("budget-clear-on-delivery.sqlite"))) {
            OrderService orders = new OrderService(fixture.database, fixture.writes,
                    new IdempotencyStore(fixture.writes), Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC));
            OrderService.MutationOutcome purchasing = orders.transition(fixture.runner, UUID.randomUUID(),
                    orderPayload(fixture.order, 2, "PURCHASING", null), fixture.order, 2,
                    id.nitipyuk.shared.order.OrderStatus.PURCHASING, null);
            assertTrue(purchasing.committed());
            assertEquals(3, fixture.version());

            UUID proposalId = UUID.randomUUID();
            BudgetService.MutationOutcome proposal = fixture.service.propose(fixture.runner, proposalId,
                    payload("pending-proposal"), fixture.order, 3, 1500);
            assertTrue(proposal.committed());
            UUID requestId = UUID.fromString(proposal.result().get("budgetRequestId").getAsString());
            assertEquals(1000, fixture.activeBudget(), "a pending proposal must not raise the actual-cost cap");
            assertEquals(4, fixture.version());

            OrderService.MutationOutcome aboveActiveCap = orders.transition(fixture.runner, UUID.randomUUID(),
                    orderPayload(fixture.order, 4, "DELIVERING", 1001L), fixture.order, 4,
                    id.nitipyuk.shared.order.OrderStatus.DELIVERING, 1001L);
            assertFalse(aboveActiveCap.committed());
            assertEquals(ProtocolErrorCode.BUDGET_EXCEEDED, aboveActiveCap.errorCode());
            assertEquals("PENDING", fixture.requestState(requestId));
            assertEquals(4, fixture.version());

            OrderService.MutationOutcome delivering = orders.transition(fixture.runner, UUID.randomUUID(),
                    orderPayload(fixture.order, 4, "DELIVERING", 1000L), fixture.order, 4,
                    id.nitipyuk.shared.order.OrderStatus.DELIVERING, 1000L);
            assertTrue(delivering.committed());
            assertEquals(5, fixture.version());
            assertEquals("CLEARED", fixture.requestState(requestId));
            assertEquals(5, fixture.requestOrderVersion(requestId));
            assertEquals(2, fixture.requestVersion(requestId));
            assertEquals(5, fixture.historyCount(), "clearing shares the transition's one history version");
            assertEquals("RUNNER_RECORDED_PURCHASE_COST", fixture.historyReason(5));
        }
    }

    @Test
    void concurrentProposalAndFulfillmentAtSameVersionHaveOneSerializedWinner() throws Exception {
        try (Fixture fixture = new Fixture(temp.resolve("budget-fulfillment-race.sqlite"))) {
            OrderService orders = new OrderService(fixture.database, fixture.writes,
                    new IdempotencyStore(fixture.writes), Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC));
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch release = new CountDownLatch(1);
            try (var executor = Executors.newFixedThreadPool(2)) {
                Future<BudgetService.MutationOutcome> proposal = executor.submit(() -> {
                    ready.countDown();
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                    return fixture.service.propose(fixture.runner, UUID.randomUUID(),
                            payload("race-proposal"), fixture.order, 2, 1500);
                });
                Future<OrderService.MutationOutcome> fulfillment = executor.submit(() -> {
                    ready.countDown();
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                    return orders.transition(fixture.runner, UUID.randomUUID(),
                            orderPayload(fixture.order, 2, "PURCHASING", null), fixture.order, 2,
                            id.nitipyuk.shared.order.OrderStatus.PURCHASING, null);
                });
                assertTrue(ready.await(5, TimeUnit.SECONDS));
                release.countDown();
                BudgetService.MutationOutcome proposed = proposal.get(10, TimeUnit.SECONDS);
                OrderService.MutationOutcome fulfilled = fulfillment.get(10, TimeUnit.SECONDS);
                assertTrue(proposed.committed() ^ fulfilled.committed());
                assertEquals(3, fixture.version());
                assertEquals(3, fixture.historyCount());
                assertEquals(proposed.committed() ? 1 : 0,
                        fixture.count("SELECT COUNT(*) FROM budget_requests WHERE state = 'PENDING'"));
                assertEquals(proposed.committed(), "ACCEPTED".equals(fixture.orderStatus()));
            }
        }
    }

    @Test
    void acceptedOrderCancellationClearsProposalInItsSingleTransitionVersion() throws Exception {
        try (Fixture fixture = new Fixture(temp.resolve("budget-clear-on-cancel.sqlite"))) {
            BudgetService.MutationOutcome proposal = fixture.service.propose(fixture.runner, UUID.randomUUID(),
                    payload("cancel-proposal"), fixture.order, 2, 1500);
            assertTrue(proposal.committed());
            UUID requestId = UUID.fromString(proposal.result().get("budgetRequestId").getAsString());
            OrderService orders = new OrderService(fixture.database, fixture.writes,
                    new IdempotencyStore(fixture.writes), Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC));
            OrderService.MutationOutcome cancelled = orders.cancel(fixture.runner, UUID.randomUUID(),
                    ("{\"orderId\":\"" + fixture.order + "\",\"expectedVersion\":3,\"reason\":\"Runner tidak dapat melanjutkan\"}")
                            .getBytes(StandardCharsets.UTF_8), fixture.order, 3,
                    "Runner tidak dapat melanjutkan", null);
            assertTrue(cancelled.committed());
            assertEquals("CANCELLED", fixture.orderStatus());
            assertEquals("CLEARED", fixture.requestState(requestId));
            assertEquals(4, fixture.requestOrderVersion(requestId));
            assertEquals(4, fixture.historyCount());
            assertEquals("Runner tidak dapat melanjutkan", fixture.historyReason(4));
        }
    }

    private static byte[] orderPayload(UUID orderId, long version, String target, Long actualCost) {
        JsonObject payload = new JsonObject();
        payload.addProperty("orderId", orderId.toString());
        payload.addProperty("expectedVersion", version);
        payload.addProperty("targetStatus", target);
        if (actualCost != null) payload.addProperty("actualCostMinor", actualCost);
        return new Gson().toJson(payload).getBytes(StandardCharsets.UTF_8);
    }

    private static void assertRejected(BudgetService.MutationOutcome outcome, ProtocolErrorCode expected) {
        assertFalse(outcome.committed());
        assertEquals(expected, outcome.errorCode());
    }

    private static byte[] payload(String value) {
        return ("{\"payload\":\"" + value + "\"}").getBytes(StandardCharsets.UTF_8);
    }

    private static final class Fixture implements AutoCloseable {
        private final SqliteDatabase database;
        private final WriteCoordinator writes;
        private final BudgetService service;
        private final UUID requester = UUID.randomUUID();
        private final UUID runner = UUID.randomUUID();
        private final UUID outsider = UUID.randomUUID();
        private final UUID order = UUID.randomUUID();

        private Fixture(Path path) throws Exception {
            database = new SqliteDatabase(path);
            writes = new WriteCoordinator(database);
            service = new BudgetService(database, writes, new IdempotencyStore(writes),
                    Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC));
            seedUser(requester, "requester", "Requester");
            seedUser(runner, "runner", "Runner");
            seedUser(outsider, "outsider", "Outsider");
            try (Connection connection = database.openConnection()) {
                try (PreparedStatement insert = connection.prepareStatement("""
                        INSERT INTO orders(id, public_code, requester_id, runner_id, title, details, purchase_location,
                            private_delivery_address, notes, budget_minor, fee_minor, status, deadline_ms,
                            version, created_at_ms, updated_at_ms, accepted_at_ms)
                        VALUES (?, ?, ?, ?, 'Synthetic order', '', 'Campus shop', 'Private address', '',
                            1000, 200, 'ACCEPTED', ?, 2, ?, ?, ?)
                        """)) {
                    insert.setString(1, order.toString());
                    insert.setString(2, "NY-" + order.toString().replace("-", "").substring(0, 26).toUpperCase());
                    insert.setString(3, requester.toString());
                    insert.setString(4, runner.toString());
                    insert.setLong(5, NOW + 100000);
                    insert.setLong(6, NOW);
                    insert.setLong(7, NOW);
                    insert.setLong(8, NOW);
                    insert.executeUpdate();
                }
                history(connection, 1, "OPEN", "OPEN", requester);
                history(connection, 2, "OPEN", "ACCEPTED", runner);
            }
        }

        private void seedUser(UUID id, String username, String displayName) throws Exception {
            try (Connection connection = database.openConnection(); PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO users(id, username_norm, display_name, password_hash, created_at_ms, updated_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?)
                    """)) {
                insert.setString(1, id.toString());
                insert.setString(2, username);
                insert.setString(3, displayName);
                insert.setString(4, "pbkdf2-sha256$600000$" + "A".repeat(96));
                insert.setLong(5, NOW);
                insert.setLong(6, NOW);
                insert.executeUpdate();
            }
        }

        private UUID addPendingRequest(long amount, long orderVersion, long requestVersion) throws Exception {
            UUID id = UUID.randomUUID();
            try (Connection connection = database.openConnection(); PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO budget_requests(id, order_id, proposer_id, proposed_budget_minor, state,
                        created_at_ms, decision_at_ms, order_version, version)
                    VALUES (?, ?, ?, ?, 'PENDING', ?, NULL, ?, ?)
                    """)) {
                insert.setString(1, id.toString());
                insert.setString(2, order.toString());
                insert.setString(3, runner.toString());
                insert.setLong(4, amount);
                insert.setLong(5, NOW);
                insert.setLong(6, orderVersion);
                insert.setLong(7, requestVersion);
                insert.executeUpdate();
            }
            return id;
        }

        private void history(Connection connection, long version, String from, String to, UUID actor) throws Exception {
            try (PreparedStatement insert = connection.prepareStatement("""
                    INSERT INTO order_status_history(id, order_id, actor_id, from_status, to_status, reason,
                        occurred_at_ms, resulting_version)
                    VALUES (?, ?, ?, ?, ?, '', ?, ?)
                    """)) {
                insert.setString(1, UUID.randomUUID().toString());
                insert.setString(2, order.toString());
                insert.setString(3, actor.toString());
                insert.setString(4, from);
                insert.setString(5, to);
                insert.setLong(6, NOW);
                insert.setLong(7, version);
                insert.executeUpdate();
            }
        }

        private void setFee(long fee) throws Exception {
            try (Connection connection = database.openConnection(); PreparedStatement update = connection.prepareStatement(
                    "UPDATE orders SET fee_minor = ? WHERE id = ?")) {
                update.setLong(1, fee);
                update.setString(2, order.toString());
                update.executeUpdate();
            }
        }

        private long version() throws Exception { return scalar("SELECT version FROM orders WHERE id = ?", order); }
        private long activeBudget() throws Exception { return scalar("SELECT budget_minor FROM orders WHERE id = ?", order); }
        private long requestOrderVersion(UUID id) throws Exception {
            return scalar("SELECT order_version FROM budget_requests WHERE id = ?", id);
        }
        private long scalar(String sql, UUID id) throws Exception {
            try (Connection connection = database.openConnection(); PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setString(1, id.toString());
                try (ResultSet result = statement.executeQuery()) { assertTrue(result.next()); return result.getLong(1); }
            }
        }
        private String requestState(UUID id) throws Exception {
            try (Connection connection = database.openConnection(); PreparedStatement statement = connection.prepareStatement(
                    "SELECT state FROM budget_requests WHERE id = ?")) {
                statement.setString(1, id.toString());
                try (ResultSet result = statement.executeQuery()) { assertTrue(result.next()); return result.getString(1); }
            }
        }
        private long requestVersion(UUID id) throws Exception {
            return scalar("SELECT version FROM budget_requests WHERE id = ?", id);
        }
        private String orderStatus() throws Exception {
            try (Connection connection = database.openConnection(); PreparedStatement statement = connection.prepareStatement(
                    "SELECT status FROM orders WHERE id = ?")) {
                statement.setString(1, order.toString());
                try (ResultSet result = statement.executeQuery()) { assertTrue(result.next()); return result.getString(1); }
            }
        }
        private String historyReason(long version) throws Exception {
            try (Connection connection = database.openConnection(); PreparedStatement statement = connection.prepareStatement(
                    "SELECT reason FROM order_status_history WHERE order_id = ? AND resulting_version = ?")) {
                statement.setString(1, order.toString());
                statement.setLong(2, version);
                try (ResultSet result = statement.executeQuery()) { assertTrue(result.next()); return result.getString(1); }
            }
        }
        private long historyCount() throws Exception { return count("SELECT COUNT(*) FROM order_status_history"); }
        private long count(String query) throws Exception {
            try (Connection connection = database.openConnection(); Statement statement = connection.createStatement();
                    ResultSet result = statement.executeQuery(query)) {
                assertTrue(result.next()); return result.getLong(1);
            }
        }
        @Override public void close() { }
    }
}
