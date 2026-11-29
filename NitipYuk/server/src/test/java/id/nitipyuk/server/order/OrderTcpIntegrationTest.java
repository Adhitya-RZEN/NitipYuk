package id.nitipyuk.server.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.junit.jupiter.api.Assertions.assertThrows;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import id.nitipyuk.server.auth.AuthenticationRequestHandler;
import id.nitipyuk.server.network.ApplicationRequestHandler;
import id.nitipyuk.server.network.TcpRequestHandler;
import id.nitipyuk.server.network.TcpServer;
import id.nitipyuk.server.network.TcpServerConfig;
import id.nitipyuk.server.persistence.IdempotencyStore;
import id.nitipyuk.server.persistence.SqliteDatabase;
import id.nitipyuk.server.persistence.UserAccountRepository;
import id.nitipyuk.server.persistence.WriteCoordinator;
import id.nitipyuk.server.security.PasswordHash;
import id.nitipyuk.server.security.PasswordHasher;
import id.nitipyuk.server.security.SessionRegistry;
import id.nitipyuk.shared.auth.AuthActions;
import id.nitipyuk.shared.order.OrderActions;
import id.nitipyuk.shared.protocol.FrameCodec;
import id.nitipyuk.shared.protocol.FrameType;
import id.nitipyuk.shared.protocol.ProtocolEnvelope;
import id.nitipyuk.shared.protocol.ProtocolErrorCode;
import id.nitipyuk.shared.protocol.WireFrame;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneId;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(60)
class OrderTcpIntegrationTest {
    private static final long START_TIME = 1_800_000_000_000L;
    private static final String PASSWORD = "synthetic-WP05-pass";

    @TempDir
    Path temporaryDirectory;

    @Test
    void createEditBrowseClaimCancelAndHistoryUseServerIdentityAndPrivateProjections() throws Exception {
        try (Fixture fixture = new Fixture(temporaryDirectory.resolve("lifecycle.sqlite"));
                Peer requester = fixture.peer("requester"); Peer runner = fixture.peer("runner");
                Peer outsider = fixture.peer("outsider")) {
            JsonObject createPayload = draft(fixture.clock.millis() + 60_000);
            ProtocolEnvelope created = requester.request(OrderActions.ORDER_CREATE, UUID.randomUUID(), createPayload);
            JsonObject creation = success(created);
            UUID orderId = UUID.fromString(creation.get("orderId").getAsString());
            assertEquals("OPEN", creation.get("status").getAsString());
            assertEquals(1, creation.get("version").getAsLong());
            assertError(runner.request(OrderActions.ORDER_GET, null,
                    fields("orderId", " " + orderId + " ")), ProtocolErrorCode.INVALID_REQUEST);

            ProtocolEnvelope listed = runner.request(OrderActions.ORDER_LIST, null, page(0, 10));
            JsonObject listResponse = success(listed);
            JsonObject item = listResponse.getAsJsonArray("orders").get(0).getAsJsonObject();
            assertEquals(Set.of("id", "publicCode", "requesterId", "requesterDisplayName", "title",
                    "purchaseLocation", "budgetMinor", "feeMinor", "status", "deadlineMs", "version",
                    "createdAtMs", "updatedAtMs"), item.keySet());
            assertFalse(item.has("details"));
            assertFalse(item.has("notes"));
            assertFalse(item.has("privateDeliveryAddress"));
            assertEquals(1, listResponse.get("totalItems").getAsInt());

            JsonObject publicDetail = success(runner.request(OrderActions.ORDER_GET, null, idPayload(orderId)))
                    .getAsJsonObject("order");
            // Gson omits null private fields. A non-owner sees no delivery address before claim.
            assertFalse(publicDetail.has("privateDeliveryAddress"));
            JsonObject ownerDetail = success(requester.request(OrderActions.ORDER_GET, null, idPayload(orderId)))
                    .getAsJsonObject("order");
            assertEquals("Synthetic campus delivery address", ownerDetail.get("privateDeliveryAddress").getAsString());

            JsonObject updatePayload = draft(fixture.clock.millis() + 90_000);
            updatePayload.addProperty("orderId", orderId.toString());
            updatePayload.addProperty("expectedVersion", 1);
            updatePayload.addProperty("title", "Nasi uduk dekat gerbang");
            ProtocolEnvelope updated = requester.request(OrderActions.ORDER_UPDATE, UUID.randomUUID(), updatePayload);
            assertEquals(2, success(updated).get("version").getAsLong());

            JsonObject staleUpdate = draft(fixture.clock.millis() + 90_000);
            staleUpdate.addProperty("orderId", orderId.toString());
            staleUpdate.addProperty("expectedVersion", 1);
            assertError(requester.request(OrderActions.ORDER_UPDATE, UUID.randomUUID(), staleUpdate),
                    ProtocolErrorCode.VERSION_CONFLICT);

            JsonObject acceptPayload = fields("orderId", orderId.toString());
            acceptPayload.addProperty("expectedVersion", 2);
            ProtocolEnvelope accepted = runner.request(OrderActions.ORDER_ACCEPT, UUID.randomUUID(), acceptPayload);
            assertEquals("ACCEPTED", success(accepted).get("status").getAsString());
            assertEquals(3, success(accepted).get("version").getAsLong());

            JsonObject runnerDetail = success(runner.request(OrderActions.ORDER_GET, null, idPayload(orderId)))
                    .getAsJsonObject("order");
            assertEquals("Synthetic campus delivery address", runnerDetail.get("privateDeliveryAddress").getAsString());
            assertError(outsider.request(OrderActions.ORDER_GET, null, idPayload(orderId)), ProtocolErrorCode.NOT_FOUND);
            assertError(outsider.request(OrderActions.ORDER_HISTORY, null, historyPayload(orderId, 0, 10)),
                    ProtocolErrorCode.NOT_FOUND);

            JsonObject cancelPayload = fields("orderId", orderId.toString());
            cancelPayload.addProperty("expectedVersion", 3);
            cancelPayload.addProperty("reason", "Tidak bisa membeli barang yang diminta");
            ProtocolEnvelope cancelled = runner.request(OrderActions.ORDER_CANCEL, UUID.randomUUID(), cancelPayload);
            assertEquals("CANCELLED", success(cancelled).get("status").getAsString());
            assertEquals(4, success(cancelled).get("version").getAsLong());

            JsonObject history = success(requester.request(OrderActions.ORDER_HISTORY, null,
                    historyPayload(orderId, 0, 10)));
            List<JsonObject> entries = objects(history.getAsJsonArray("entries"));
            assertEquals(List.of(1L, 2L, 3L, 4L), entries.stream()
                    .map(entry -> entry.get("resultingVersion").getAsLong()).toList());
            assertEquals("ORDER_UPDATED", entries.get(1).get("reason").getAsString());
            assertEquals("OPEN", entries.get(1).get("fromStatus").getAsString());
            assertEquals("OPEN", entries.get(1).get("toStatus").getAsString());
            assertEquals("Tidak bisa membeli barang yang diminta", entries.get(3).get("reason").getAsString());

            JsonObject requesterHistory = success(requester.request(OrderActions.MY_ORDERS, null,
                    myOrders("REQUESTED", "HISTORY", 0, 10)));
            assertEquals(1, requesterHistory.get("totalItems").getAsInt());
            JsonObject runnerHistory = success(runner.request(OrderActions.MY_ORDERS, null,
                    myOrders("HELPED", "HISTORY", 0, 10)));
            assertEquals(1, runnerHistory.get("totalItems").getAsInt());
            JsonObject outsiderOrders = success(outsider.request(OrderActions.MY_ORDERS, null,
                    myOrders("ALL", "ALL", 0, 10)));
            assertEquals(0, outsiderOrders.get("totalItems").getAsInt());

            assertEquals("CANCELLED", fixture.orderStatus(orderId));
            assertEquals(4, fixture.orderVersion(orderId));
            assertEquals(4, fixture.historyCount(orderId));
            assertEquals(5, fixture.operationCount());
        }
    }

    @Test
    void dashboardSummaryUsesOneAuthenticatedServerCountAcrossOrderChanges() throws Exception {
        try (Fixture fixture = new Fixture(temporaryDirectory.resolve("dashboard-summary.sqlite"));
                Peer requester = fixture.peer("requester"); Peer runner = fixture.peer("runner");
                Peer observer = fixture.peer("outsider")) {
            assertSummary(requester, 0, 0, 0);
            assertSummary(runner, 0, 0, 0);

            UUID orderId = create(requester, fixture.clock.millis() + 60_000);
            assertSummary(requester, 1, 0, 1);
            assertSummary(runner, 0, 0, 1);
            assertSummary(observer, 0, 0, 1);

            JsonObject search = page(0, 1);
            JsonObject own = success(requester.request(OrderActions.ORDER_LIST, null, search));
            JsonObject listed = own.getAsJsonArray("orders").get(0).getAsJsonObject();
            assertEquals(orderId.toString(), listed.get("id").getAsString());
            search.addProperty("query", listed.get("purchaseLocation").getAsString().toUpperCase(java.util.Locale.ROOT));
            assertEquals(1, success(observer.request(OrderActions.ORDER_LIST, null, search)).get("totalItems").getAsInt());
            search.addProperty("query", "%");
            assertEquals(0, success(observer.request(OrderActions.ORDER_LIST, null, search)).get("totalItems").getAsInt());
            search.addProperty("query", "x".repeat(121));
            assertError(observer.request(OrderActions.ORDER_LIST, null, search), ProtocolErrorCode.INVALID_REQUEST);

            JsonObject accept = fields("orderId", orderId.toString());
            accept.addProperty("expectedVersion", 1);
            success(runner.request(OrderActions.ORDER_ACCEPT, UUID.randomUUID(), accept));
            assertSummary(requester, 1, 0, 0);
            assertSummary(runner, 0, 1, 0);

            JsonObject cancel = fields("orderId", orderId.toString());
            cancel.addProperty("expectedVersion", 2);
            cancel.addProperty("reason", "Tidak dapat melanjutkan titipan");
            success(runner.request(OrderActions.ORDER_CANCEL, UUID.randomUUID(), cancel));
            assertSummary(requester, 0, 0, 0);
            assertSummary(runner, 0, 0, 0);
        }
    }

    private static void assertSummary(Peer peer, long requested, long helped, long available) throws Exception {
        JsonObject response = success(peer.request(OrderActions.DASHBOARD_SUMMARY, null, new JsonObject()));
        assertEquals(Set.of("requestedActive", "helpedActive", "available"), response.keySet());
        assertEquals(requested, response.get("requestedActive").getAsLong());
        assertEquals(helped, response.get("helpedActive").getAsLong());
        assertEquals(available, response.get("available").getAsLong());
    }

    @Test
    void concurrentClaimsHaveExactlyOneCommittedRunnerAndMatchingAuditRows() throws Exception {
        try (Fixture fixture = new Fixture(temporaryDirectory.resolve("accept-race.sqlite"));
                Peer requester = fixture.peer("requester"); Peer firstRunner = fixture.peer("runner");
                Peer secondRunner = fixture.peer("outsider")) {
            UUID orderId = create(requester, fixture.clock.millis() + 60_000);
            JsonObject accept = fields("orderId", orderId.toString());
            accept.addProperty("expectedVersion", 1);
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch release = new CountDownLatch(1);
            try (var executor = Executors.newFixedThreadPool(2)) {
                Future<ProtocolEnvelope> first = executor.submit(() -> {
                    ready.countDown();
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                    return firstRunner.request(OrderActions.ORDER_ACCEPT, UUID.randomUUID(), accept.deepCopy());
                });
                Future<ProtocolEnvelope> second = executor.submit(() -> {
                    ready.countDown();
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                    return secondRunner.request(OrderActions.ORDER_ACCEPT, UUID.randomUUID(), accept.deepCopy());
                });
                assertTrue(ready.await(5, TimeUnit.SECONDS));
                release.countDown();
                ProtocolEnvelope firstReply = first.get(10, TimeUnit.SECONDS);
                ProtocolEnvelope secondReply = second.get(10, TimeUnit.SECONDS);
                assertNotEqualsSuccess(firstReply, secondReply);
                ProtocolEnvelope rejected = firstReply.success() ? secondReply : firstReply;
                assertError(rejected, ProtocolErrorCode.ORDER_NOT_AVAILABLE);
                JsonObject winningReply = success(firstReply.success() ? firstReply : secondReply);
                UUID persistedRunner = fixture.orderRunnerId(orderId);
                UUID winningActor = fixture.actorId(firstReply.success() ? "runner" : "outsider");
                assertEquals(winningActor, persistedRunner);
                assertEquals(orderId.toString(), winningReply.get("orderId").getAsString());
                assertEquals("ACCEPTED", winningReply.get("status").getAsString());
                assertEquals(2, winningReply.get("version").getAsLong());
                assertEquals(persistedRunner, fixture.historyActorId(orderId, 2));
            }
            assertEquals("ACCEPTED", fixture.orderStatus(orderId));
            assertEquals(2, fixture.orderVersion(orderId));
            assertEquals(2, fixture.historyCount(orderId));
            assertEquals(3, fixture.operationCount());
            assertEquals(1, fixture.count("SELECT COUNT(*) FROM orders WHERE runner_id IS NOT NULL"));
        }
    }

    @Test
    void acceptAndOwnerCancelRaceSerializesToOneLegalResult() throws Exception {
        try (Fixture fixture = new Fixture(temporaryDirectory.resolve("accept-cancel-race.sqlite"));
                Peer requester = fixture.peer("requester"); Peer runner = fixture.peer("runner")) {
            UUID orderId = create(requester, fixture.clock.millis() + 60_000);
            JsonObject accept = fields("orderId", orderId.toString());
            accept.addProperty("expectedVersion", 1);
            JsonObject cancel = fields("orderId", orderId.toString());
            cancel.addProperty("expectedVersion", 1);
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch release = new CountDownLatch(1);
            try (var executor = Executors.newFixedThreadPool(2)) {
                Future<ProtocolEnvelope> acceptance = executor.submit(() -> {
                    ready.countDown();
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                    return runner.request(OrderActions.ORDER_ACCEPT, UUID.randomUUID(), accept);
                });
                Future<ProtocolEnvelope> cancellation = executor.submit(() -> {
                    ready.countDown();
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                    return requester.request(OrderActions.ORDER_CANCEL, UUID.randomUUID(), cancel);
                });
                assertTrue(ready.await(5, TimeUnit.SECONDS));
                release.countDown();
                ProtocolEnvelope acceptedOrRejected = acceptance.get(10, TimeUnit.SECONDS);
                ProtocolEnvelope cancelledOrRejected = cancellation.get(10, TimeUnit.SECONDS);
                assertNotEqualsSuccess(acceptedOrRejected, cancelledOrRejected);
                assertTrue(acceptedOrRejected.success() || cancelledOrRejected.success());
                if (acceptedOrRejected.success()) {
                    JsonObject receipt = success(acceptedOrRejected);
                    UUID runnerId = fixture.actorId("runner");
                    assertEquals(orderId.toString(), receipt.get("orderId").getAsString());
                    assertEquals("ACCEPTED", receipt.get("status").getAsString());
                    assertEquals(2, receipt.get("version").getAsLong());
                    assertEquals("ACCEPTED", fixture.orderStatus(orderId));
                    assertEquals(runnerId, fixture.orderRunnerId(orderId));
                    assertEquals(runnerId, fixture.historyActorId(orderId, 2));
                } else {
                    JsonObject receipt = success(cancelledOrRejected);
                    UUID requesterId = fixture.actorId("requester");
                    assertEquals(orderId.toString(), receipt.get("orderId").getAsString());
                    assertEquals("CANCELLED", receipt.get("status").getAsString());
                    assertEquals(2, receipt.get("version").getAsLong());
                    assertEquals("CANCELLED", fixture.orderStatus(orderId));
                    assertNull(fixture.orderRunnerId(orderId));
                    assertEquals(requesterId, fixture.historyActorId(orderId, 2));
                }
            }
            String status = fixture.orderStatus(orderId);
            assertTrue(Set.of("ACCEPTED", "CANCELLED").contains(status));
            assertEquals(2, fixture.orderVersion(orderId));
            assertEquals(2, fixture.historyCount(orderId));
            assertEquals(3, fixture.operationCount());
        }
    }

    @Test
    void expiryWinsAtDeadlineAndIsPersistedBeforeOwnOrderAndHistoryViews() throws Exception {
        try (Fixture fixture = new Fixture(temporaryDirectory.resolve("expiry-race.sqlite"));
                Peer requester = fixture.peer("requester"); Peer runner = fixture.peer("runner")) {
            long deadline = fixture.clock.millis() + 1_000;
            UUID orderId = create(requester, deadline);
            fixture.clock.set(deadline);
            JsonObject list = success(runner.request(OrderActions.ORDER_LIST, null, page(0, 10)));
            assertEquals(0, list.get("totalItems").getAsInt(), "deadline filtering is immediate");

            JsonObject accept = fields("orderId", orderId.toString());
            accept.addProperty("expectedVersion", 1);
            CountDownLatch start = new CountDownLatch(1);
            try (var executor = Executors.newFixedThreadPool(2)) {
                Future<ProtocolEnvelope> attempt = executor.submit(() -> {
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    return runner.request(OrderActions.ORDER_ACCEPT, UUID.randomUUID(), accept);
                });
                Future<Integer> sweep = executor.submit(() -> {
                    assertTrue(start.await(5, TimeUnit.SECONDS));
                    return fixture.orders.expireDue();
                });
                start.countDown();
                assertError(attempt.get(10, TimeUnit.SECONDS), ProtocolErrorCode.ORDER_NOT_AVAILABLE);
                assertEquals(1, sweep.get(10, TimeUnit.SECONDS));
            }
            JsonObject ownOrders = success(requester.request(OrderActions.MY_ORDERS, null,
                    myOrders("REQUESTED", "HISTORY", 0, 10)));
            assertEquals(1, ownOrders.get("totalItems").getAsInt());
            JsonObject ownDetail = success(requester.request(OrderActions.ORDER_GET, null, idPayload(orderId)))
                    .getAsJsonObject("order");
            assertEquals("EXPIRED", ownDetail.get("status").getAsString());
            assertEquals(2, ownDetail.get("version").getAsLong());
            JsonObject history = success(requester.request(OrderActions.ORDER_HISTORY, null,
                    historyPayload(orderId, 0, 10)));
            JsonObject expiration = history.getAsJsonArray("entries").get(1).getAsJsonObject();
            assertNull(expiration.get("actorId"));
            assertEquals("Sistem", expiration.get("actorDisplayName").getAsString());
            assertEquals(2, expiration.get("resultingVersion").getAsLong());
            assertEquals("EXPIRED", fixture.orderStatus(orderId));
        }
    }

    @Test
    void unauthorizedReadsOfDuePrivateOrdersDoNotMaterializeExpiry() throws Exception {
        try (Fixture fixture = new Fixture(temporaryDirectory.resolve("unauthorized-expiry-read.sqlite"));
                Peer requester = fixture.peer("requester"); Peer outsider = fixture.peer("outsider")) {
            long deadline = fixture.clock.millis() + 1_000;
            UUID orderId = create(requester, deadline);
            fixture.clock.set(deadline);

            assertError(outsider.request(OrderActions.ORDER_GET, null, idPayload(orderId)),
                    ProtocolErrorCode.NOT_FOUND);
            assertError(outsider.request(OrderActions.ORDER_HISTORY, null, historyPayload(orderId, 0, 10)),
                    ProtocolErrorCode.NOT_FOUND);
            assertEquals("OPEN", fixture.orderStatus(orderId));
            assertEquals(1, fixture.orderVersion(orderId));
            assertEquals(1, fixture.historyCount(orderId));

            JsonObject ownerDetail = success(requester.request(OrderActions.ORDER_GET, null, idPayload(orderId)))
                    .getAsJsonObject("order");
            assertEquals("EXPIRED", ownerDetail.get("status").getAsString());
            assertEquals(2, fixture.orderVersion(orderId));
            assertEquals(2, fixture.historyCount(orderId));
        }
    }

    @Test
    void finalOrderVersionIsReservedForTheExpiryTransition() throws Exception {
        try (Fixture fixture = new Fixture(temporaryDirectory.resolve("expiry-version-reserve.sqlite"));
                Peer requester = fixture.peer("requester")) {
            long deadline = fixture.clock.millis() + 1_000;
            UUID orderId = create(requester, deadline);
            fixture.setOrderVersion(orderId, Long.MAX_VALUE - 1);

            JsonObject update = draft(deadline + 60_000);
            update.addProperty("orderId", orderId.toString());
            update.addProperty("expectedVersion", Long.MAX_VALUE - 1);
            assertError(requester.request(OrderActions.ORDER_UPDATE, UUID.randomUUID(), update),
                    ProtocolErrorCode.VERSION_CONFLICT);

            fixture.clock.set(deadline);
            assertEquals(1, fixture.orders.expireDue());
            assertEquals("EXPIRED", fixture.orderStatus(orderId));
            assertEquals(Long.MAX_VALUE, fixture.orderVersion(orderId));
            assertEquals(2, fixture.historyCount(orderId));
            JsonObject history = success(requester.request(OrderActions.ORDER_HISTORY, null,
                    historyPayload(orderId, 0, 10)));
            assertEquals(Long.MAX_VALUE,
                    history.getAsJsonArray("entries").get(1).getAsJsonObject()
                            .get("resultingVersion").getAsLong());
        }
    }

    @Test
    void processedOperationInsertFailureRollsBackOrderHistoryAndBusinessMutationThenRetryCommits() throws Exception {
        try (Fixture fixture = new Fixture(temporaryDirectory.resolve("rollback.sqlite"));
                Peer requester = fixture.peer("requester"); Peer runner = fixture.peer("runner")) {
            UUID orderId = create(requester, fixture.clock.millis() + 60_000);
            try (Connection connection = fixture.database.openConnection(); Statement statement = connection.createStatement()) {
                statement.execute("""
                        CREATE TRIGGER reject_accept_operation BEFORE INSERT ON processed_operations
                        WHEN NEW.action = 'ORDER_ACCEPT'
                        BEGIN SELECT RAISE(ABORT, 'synthetic operation result failure'); END
                        """);
            }
            UUID operationId = UUID.randomUUID();
            JsonObject accept = fields("orderId", orderId.toString());
            accept.addProperty("expectedVersion", 1);
            assertError(runner.request(OrderActions.ORDER_ACCEPT, operationId, accept), ProtocolErrorCode.INTERNAL_ERROR);
            assertEquals("OPEN", fixture.orderStatus(orderId));
            assertEquals(1, fixture.orderVersion(orderId));
            assertEquals(1, fixture.historyCount(orderId));
            assertEquals(1, fixture.operationCount());

            JsonObject noOutcome = fields("operationId", operationId.toString());
            JsonObject status = success(runner.request(OrderActions.OPERATION_STATUS, null, noOutcome));
            assertEquals("NOT_FOUND", status.get("state").getAsString());
            assertFalse(status.get("conclusive").getAsBoolean());

            try (Connection connection = fixture.database.openConnection(); Statement statement = connection.createStatement()) {
                statement.execute("DROP TRIGGER reject_accept_operation");
            }
            JsonObject committedReply = success(runner.request(OrderActions.ORDER_ACCEPT, operationId, accept));
            assertEquals("ACCEPTED", committedReply.get("status").getAsString());
            assertEquals(orderId.toString(), committedReply.get("orderId").getAsString());
            assertEquals(2, committedReply.get("version").getAsLong());
            UUID acceptedBy = fixture.actorId("runner");
            assertEquals(acceptedBy, fixture.orderRunnerId(orderId));
            assertEquals(acceptedBy, fixture.historyActorId(orderId, 2));
            JsonObject committed = success(runner.request(OrderActions.OPERATION_STATUS, null, noOutcome));
            assertEquals("COMMITTED", committed.get("state").getAsString());
            assertEquals("ACCEPTED", committed.getAsJsonObject("result").get("status").getAsString());

            JsonObject stale = fields("orderId", orderId.toString());
            stale.addProperty("expectedVersion", 1);
            UUID rejectedId = UUID.randomUUID();
            assertError(runner.request(OrderActions.ORDER_ACCEPT, rejectedId, stale),
                    ProtocolErrorCode.ORDER_NOT_AVAILABLE);
            JsonObject rejectedStatus = fields("operationId", rejectedId.toString());
            JsonObject rejection = success(runner.request(OrderActions.OPERATION_STATUS, null, rejectedStatus));
            assertEquals("REJECTED", rejection.get("state").getAsString());
            assertEquals("ORDER_NOT_AVAILABLE", rejection.get("errorCode").getAsString());
            assertEquals(2, fixture.historyCount(orderId));

            JsonObject collision = fields("orderId", orderId.toString());
            collision.addProperty("expectedVersion", 2);
            assertError(runner.request(OrderActions.ORDER_ACCEPT, operationId, collision),
                    ProtocolErrorCode.OPERATION_ID_CONFLICT);
        }
    }

    @Test
    void outsiderAndMissingOrderMutationsShareNotFoundAndCannotSpoofActor() throws Exception {
        try (Fixture fixture = new Fixture(temporaryDirectory.resolve("mutation-privacy.sqlite"));
                Peer requester = fixture.peer("requester"); Peer runner = fixture.peer("runner");
                Peer outsider = fixture.peer("outsider")) {
            UUID orderId = create(requester, fixture.clock.millis() + 60_000);
            UUID missing = UUID.randomUUID();

            JsonObject update = draft(fixture.clock.millis() + 90_000);
            update.addProperty("orderId", orderId.toString());
            update.addProperty("expectedVersion", 1);
            JsonObject missingUpdate = update.deepCopy();
            missingUpdate.addProperty("orderId", missing.toString());
            assertError(outsider.request(OrderActions.ORDER_UPDATE, UUID.randomUUID(), update),
                    ProtocolErrorCode.NOT_FOUND);
            assertError(outsider.request(OrderActions.ORDER_UPDATE, UUID.randomUUID(), missingUpdate),
                    ProtocolErrorCode.NOT_FOUND);

            JsonObject cancel = fields("orderId", orderId.toString());
            cancel.addProperty("expectedVersion", 1);
            JsonObject missingCancel = fields("orderId", missing.toString());
            missingCancel.addProperty("expectedVersion", 1);
            assertError(outsider.request(OrderActions.ORDER_CANCEL, UUID.randomUUID(), cancel),
                    ProtocolErrorCode.NOT_FOUND);
            assertError(outsider.request(OrderActions.ORDER_CANCEL, UUID.randomUUID(), missingCancel),
                    ProtocolErrorCode.NOT_FOUND);

            JsonObject claim = fields("orderId", orderId.toString());
            claim.addProperty("expectedVersion", 1);
            success(runner.request(OrderActions.ORDER_ACCEPT, UUID.randomUUID(), claim));
            JsonObject missingClaim = claim.deepCopy();
            missingClaim.addProperty("orderId", missing.toString());
            assertError(outsider.request(OrderActions.ORDER_ACCEPT, UUID.randomUUID(), claim),
                    ProtocolErrorCode.ORDER_NOT_AVAILABLE);
            assertError(outsider.request(OrderActions.ORDER_ACCEPT, UUID.randomUUID(), missingClaim),
                    ProtocolErrorCode.ORDER_NOT_AVAILABLE);

            JsonObject spoofed = fields("orderId", orderId.toString());
            spoofed.addProperty("expectedVersion", 2);
            spoofed.addProperty("actorId", fixture.actorId("requester").toString());
            assertError(outsider.request(OrderActions.ORDER_ACCEPT, UUID.randomUUID(), spoofed),
                    ProtocolErrorCode.INVALID_REQUEST);
            assertEquals("ACCEPTED", fixture.orderStatus(orderId));
            assertEquals(2, fixture.orderVersion(orderId));
            assertEquals(2, fixture.historyCount(orderId));
        }
    }

    @Test
    void selfClaimAndUnauthenticatedOrderRequestsDoNotMutateOrders() throws Exception {
        try (Fixture fixture = new Fixture(temporaryDirectory.resolve("auth-and-self-claim.sqlite"));
                Peer requester = fixture.peer("requester"); Peer anonymous = fixture.peerUnauthenticated()) {
            UUID orderId = create(requester, fixture.clock.millis() + 60_000);
            JsonObject accept = fields("orderId", orderId.toString());
            accept.addProperty("expectedVersion", 1);
            assertError(requester.request(OrderActions.ORDER_ACCEPT, UUID.randomUUID(), accept),
                    ProtocolErrorCode.ORDER_NOT_AVAILABLE);
            assertError(anonymous.request(OrderActions.ORDER_LIST, null, page(0, 10)),
                    ProtocolErrorCode.AUTH_REQUIRED);
            assertError(anonymous.request(OrderActions.ORDER_CREATE, UUID.randomUUID(),
                    draft(fixture.clock.millis() + 90_000)), ProtocolErrorCode.AUTH_REQUIRED);
            assertEquals("OPEN", fixture.orderStatus(orderId));
            assertEquals(1, fixture.orderVersion(orderId));
            assertNull(fixture.orderRunnerId(orderId));
            assertEquals(1, fixture.historyCount(orderId));
        }
    }

    @Test
    void operationStatusIsScopedToAuthenticatedActor() throws Exception {
        try (Fixture fixture = new Fixture(temporaryDirectory.resolve("actor-scoped-operation-status.sqlite"));
                Peer requester = fixture.peer("requester"); Peer outsider = fixture.peer("outsider")) {
            UUID operationId = UUID.randomUUID();
            success(requester.request(OrderActions.ORDER_CREATE, operationId,
                    draft(fixture.clock.millis() + 60_000)));
            JsonObject lookup = fields("operationId", operationId.toString());
            assertEquals("COMMITTED", success(requester.request(OrderActions.OPERATION_STATUS, null, lookup))
                    .get("state").getAsString());
            JsonObject spoofedLookup = lookup.deepCopy();
            spoofedLookup.addProperty("actorId", fixture.actorId("requester").toString());
            assertError(outsider.request(OrderActions.OPERATION_STATUS, null, spoofedLookup),
                    ProtocolErrorCode.INVALID_REQUEST);
            JsonObject crossActor = success(outsider.request(OrderActions.OPERATION_STATUS, null, lookup));
            assertEquals("NOT_FOUND", crossActor.get("state").getAsString());
            assertFalse(crossActor.get("conclusive").getAsBoolean());
            assertEquals(1, fixture.count("SELECT COUNT(*) FROM orders"));
            assertEquals(1, fixture.operationCount());
        }
    }

    @Test
    void claimVersusEditCommitsExactlyOneVersionedOutcome() throws Exception {
        try (Fixture fixture = new Fixture(temporaryDirectory.resolve("claim-edit-race.sqlite"));
                Peer requester = fixture.peer("requester"); Peer runner = fixture.peer("runner")) {
            UUID orderId = create(requester, fixture.clock.millis() + 60_000);
            JsonObject update = draft(fixture.clock.millis() + 90_000);
            update.addProperty("orderId", orderId.toString());
            update.addProperty("expectedVersion", 1);
            JsonObject accept = fields("orderId", orderId.toString());
            accept.addProperty("expectedVersion", 1);
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch release = new CountDownLatch(1);
            try (var executor = Executors.newFixedThreadPool(2)) {
                Future<ProtocolEnvelope> edit = executor.submit(() -> {
                    ready.countDown();
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                    return requester.request(OrderActions.ORDER_UPDATE, UUID.randomUUID(), update);
                });
                Future<ProtocolEnvelope> claim = executor.submit(() -> {
                    ready.countDown();
                    assertTrue(release.await(5, TimeUnit.SECONDS));
                    return runner.request(OrderActions.ORDER_ACCEPT, UUID.randomUUID(), accept);
                });
                assertTrue(ready.await(5, TimeUnit.SECONDS));
                release.countDown();
                ProtocolEnvelope editReply = edit.get(10, TimeUnit.SECONDS);
                ProtocolEnvelope claimReply = claim.get(10, TimeUnit.SECONDS);
                assertNotEqualsSuccess(editReply, claimReply);
                assertTrue(editReply.success() || claimReply.success());
                if (editReply.success()) {
                    JsonObject receipt = success(editReply);
                    UUID requesterId = fixture.actorId("requester");
                    assertEquals(orderId.toString(), receipt.get("orderId").getAsString());
                    assertEquals("OPEN", receipt.get("status").getAsString());
                    assertEquals(2, receipt.get("version").getAsLong());
                    assertEquals("OPEN", fixture.orderStatus(orderId));
                    assertNull(fixture.orderRunnerId(orderId));
                    assertEquals(requesterId, fixture.historyActorId(orderId, 2));
                } else {
                    JsonObject receipt = success(claimReply);
                    UUID runnerId = fixture.actorId("runner");
                    assertEquals(orderId.toString(), receipt.get("orderId").getAsString());
                    assertEquals("ACCEPTED", receipt.get("status").getAsString());
                    assertEquals(2, receipt.get("version").getAsLong());
                    assertEquals("ACCEPTED", fixture.orderStatus(orderId));
                    assertEquals(runnerId, fixture.orderRunnerId(orderId));
                    assertEquals(runnerId, fixture.historyActorId(orderId, 2));
                }
            }
            assertEquals(2, fixture.orderVersion(orderId));
            assertEquals(2, fixture.historyCount(orderId));
        }
    }

    @Test
    void ownOrderExpiryCleanupProcessesAtMostOneBatchPerRequest() throws Exception {
        try (Fixture fixture = new Fixture(temporaryDirectory.resolve("bounded-expiry-request.sqlite"));
                Peer requester = fixture.peer("requester")) {
            fixture.insertWideOpenOrders(fixture.actorId("requester"), 450);
            fixture.clock.set(fixture.clock.millis() + 60_000);
            JsonObject response = success(requester.request(OrderActions.MY_ORDERS, null,
                    myOrders("REQUESTED", "ACTIVE", 0, 10)));
            assertEquals(0, response.get("totalItems").getAsInt(), "due OPEN rows are hidden immediately");
            assertEquals(200, fixture.count("SELECT COUNT(*) FROM orders WHERE status = 'EXPIRED'"));
            assertEquals(250, fixture.count("SELECT COUNT(*) FROM orders WHERE status = 'OPEN'"));
        }
    }

    @Test
    void nonExpiryOrderReadsDoNotWaitForTheGlobalWriterLock() throws Exception {
        try (Fixture fixture = new Fixture(temporaryDirectory.resolve("read-with-writer-locked.sqlite"));
                Peer requester = fixture.peer("requester")) {
            UUID orderId = create(requester, fixture.clock.millis() + 60_000);
            CountDownLatch writerHasLock = new CountDownLatch(1);
            CountDownLatch releaseWriter = new CountDownLatch(1);
            try (var executor = Executors.newFixedThreadPool(2)) {
                Future<?> writer = executor.submit(() -> fixture.writes.write(connection -> {
                    writerHasLock.countDown();
                    try {
                        assertTrue(releaseWriter.await(5, TimeUnit.SECONDS));
                    } catch (InterruptedException exception) {
                        Thread.currentThread().interrupt();
                        throw new SQLException("Interrupted test writer", exception);
                    }
                    return null;
                }));
                assertTrue(writerHasLock.await(5, TimeUnit.SECONDS));
                Future<Void> read = executor.submit(() -> {
                    assertEquals(orderId.toString(), success(requester.request(
                            OrderActions.ORDER_GET, null, idPayload(orderId)))
                            .getAsJsonObject("order").get("id").getAsString());
                    JsonObject history = success(requester.request(OrderActions.ORDER_HISTORY, null,
                            historyPayload(orderId, 0, 10)));
                    assertEquals(1, history.get("totalItems").getAsInt());
                    JsonObject ownOrders = success(requester.request(OrderActions.MY_ORDERS, null,
                            myOrders("REQUESTED", "ALL", 0, 10)));
                    assertEquals(1, ownOrders.get("totalItems").getAsInt());
                    return null;
                });
                try {
                    read.get(4, TimeUnit.SECONDS);
                } finally {
                    releaseWriter.countDown();
                }
                writer.get(5, TimeUnit.SECONDS);
            }
        }
    }

    @Test
    void tenAuthenticatedTcpSessionsCreateOrdersTogetherAndReportSyntheticP95() throws Exception {
        final int sessionCount = 10;
        try (Fixture fixture = new Fixture(temporaryDirectory.resolve("ten-authenticated-sessions.sqlite"))) {
            List<Peer> peers = new ArrayList<>();
            try {
                for (int index = 0; index < sessionCount; index++) {
                    peers.add(fixture.peer("requester"));
                }
                assertEquals(sessionCount, fixture.sessions.size(), "all TCP sessions are authenticated");

                CountDownLatch ready = new CountDownLatch(sessionCount);
                CountDownLatch release = new CountDownLatch(1);
                List<Future<MeasuredResponse>> responses = new ArrayList<>();
                try (var executor = Executors.newFixedThreadPool(sessionCount)) {
                    for (int index = 0; index < sessionCount; index++) {
                        final int ordinal = index;
                        Peer peer = peers.get(index);
                        responses.add(executor.submit(() -> {
                            ready.countDown();
                            assertTrue(release.await(10, TimeUnit.SECONDS), "all sessions released together");
                            long started = System.nanoTime();
                            JsonObject payload = draft(fixture.clock.millis() + 60_000);
                            payload.addProperty("title", "Synthetic concurrent order " + ordinal);
                            ProtocolEnvelope reply = peer.request(OrderActions.ORDER_CREATE,
                                    UUID.randomUUID(), payload);
                            return new MeasuredResponse(reply, System.nanoTime() - started);
                        }));
                    }
                    assertTrue(ready.await(10, TimeUnit.SECONDS), "all ten sessions reached the start barrier");
                    release.countDown();
                    Set<UUID> createdIds = new java.util.HashSet<>();
                    List<Long> latencyNanos = new ArrayList<>();
                    for (Future<MeasuredResponse> responseFuture : responses) {
                        MeasuredResponse measured = responseFuture.get(20, TimeUnit.SECONDS);
                        JsonObject reply = success(measured.envelope());
                        assertEquals("OPEN", reply.get("status").getAsString());
                        assertEquals(1, reply.get("version").getAsLong());
                        UUID orderId = UUID.fromString(reply.get("orderId").getAsString());
                        assertTrue(createdIds.add(orderId), "each independent request creates one unique order");
                        assertEquals("OPEN", fixture.orderStatus(orderId));
                        assertEquals(1, fixture.orderVersion(orderId));
                        assertEquals(1, fixture.historyCount(orderId));
                        assertEquals(fixture.actorId("requester"), fixture.orderRequesterId(orderId));
                        latencyNanos.add(measured.elapsedNanos());
                    }
                    assertEquals(sessionCount, createdIds.size());
                    assertEquals(sessionCount, fixture.count("SELECT COUNT(*) FROM orders"));
                    assertEquals(sessionCount, fixture.count("SELECT COUNT(*) FROM order_status_history"));
                    assertEquals(sessionCount, fixture.operationCount());
                    latencyNanos.sort(Long::compareTo);
                    long p95Nanos = latencyNanos.get((int) Math.ceil(0.95 * latencyNanos.size()) - 1);
                    System.out.printf(java.util.Locale.ROOT,
                            "[WP-05 AC-07] sessions=%d creates=%d p95=%.3f ms%n",
                            sessionCount, sessionCount, p95Nanos / 1_000_000.0);
                } finally {
                    release.countDown();
                }
            } finally {
                for (Peer peer : peers) {
                    peer.close();
                }
            }
        }
    }

    @Test
    void fulfillmentLifecycleEnforcesActorsTransitionsVersionsAndApprovedCost() throws Exception {
        try (Fixture fixture = new Fixture(temporaryDirectory.resolve("fulfillment-lifecycle.sqlite"));
                Peer requester = fixture.peer("requester"); Peer runner = fixture.peer("runner");
                Peer outsider = fixture.peer("outsider")) {
            UUID orderId = create(requester, fixture.clock.millis() + 60_000);
            JsonObject accept = confirmationPayload(orderId, 1);
            success(runner.request(OrderActions.ORDER_ACCEPT, UUID.randomUUID(), accept));

            assertError(runner.request(OrderActions.ORDER_TRANSITION, UUID.randomUUID(),
                    transitionPayload(orderId, 2, "DELIVERED", null)), ProtocolErrorCode.INVALID_TRANSITION);
            assertError(requester.request(OrderActions.ORDER_TRANSITION, UUID.randomUUID(),
                    transitionPayload(orderId, 2, "PURCHASING", null)), ProtocolErrorCode.FORBIDDEN);
            assertError(outsider.request(OrderActions.ORDER_TRANSITION, UUID.randomUUID(),
                    transitionPayload(orderId, 2, "PURCHASING", null)), ProtocolErrorCode.NOT_FOUND);
            UUID missingOrderId = UUID.randomUUID();
            assertError(outsider.request(OrderActions.ORDER_TRANSITION, UUID.randomUUID(),
                    transitionPayload(missingOrderId, 2, "PURCHASING", null)), ProtocolErrorCode.NOT_FOUND);
            assertError(runner.request(OrderActions.ORDER_TRANSITION, UUID.randomUUID(),
                    transitionPayload(orderId, 1, "PURCHASING", null)), ProtocolErrorCode.VERSION_CONFLICT);
            assertError(runner.request(OrderActions.ORDER_TRANSITION, UUID.randomUUID(),
                    transitionPayload(orderId, 2, "PURCHASING", 100L)), ProtocolErrorCode.INVALID_REQUEST);

            UUID purchasingOperation = UUID.randomUUID();
            JsonObject purchasing = transitionPayload(orderId, 2, "PURCHASING", null);
            ProtocolEnvelope purchasingReply = runner.request(OrderActions.ORDER_TRANSITION, purchasingOperation,
                    purchasing);
            assertMutation(purchasingReply, orderId, "PURCHASING", 3);
            assertMutation(runner.request(OrderActions.ORDER_TRANSITION, purchasingOperation, purchasing),
                    orderId, "PURCHASING", 3);
            assertEquals("PURCHASING", fixture.orderStatus(orderId));
            assertEquals(3, fixture.orderVersion(orderId));
            assertEquals(3, fixture.historyCount(orderId));
            JsonObject operationStatus = success(runner.request(OrderActions.OPERATION_STATUS, null,
                    fields("operationId", purchasingOperation.toString())));
            assertEquals("COMMITTED", operationStatus.get("state").getAsString());
            assertEquals("PURCHASING", operationStatus.getAsJsonObject("result").get("status").getAsString());

            assertError(runner.request(OrderActions.ORDER_TRANSITION, purchasingOperation,
                    transitionPayload(orderId, 3, "DELIVERING", 9_000L)),
                    ProtocolErrorCode.OPERATION_ID_CONFLICT);
            assertError(runner.request(OrderActions.ORDER_TRANSITION, UUID.randomUUID(),
                    transitionPayload(orderId, 3, "DELIVERING", null)), ProtocolErrorCode.INVALID_REQUEST);
            assertError(runner.request(OrderActions.ORDER_TRANSITION, UUID.randomUUID(),
                    transitionPayload(orderId, 3, "PURCHASING", null)), ProtocolErrorCode.INVALID_TRANSITION);
            assertError(runner.request(OrderActions.ORDER_TRANSITION, UUID.randomUUID(),
                    transitionPayload(orderId, 3, "DELIVERING", -1L)), ProtocolErrorCode.INVALID_REQUEST);
            assertError(runner.request(OrderActions.ORDER_TRANSITION, UUID.randomUUID(),
                    transitionPayload(orderId, 3, "DELIVERING", 20_001L)), ProtocolErrorCode.BUDGET_EXCEEDED);
            JsonObject overflowingCost = transitionPayload(orderId, 3, "DELIVERING", null);
            overflowingCost.add("actualCostMinor", new com.google.gson.JsonPrimitive(
                    new java.math.BigDecimal("9223372036854775808")));
            assertError(runner.request(OrderActions.ORDER_TRANSITION, UUID.randomUUID(), overflowingCost),
                    ProtocolErrorCode.INVALID_REQUEST);
            assertEquals("PURCHASING", fixture.orderStatus(orderId));
            assertEquals(3, fixture.orderVersion(orderId));
            assertEquals(3, fixture.historyCount(orderId));

            assertMutation(runner.request(OrderActions.ORDER_TRANSITION, UUID.randomUUID(),
                    transitionPayload(orderId, 3, "DELIVERING", 19_500L)), orderId, "DELIVERING", 4);
            assertEquals(19_500L, fixture.orderActualCost(orderId));
            JsonObject detail = success(requester.request(OrderActions.ORDER_GET, null, idPayload(orderId)))
                    .getAsJsonObject("order");
            assertEquals("DELIVERING", detail.get("status").getAsString());
            assertEquals(19_500L, detail.get("actualCostMinor").getAsLong());
            assertEquals(4, detail.get("version").getAsLong());
            assertEquals(fixture.actorId("runner"), fixture.historyActorId(orderId, 4));
            assertEquals("PURCHASING", fixture.historyFromStatus(orderId, 4));
            assertEquals("DELIVERING", fixture.historyToStatus(orderId, 4));

            assertError(requester.request(OrderActions.ORDER_CONFIRM, UUID.randomUUID(),
                    confirmationPayload(orderId, 4)), ProtocolErrorCode.INVALID_TRANSITION);
            assertError(runner.request(OrderActions.ORDER_TRANSITION, UUID.randomUUID(),
                    transitionPayload(orderId, 4, "DELIVERING", null)), ProtocolErrorCode.INVALID_TRANSITION);
            assertError(runner.request(OrderActions.ORDER_TRANSITION, UUID.randomUUID(),
                    transitionPayload(orderId, 4, "COMPLETED", null)), ProtocolErrorCode.INVALID_REQUEST);
            assertMutation(runner.request(OrderActions.ORDER_TRANSITION, UUID.randomUUID(),
                    transitionPayload(orderId, 4, "DELIVERED", null)), orderId, "DELIVERED", 5);
            assertEquals(5, fixture.historyCount(orderId));
            assertEquals(fixture.actorId("runner"), fixture.historyActorId(orderId, 5));
            assertEquals("DELIVERING", fixture.historyFromStatus(orderId, 5));
            assertEquals("DELIVERED", fixture.historyToStatus(orderId, 5));

            assertError(runner.request(OrderActions.ORDER_CONFIRM, UUID.randomUUID(),
                    confirmationPayload(orderId, 5)), ProtocolErrorCode.FORBIDDEN);
            assertError(outsider.request(OrderActions.ORDER_CONFIRM, UUID.randomUUID(),
                    confirmationPayload(orderId, 5)), ProtocolErrorCode.NOT_FOUND);
            assertError(outsider.request(OrderActions.ORDER_CONFIRM, UUID.randomUUID(),
                    confirmationPayload(missingOrderId, 5)), ProtocolErrorCode.NOT_FOUND);
            assertError(requester.request(OrderActions.ORDER_CONFIRM, UUID.randomUUID(),
                    confirmationPayload(orderId, 4)), ProtocolErrorCode.VERSION_CONFLICT);
            assertMutation(requester.request(OrderActions.ORDER_CONFIRM, UUID.randomUUID(),
                    confirmationPayload(orderId, 5)), orderId, "COMPLETED", 6);

            JsonObject finalDetail = success(requester.request(OrderActions.ORDER_GET, null, idPayload(orderId)))
                    .getAsJsonObject("order");
            assertEquals("COMPLETED", finalDetail.get("status").getAsString());
            assertEquals(19_500L, finalDetail.get("actualCostMinor").getAsLong());
            assertEquals(6, fixture.orderVersion(orderId));
            assertEquals(6, fixture.historyCount(orderId));
            assertEquals(fixture.actorId("requester"), fixture.historyActorId(orderId, 6));
            assertEquals("DELIVERED", fixture.historyFromStatus(orderId, 6));
            assertEquals("COMPLETED", fixture.historyToStatus(orderId, 6));
            assertError(runner.request(OrderActions.ORDER_TRANSITION, UUID.randomUUID(),
                    transitionPayload(orderId, 6, "DELIVERED", null)), ProtocolErrorCode.INVALID_TRANSITION);
            assertEquals(6, fixture.historyCount(orderId));
        }
    }

    @Test
    void fulfillmentOperationInsertFailureRollsBackActualCostStateHistoryAndReplayCommitsOnce() throws Exception {
        try (Fixture fixture = new Fixture(temporaryDirectory.resolve("fulfillment-rollback.sqlite"));
                Peer requester = fixture.peer("requester"); Peer runner = fixture.peer("runner")) {
            UUID orderId = create(requester, fixture.clock.millis() + 60_000);
            success(runner.request(OrderActions.ORDER_ACCEPT, UUID.randomUUID(), confirmationPayload(orderId, 1)));
            JsonObject purchasing = transitionPayload(orderId, 2, "PURCHASING", null);
            assertMutation(runner.request(OrderActions.ORDER_TRANSITION, UUID.randomUUID(), purchasing),
                    orderId, "PURCHASING", 3);
            try (Connection connection = fixture.database.openConnection(); Statement statement = connection.createStatement()) {
                statement.execute("""
                        CREATE TRIGGER reject_transition_operation BEFORE INSERT ON processed_operations
                        WHEN NEW.action = 'ORDER_TRANSITION'
                        BEGIN SELECT RAISE(ABORT, 'synthetic transition result failure'); END
                        """);
            }

            UUID operationId = UUID.randomUUID();
            JsonObject recordPurchase = transitionPayload(orderId, 3, "DELIVERING", 19_500L);
            assertError(runner.request(OrderActions.ORDER_TRANSITION, operationId, recordPurchase),
                    ProtocolErrorCode.INTERNAL_ERROR);
            assertEquals("PURCHASING", fixture.orderStatus(orderId));
            assertEquals(3, fixture.orderVersion(orderId));
            assertEquals(0, fixture.count("SELECT COUNT(*) FROM orders WHERE id = '" + orderId
                    + "' AND actual_cost_minor IS NOT NULL"));
            assertEquals(3, fixture.historyCount(orderId));
            assertEquals(3, fixture.operationCount());
            JsonObject unknown = success(runner.request(OrderActions.OPERATION_STATUS, null,
                    fields("operationId", operationId.toString())));
            assertEquals("NOT_FOUND", unknown.get("state").getAsString());
            assertFalse(unknown.get("conclusive").getAsBoolean());

            try (Connection connection = fixture.database.openConnection(); Statement statement = connection.createStatement()) {
                statement.execute("DROP TRIGGER reject_transition_operation");
            }
            assertMutation(runner.request(OrderActions.ORDER_TRANSITION, operationId, recordPurchase),
                    orderId, "DELIVERING", 4);
            assertMutation(runner.request(OrderActions.ORDER_TRANSITION, operationId, recordPurchase),
                    orderId, "DELIVERING", 4);
            assertEquals("DELIVERING", fixture.orderStatus(orderId));
            assertEquals(4, fixture.orderVersion(orderId));
            assertEquals(19_500L, fixture.orderActualCost(orderId));
            assertEquals(4, fixture.historyCount(orderId));
            assertEquals(4, fixture.operationCount());
            assertEquals(fixture.actorId("runner"), fixture.historyActorId(orderId, 4));
        }
    }

    @Test
    void runnerMayCancelPurchasingOnlyAfterAttestingNoSpendAndCannotCancelAfterCostIsRecorded() throws Exception {
        try (Fixture fixture = new Fixture(temporaryDirectory.resolve("purchase-cancellation.sqlite"));
                Peer requester = fixture.peer("requester"); Peer runner = fixture.peer("runner")) {
            UUID failedOrder = create(requester, fixture.clock.millis() + 60_000);
            success(runner.request(OrderActions.ORDER_ACCEPT, UUID.randomUUID(), confirmationPayload(failedOrder, 1)));
            assertMutation(runner.request(OrderActions.ORDER_TRANSITION, UUID.randomUUID(),
                    transitionPayload(failedOrder, 2, "PURCHASING", null)), failedOrder, "PURCHASING", 3);

            JsonObject missingAttestation = fields("orderId", failedOrder.toString());
            missingAttestation.addProperty("expectedVersion", 3);
            missingAttestation.addProperty("reason", "Barang tidak tersedia");
            assertError(runner.request(OrderActions.ORDER_CANCEL, UUID.randomUUID(), missingAttestation),
                    ProtocolErrorCode.INVALID_TRANSITION);
            JsonObject missingReason = fields("orderId", failedOrder.toString());
            missingReason.addProperty("expectedVersion", 3);
            missingReason.addProperty("purchaseFailed", true);
            assertError(runner.request(OrderActions.ORDER_CANCEL, UUID.randomUUID(), missingReason),
                    ProtocolErrorCode.INVALID_TRANSITION);
            assertEquals("PURCHASING", fixture.orderStatus(failedOrder));
            assertEquals(3, fixture.historyCount(failedOrder));

            JsonObject attestedFailure = fields("orderId", failedOrder.toString());
            attestedFailure.addProperty("expectedVersion", 3);
            attestedFailure.addProperty("reason", "Barang tidak tersedia");
            attestedFailure.addProperty("purchaseFailed", true);
            assertMutation(runner.request(OrderActions.ORDER_CANCEL, UUID.randomUUID(), attestedFailure),
                    failedOrder, "CANCELLED", 4);
            assertEquals(0, fixture.count("SELECT COUNT(*) FROM orders WHERE id = '" + failedOrder
                    + "' AND actual_cost_minor IS NOT NULL"));
            assertEquals(4, fixture.historyCount(failedOrder));
            assertEquals(fixture.actorId("runner"), fixture.historyActorId(failedOrder, 4));
            assertEquals("PURCHASING", fixture.historyFromStatus(failedOrder, 4));
            assertEquals("CANCELLED", fixture.historyToStatus(failedOrder, 4));
            assertEquals("Barang tidak tersedia", fixture.historyReason(failedOrder, 4));

            UUID spentOrder = create(requester, fixture.clock.millis() + 60_000);
            success(runner.request(OrderActions.ORDER_ACCEPT, UUID.randomUUID(), confirmationPayload(spentOrder, 1)));
            assertMutation(runner.request(OrderActions.ORDER_TRANSITION, UUID.randomUUID(),
                    transitionPayload(spentOrder, 2, "PURCHASING", null)), spentOrder, "PURCHASING", 3);
            assertMutation(runner.request(OrderActions.ORDER_TRANSITION, UUID.randomUUID(),
                    transitionPayload(spentOrder, 3, "DELIVERING", 1_000L)), spentOrder, "DELIVERING", 4);
            JsonObject attemptedAfterSpend = fields("orderId", spentOrder.toString());
            attemptedAfterSpend.addProperty("expectedVersion", 4);
            attemptedAfterSpend.addProperty("reason", "Pesanan gagal");
            attemptedAfterSpend.addProperty("purchaseFailed", true);
            assertError(runner.request(OrderActions.ORDER_CANCEL, UUID.randomUUID(), attemptedAfterSpend),
                    ProtocolErrorCode.INVALID_TRANSITION);
            assertEquals("DELIVERING", fixture.orderStatus(spentOrder));
            assertEquals(4, fixture.orderVersion(spentOrder));
            assertEquals(1_000L, fixture.orderActualCost(spentOrder));
            assertEquals(4, fixture.historyCount(spentOrder));
        }
    }

    @Test
    void lostCreateResponseReplaysAcrossServerRestartWithoutDuplicateOrderOrPii() throws Exception {
        try (Fixture fixture = new Fixture(temporaryDirectory.resolve("lost-response.sqlite"))) {
            CountDownLatch committed = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            UUID operationId = UUID.randomUUID();
            JsonObject requestPayload = draft(fixture.clock.millis() + 60_000);
            fixture.restartWith(new TcpRequestHandler() {
                @Override
                public JsonObject handle(String sessionId, ProtocolEnvelope request) throws Exception {
                    JsonObject response = fixture.applicationHandler.handle(sessionId, request);
                    if (OrderActions.ORDER_CREATE.equals(request.action()) && operationId.toString().equals(request.operationId())) {
                        committed.countDown();
                        release.await(5, TimeUnit.SECONDS);
                    }
                    return response;
                }

                @Override
                public void connectionOpened(String sessionId) {
                    fixture.applicationHandler.connectionOpened(sessionId);
                }

                @Override
                public void connectionClosed(String sessionId) {
                    fixture.applicationHandler.connectionClosed(sessionId);
                }
            });
            try (Peer original = fixture.peer("requester")) {
                original.send(OrderActions.ORDER_CREATE, operationId, requestPayload);
                assertTrue(committed.await(10, TimeUnit.SECONDS), "server committed before response was blocked");
                original.close();
                release.countDown();
            } finally {
                release.countDown();
            }
            UUID operationActor = fixture.actorId("requester");
            waitUntil(() -> fixture.operationCount(operationActor) == 1, Duration.ofSeconds(5));
            fixture.restart();
            try (Peer retry = fixture.peer("requester")) {
                ProtocolEnvelope replay = retry.request(OrderActions.ORDER_CREATE, operationId, requestPayload);
                JsonObject result = success(replay);
                UUID orderId = UUID.fromString(result.get("orderId").getAsString());
                assertEquals(1, fixture.count("SELECT COUNT(*) FROM orders"));
                assertEquals(1, fixture.count("SELECT COUNT(*) FROM order_status_history"));
                assertEquals(1, fixture.operationCount(operationActor));
                assertEquals("OPEN", fixture.orderStatus(orderId));
                String stored = fixture.singleText("SELECT CAST(response_json AS TEXT) FROM processed_operations");
                assertFalse(stored.contains("Synthetic campus delivery address"));
                assertFalse(stored.contains("Synthetic note"));
                assertTrue(stored.contains("COMMITTED"));
            }
        }
    }

    @Test
    void lostFulfillmentResponseReplaysAfterRestartAndReconnectShowsCanonicalStateAndHistory() throws Exception {
        try (Fixture fixture = new Fixture(temporaryDirectory.resolve("lost-fulfillment-response.sqlite"))) {
            UUID orderId;
            UUID operationId = UUID.randomUUID();
            JsonObject transition;
            CountDownLatch committed = new CountDownLatch(1);
            CountDownLatch release = new CountDownLatch(1);
            int originalPort;
            try (Peer requester = fixture.peer("requester"); Peer runner = fixture.peer("runner")) {
                originalPort = fixture.server.localPort();
                orderId = create(requester, fixture.clock.millis() + 60_000);
                success(runner.request(OrderActions.ORDER_ACCEPT, UUID.randomUUID(), confirmationPayload(orderId, 1)));
                assertMutation(runner.request(OrderActions.ORDER_TRANSITION, UUID.randomUUID(),
                        transitionPayload(orderId, 2, "PURCHASING", null)), orderId, "PURCHASING", 3);
                transition = transitionPayload(orderId, 3, "DELIVERING", 19_500L);
            }

            JsonObject requestPayload = transition;
            fixture.restartWith(new TcpRequestHandler() {
                @Override
                public JsonObject handle(String sessionId, ProtocolEnvelope request) throws Exception {
                    JsonObject response = fixture.applicationHandler.handle(sessionId, request);
                    if (OrderActions.ORDER_TRANSITION.equals(request.action())
                            && operationId.toString().equals(request.operationId())) {
                        committed.countDown();
                        release.await(5, TimeUnit.SECONDS);
                    }
                    return response;
                }

                @Override
                public void connectionOpened(String sessionId) {
                    fixture.applicationHandler.connectionOpened(sessionId);
                }

                @Override
                public void connectionClosed(String sessionId) {
                    fixture.applicationHandler.connectionClosed(sessionId);
                }
            });
            assertEquals(originalPort, fixture.server.localPort(), "restart must bind the same endpoint");
            try (Peer independentRequester = fixture.peer("requester"); Peer original = fixture.peer("runner")) {
                original.send(OrderActions.ORDER_TRANSITION, operationId, requestPayload);
                assertTrue(committed.await(10, TimeUnit.SECONDS), "fulfillment transition committed before reply was blocked");
                JsonObject whileReplyBlocked = success(independentRequester.request(OrderActions.ORDER_GET, null,
                        idPayload(orderId))).getAsJsonObject("order");
                assertEquals("DELIVERING", whileReplyBlocked.get("status").getAsString(),
                        "committed data is readable on another live session while the original reply is blocked");
                assertEquals(19_500L, whileReplyBlocked.get("actualCostMinor").getAsLong());
                original.close();
                JsonObject afterDisconnect = success(independentRequester.request(OrderActions.ORDER_GET, null,
                        idPayload(orderId))).getAsJsonObject("order");
                assertEquals("DELIVERING", afterDisconnect.get("status").getAsString(),
                        "runner disconnect must not roll back committed data or disturb the requester session");
                release.countDown();
            } finally {
                release.countDown();
            }

            UUID runnerId = fixture.actorId("runner");
            waitUntil(() -> fixture.operationCount(runnerId) == 3, Duration.ofSeconds(5));
            assertEquals("DELIVERING", fixture.orderStatus(orderId));
            assertEquals(4, fixture.orderVersion(orderId));
            assertEquals(19_500L, fixture.orderActualCost(orderId));
            assertEquals(4, fixture.historyCount(orderId));

            fixture.restart();
            assertEquals(originalPort, fixture.server.localPort(), "recovery must reuse the original endpoint");
            try (Peer reauthenticatedRunner = fixture.peer("runner")) {
                JsonObject status = success(reauthenticatedRunner.request(OrderActions.OPERATION_STATUS, null,
                        fields("operationId", operationId.toString())));
                assertEquals("COMMITTED", status.get("state").getAsString());
                assertMutation(reauthenticatedRunner.request(OrderActions.ORDER_TRANSITION, operationId,
                        requestPayload), orderId, "DELIVERING", 4);
                assertEquals(3, fixture.operationCount(runnerId), "replay must not create another operation row");
            }

            try (Peer reauthenticatedRequester = fixture.peer("requester");
                    Peer independentRunner = fixture.peer("runner")) {
                JsonObject detail = success(reauthenticatedRequester.request(OrderActions.ORDER_GET, null,
                        idPayload(orderId))).getAsJsonObject("order");
                assertEquals("DELIVERING", detail.get("status").getAsString());
                assertEquals(4, detail.get("version").getAsLong());
                assertEquals(19_500L, detail.get("actualCostMinor").getAsLong());

                JsonObject requested = success(reauthenticatedRequester.request(OrderActions.MY_ORDERS, null,
                        myOrders("REQUESTED", "ACTIVE", 0, 10)));
                assertTrue(requested.getAsJsonArray("orders").asList().stream()
                        .anyMatch(item -> orderId.toString().equals(item.getAsJsonObject().get("id").getAsString())
                                && "DELIVERING".equals(item.getAsJsonObject().get("status").getAsString())));

                JsonObject history = success(independentRunner.request(OrderActions.ORDER_HISTORY, null,
                        historyPayload(orderId, 0, 10)));
                assertEquals(List.of("OPEN", "ACCEPTED", "PURCHASING", "DELIVERING"),
                        history.getAsJsonArray("entries").asList().stream()
                                .map(item -> item.getAsJsonObject().get("toStatus").getAsString()).toList());
                assertEquals(runnerId, fixture.historyActorId(orderId, 4));
                assertEquals("PURCHASING", fixture.historyFromStatus(orderId, 4));
                assertEquals("DELIVERING", fixture.historyToStatus(orderId, 4));
                assertEquals(4, fixture.historyCount(orderId));
                assertEquals(4, fixture.operationCount());
            }
        }
    }

    @Test
    void tenItemMaximumLegalListPageFitsTheRealTcpJsonFrame() throws Exception {
        try (Fixture fixture = new Fixture(temporaryDirectory.resolve("bounded-page.sqlite"));
                Peer requester = fixture.peer("requester"); Peer runner = fixture.peer("runner")) {
            UUID owner = fixture.actorId("requester");
            fixture.insertWideOpenOrders(owner, 11);
            Captured response = runner.requestCaptured(OrderActions.ORDER_LIST, null, page(0, 10));
            assertTrue(response.envelope().success());
            JsonObject payload = response.envelope().payload();
            assertEquals(10, payload.getAsJsonArray("orders").size());
            assertEquals(11, payload.get("totalItems").getAsInt());
            assertTrue(payload.get("hasMore").getAsBoolean());
            assertTrue(response.jsonBytes() <= FrameCodec.MAX_JSON_PAYLOAD_BYTES,
                    "actual server JSON frame must fit the protocol payload cap");
            assertTrue(response.jsonBytes() > 0);
        }
    }

    @Test
    void amountOverflowAndInvalidUnicodeAreRejectedBeforeAnyOrderWrite() throws Exception {
        try (Fixture fixture = new Fixture(temporaryDirectory.resolve("validation.sqlite"));
                Peer requester = fixture.peer("requester")) {
            JsonObject overflow = draft(fixture.clock.millis() + 60_000);
            overflow.addProperty("budgetMinor", Long.MAX_VALUE);
            overflow.addProperty("feeMinor", 1);
            assertError(requester.request(OrderActions.ORDER_CREATE, UUID.randomUUID(), overflow),
                    ProtocolErrorCode.BUDGET_EXCEEDED);

            JsonObject badText = draft(fixture.clock.millis() + 60_000);
            badText.addProperty("title", "Bad\u0000title");
            assertError(requester.request(OrderActions.ORDER_CREATE, UUID.randomUUID(), badText),
                    ProtocolErrorCode.INVALID_REQUEST);

            JsonObject codePointLimit = draft(fixture.clock.millis() + 60_000);
            codePointLimit.addProperty("title", "😀".repeat(120));
            assertTrue(success(requester.request(OrderActions.ORDER_CREATE, UUID.randomUUID(), codePointLimit))
                    .has("orderId"));
            JsonObject tooManyCodePoints = draft(fixture.clock.millis() + 60_000);
            tooManyCodePoints.addProperty("title", "😀".repeat(121));
            assertError(requester.request(OrderActions.ORDER_CREATE, UUID.randomUUID(), tooManyCodePoints),
                    ProtocolErrorCode.INVALID_REQUEST);

            assertEquals(1, fixture.count("SELECT COUNT(*) FROM orders"));
            assertEquals(1, fixture.count("SELECT COUNT(*) FROM order_status_history"));

            JsonObject unpairedSurrogate = draft(fixture.clock.millis() + 60_000);
            unpairedSurrogate.addProperty("title", "SURROGATE_SENTINEL");
            ProtocolEnvelope rawRequest = ProtocolEnvelope.request(UUID.randomUUID().toString(),
                    UUID.randomUUID().toString(), OrderActions.ORDER_CREATE, unpairedSurrogate);
            String rawJson = new String(rawRequest.toJsonBytes(), StandardCharsets.UTF_8)
                    .replace("SURROGATE_SENTINEL", "\\" + "uD800");
            assertThrows(EOFException.class,
                    () -> requester.requestRawJson(rawJson.getBytes(StandardCharsets.UTF_8)));
            assertEquals(1, fixture.count("SELECT COUNT(*) FROM orders"),
                    "malformed UTF-16 escape must not produce an order");
            assertEquals(1, fixture.operationCount());
        }
    }

    private static UUID create(Peer requester, long deadline) throws Exception {
        return UUID.fromString(success(requester.request(OrderActions.ORDER_CREATE, UUID.randomUUID(), draft(deadline)))
                .get("orderId").getAsString());
    }

    private static JsonObject draft(long deadline) {
        JsonObject payload = new JsonObject();
        payload.addProperty("title", "Roti bakar dekat kampus");
        payload.addProperty("details", "Synthetic request for two portions");
        payload.addProperty("purchaseLocation", "Kantin Utama");
        payload.addProperty("privateDeliveryAddress", "Synthetic campus delivery address");
        payload.addProperty("notes", "Synthetic note");
        payload.addProperty("budgetMinor", 20_000);
        payload.addProperty("feeMinor", 2_000);
        payload.addProperty("deadlineMs", deadline);
        return payload;
    }

    private static JsonObject transitionPayload(UUID orderId, long expectedVersion, String targetStatus,
            Long actualCostMinor) {
        JsonObject payload = fields("orderId", orderId.toString());
        payload.addProperty("expectedVersion", expectedVersion);
        payload.addProperty("targetStatus", targetStatus);
        if (actualCostMinor != null) {
            payload.addProperty("actualCostMinor", actualCostMinor);
        }
        return payload;
    }

    private static JsonObject confirmationPayload(UUID orderId, long expectedVersion) {
        JsonObject payload = fields("orderId", orderId.toString());
        payload.addProperty("expectedVersion", expectedVersion);
        return payload;
    }

    private static void assertMutation(ProtocolEnvelope envelope, UUID orderId, String status, long version) {
        JsonObject result = success(envelope);
        assertEquals(orderId.toString(), result.get("orderId").getAsString());
        assertEquals(status, result.get("status").getAsString());
        assertEquals(version, result.get("version").getAsLong());
    }

    private static JsonObject page(int page, int pageSize) {
        JsonObject payload = new JsonObject();
        payload.addProperty("page", page);
        payload.addProperty("pageSize", pageSize);
        return payload;
    }

    private static JsonObject myOrders(String scope, String group, int page, int pageSize) {
        JsonObject payload = page(page, pageSize);
        payload.addProperty("scope", scope);
        payload.addProperty("statusGroup", group);
        return payload;
    }

    private static JsonObject idPayload(UUID id) {
        return fields("orderId", id.toString());
    }

    private static JsonObject historyPayload(UUID orderId, int page, int size) {
        JsonObject payload = fields("orderId", orderId.toString());
        payload.addProperty("page", page);
        payload.addProperty("pageSize", size);
        return payload;
    }

    private static JsonObject fields(String key, String value) {
        JsonObject payload = new JsonObject();
        payload.addProperty(key, value);
        return payload;
    }

    private static JsonObject success(ProtocolEnvelope response) {
        assertTrue(response.success(), () -> "Expected success for " + response.action() + ": " + response.error());
        return response.payload();
    }

    private static void assertError(ProtocolEnvelope response, ProtocolErrorCode code) {
        assertFalse(response.success(), () -> "Expected failure for " + response.action());
        assertEquals(code, response.error().code());
        assertNull(response.payload());
    }

    private static void assertNotEqualsSuccess(ProtocolEnvelope first, ProtocolEnvelope second) {
        assertTrue(Boolean.TRUE.equals(first.success()) ^ Boolean.TRUE.equals(second.success()),
                "exactly one concurrent operation should commit");
    }

    private static List<JsonObject> objects(Iterable<JsonElement> values) {
        List<JsonObject> result = new ArrayList<>();
        values.forEach(value -> result.add(value.getAsJsonObject()));
        return result;
    }

    private static void waitUntil(CheckedCondition condition, Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.isTrue()) {
                return;
            }
            Thread.yield();
        }
        assertTrue(condition.isTrue(), "condition was not observed before deadline");
    }

    @FunctionalInterface
    private interface CheckedCondition {
        boolean isTrue() throws Exception;
    }

    private record Captured(ProtocolEnvelope envelope, int jsonBytes) { }
    private record MeasuredResponse(ProtocolEnvelope envelope, long elapsedNanos) { }

    private static final class Peer implements AutoCloseable {
        private final Socket socket = new Socket();

        private Peer(int port) throws IOException {
            socket.connect(new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), port), 2_000);
            socket.setSoTimeout(8_000);
            JsonObject hello = new JsonObject();
            hello.addProperty("protocolVersion", 1);
            assertTrue(success(request("HELLO", null, hello)).has("protocolVersion"));
        }

        private void login(String username) throws IOException {
            JsonObject credentials = fields("username", username);
            credentials.addProperty("password", PASSWORD);
            success(request(AuthActions.LOGIN, null, credentials));
        }

        private ProtocolEnvelope request(String action, Object operationId, JsonObject payload) throws IOException {
            return requestCaptured(action, operationId, payload).envelope();
        }

        private ProtocolEnvelope requestRawJson(byte[] json) throws IOException {
            FrameCodec.write(new WireFrame(FrameType.JSON, json), socket.getOutputStream());
            WireFrame frame = FrameCodec.read(socket.getInputStream());
            if (frame == null) {
                throw new EOFException("Expected a server response");
            }
            assertEquals(FrameType.JSON, frame.type());
            return ProtocolEnvelope.fromJsonBytes(frame.payload());
        }

        private Captured requestCaptured(String action, Object operationId, JsonObject payload) throws IOException {
            ProtocolEnvelope request = send(action, operationId, payload);
            WireFrame frame = FrameCodec.read(socket.getInputStream());
            if (frame == null) {
                throw new EOFException("Expected a server response");
            }
            assertEquals(FrameType.JSON, frame.type());
            ProtocolEnvelope response = ProtocolEnvelope.fromJsonBytes(frame.payload());
            assertEquals(request.requestId(), response.requestId());
            assertEquals(request.action(), response.action());
            return new Captured(response, frame.payload().length);
        }

        private ProtocolEnvelope send(String action, Object operationId, JsonObject payload) throws IOException {
            String operationIdText = operationId instanceof UUID uuid ? uuid.toString() : (String) operationId;
            ProtocolEnvelope request = ProtocolEnvelope.request(UUID.randomUUID().toString(), operationIdText, action, payload);
            FrameCodec.write(new WireFrame(FrameType.JSON, request.toJsonBytes()), socket.getOutputStream());
            return request;
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }

    private static final class Fixture implements AutoCloseable {
        private final Path path;
        private final MutableClock clock = new MutableClock(START_TIME);
        private final List<Actor> actors = new ArrayList<>();
        private int port;
        private SqliteDatabase database;
        private WriteCoordinator writes;
        private UserAccountRepository accounts;
        private SessionRegistry sessions;
        private OrderService orders;
        private ApplicationRequestHandler applicationHandler;
        private TcpServer server;

        private Fixture(Path path) throws Exception {
            this.path = path;
            initializeDatabase();
            seedActors();
            initializeHandlers();
            start(null);
        }

        private void initializeDatabase() throws Exception {
            database = new SqliteDatabase(path);
            writes = new WriteCoordinator(database);
            accounts = new UserAccountRepository(database, writes);
        }

        private void seedActors() throws Exception {
            if (!actors.isEmpty()) {
                return;
            }
            PasswordHasher hasher = new PasswordHasher();
            for (String key : List.of("requester", "runner", "outsider")) {
                UUID id = UUID.randomUUID();
                String username = "synthetic." + key;
                PasswordHash passwordHash = hasher.hash(PASSWORD.toCharArray());
                accounts.create(id, username, "Synthetic " + key, passwordHash, Instant.ofEpochMilli(clock.millis()));
                actors.add(new Actor(key, id, username));
            }
        }

        private void initializeHandlers() throws Exception {
            sessions = new SessionRegistry(Duration.ofHours(1), 16, clock);
            PasswordHasher hasher = new PasswordHasher();
            AuthenticationRequestHandler auth = new AuthenticationRequestHandler(accounts, hasher, sessions);
            orders = new OrderService(database, writes, new IdempotencyStore(writes), clock);
            applicationHandler = new ApplicationRequestHandler(auth, new OrderRequestHandler(orders, sessions));
        }

        private void start(TcpRequestHandler override) throws IOException {
            TcpServerConfig defaults = TcpServerConfig.defaults();
            TcpServerConfig config = new TcpServerConfig(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), port,
                    defaults.maxSessions(), defaults.idleReadTimeout(), defaults.maxFrameDuration(),
                    defaults.maxWriteDuration(), defaults.maxOutboundMessages(), defaults.maxOutboundBytes());
            server = new TcpServer(config, ApplicationRequestHandler.ALL_ACTIONS,
                    override == null ? applicationHandler : override);
            server.start();
            port = server.localPort();
        }

        private Peer peer(String actorKey) throws IOException {
            Actor actor = actors.stream().filter(candidate -> candidate.key().equals(actorKey)).findFirst().orElseThrow();
            Peer peer = new Peer(server.localPort());
            peer.login(actor.username());
            return peer;
        }

        private Peer peerUnauthenticated() throws IOException {
            return new Peer(server.localPort());
        }

        private UUID actorId(String actorKey) {
            return actors.stream().filter(actor -> actor.key().equals(actorKey)).findFirst().orElseThrow().id();
        }

        private void restart() throws Exception {
            restartWith(null);
        }

        private void restartWith(TcpRequestHandler handler) throws Exception {
            if (server != null) {
                server.close();
            }
            initializeDatabase();
            initializeHandlers();
            start(handler);
        }

        private String orderStatus(UUID orderId) throws Exception {
            return singleText("SELECT status FROM orders WHERE id = '" + orderId + "'");
        }

        private UUID orderRunnerId(UUID orderId) throws Exception {
            String runnerId = singleNullableText("SELECT runner_id FROM orders WHERE id = '" + orderId + "'");
            return runnerId == null ? null : UUID.fromString(runnerId);
        }

        private UUID orderRequesterId(UUID orderId) throws Exception {
            return UUID.fromString(singleText("SELECT requester_id FROM orders WHERE id = '" + orderId + "'"));
        }

        private UUID historyActorId(UUID orderId, long resultingVersion) throws Exception {
            return UUID.fromString(singleText("SELECT actor_id FROM order_status_history WHERE order_id = '"
                    + orderId + "' AND resulting_version = " + resultingVersion));
        }

        private String historyFromStatus(UUID orderId, long resultingVersion) throws Exception {
            return singleText("SELECT from_status FROM order_status_history WHERE order_id = '"
                    + orderId + "' AND resulting_version = " + resultingVersion);
        }

        private String historyToStatus(UUID orderId, long resultingVersion) throws Exception {
            return singleText("SELECT to_status FROM order_status_history WHERE order_id = '"
                    + orderId + "' AND resulting_version = " + resultingVersion);
        }

        private String historyReason(UUID orderId, long resultingVersion) throws Exception {
            return singleText("SELECT reason FROM order_status_history WHERE order_id = '"
                    + orderId + "' AND resulting_version = " + resultingVersion);
        }

        private long orderActualCost(UUID orderId) throws Exception {
            return singleLong("SELECT actual_cost_minor FROM orders WHERE id = '" + orderId + "'");
        }

        private long orderVersion(UUID orderId) throws Exception {
            return singleLong("SELECT version FROM orders WHERE id = '" + orderId + "'");
        }

        private void setOrderVersion(UUID orderId, long version) throws Exception {
            writes.write(connection -> {
                try (PreparedStatement statement = connection.prepareStatement(
                        "UPDATE orders SET version = ? WHERE id = ?")) {
                    statement.setLong(1, version);
                    statement.setString(2, orderId.toString());
                    assertEquals(1, statement.executeUpdate());
                }
                return null;
            });
        }

        private int historyCount(UUID orderId) throws Exception {
            return Math.toIntExact(singleLong("SELECT COUNT(*) FROM order_status_history WHERE order_id = '" + orderId + "'"));
        }

        private int operationCount() throws Exception {
            return Math.toIntExact(singleLong("SELECT COUNT(*) FROM processed_operations"));
        }

        private int operationCount(UUID actorId) throws Exception {
            return Math.toIntExact(singleLong(
                    "SELECT COUNT(*) FROM processed_operations WHERE actor_id = '" + actorId + "'"));
        }

        private int count(String sql) throws Exception {
            return Math.toIntExact(singleLong(sql));
        }

        private String singleText(String sql) throws Exception {
            try (Connection connection = database.openConnection(); Statement statement = connection.createStatement();
                    ResultSet result = statement.executeQuery(sql)) {
                assertTrue(result.next());
                return result.getString(1);
            }
        }

        private String singleNullableText(String sql) throws Exception {
            try (Connection connection = database.openConnection(); Statement statement = connection.createStatement();
                    ResultSet result = statement.executeQuery(sql)) {
                assertTrue(result.next());
                return result.getString(1);
            }
        }

        private long singleLong(String sql) throws Exception {
            try (Connection connection = database.openConnection(); Statement statement = connection.createStatement();
                    ResultSet result = statement.executeQuery(sql)) {
                assertTrue(result.next());
                return result.getLong(1);
            }
        }

        private void insertWideOpenOrders(UUID ownerId, int count) throws Exception {
            accounts.updateDisplayName(ownerId, "D".repeat(80), Instant.ofEpochMilli(clock.millis()));
            writes.write(connection -> {
                try (PreparedStatement statement = connection.prepareStatement("""
                        INSERT INTO orders(id, public_code, requester_id, title, details, purchase_location,
                            private_delivery_address, notes, budget_minor, fee_minor, status, deadline_ms,
                            version, created_at_ms, updated_at_ms)
                        VALUES (?, ?, ?, ?, '', ?, 'Synthetic hidden address', 'Synthetic hidden note',
                            10000, 100, 'OPEN', ?, 1, ?, ?)
                        """)) {
                    for (int index = 0; index < count; index++) {
                        UUID id = UUID.randomUUID();
                        long timestamp = clock.millis() + index;
                        statement.setString(1, id.toString());
                        statement.setString(2, "NY-" + id.toString().replace("-", "").substring(0, 26));
                        statement.setString(3, ownerId.toString());
                        statement.setString(4, "T".repeat(120));
                        statement.setString(5, "L".repeat(160));
                        statement.setLong(6, clock.millis() + 60_000);
                        statement.setLong(7, timestamp);
                        statement.setLong(8, timestamp);
                        statement.addBatch();
                    }
                    statement.executeBatch();
                }
                return null;
            });
        }

        @Override
        public void close() {
            if (server != null) {
                server.close();
            }
        }
    }

    private record Actor(String key, UUID id, String username) { }

    private static final class MutableClock extends Clock {
        private final AtomicLong epochMillis;

        private MutableClock(long start) {
            epochMillis = new AtomicLong(start);
        }

        void set(long value) {
            epochMillis.set(value);
        }

        @Override
        public ZoneId getZone() {
            return ZoneId.of("UTC");
        }

        @Override
        public Clock withZone(ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return Instant.ofEpochMilli(millis());
        }

        @Override
        public long millis() {
            return epochMillis.get();
        }
    }
}
