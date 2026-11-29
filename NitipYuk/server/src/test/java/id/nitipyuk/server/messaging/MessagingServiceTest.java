package id.nitipyuk.server.messaging;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import com.google.gson.JsonObject;
import id.nitipyuk.server.persistence.IdempotencyConflictException;
import id.nitipyuk.server.persistence.IdempotencyStore;
import id.nitipyuk.server.persistence.SqliteDatabase;
import id.nitipyuk.server.persistence.WriteCoordinator;
import id.nitipyuk.shared.protocol.FrameCodec;
import id.nitipyuk.shared.protocol.ProtocolEnvelope;
import id.nitipyuk.shared.protocol.ProtocolErrorCode;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import java.time.Clock;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class MessagingServiceTest {
    private static final long NOW = 1_800_000_000_000L;
    private static final String PASSWORD_HASH = "pbkdf2-sha256$" + "a".repeat(96);
    private static final Gson GSON = new Gson();

    @TempDir
    Path temporaryDirectory;

    private SqliteDatabase database;
    private MessagingService messaging;
    private UUID requester;
    private UUID runner;
    private UUID outsider;
    private UUID order;

    @BeforeEach
    void setUp() throws Exception {
        database = new SqliteDatabase(temporaryDirectory.resolve("messaging.sqlite"));
        WriteCoordinator writes = new WriteCoordinator(database);
        messaging = new MessagingService(database, writes, new IdempotencyStore(writes),
                Clock.fixed(Instant.ofEpochMilli(NOW), ZoneOffset.UTC));
        requester = user("pemesan", "Pemesan Uji");
        runner = user("runner", "Runner Uji");
        outsider = user("oranglain", "Pengamat Uji");
        order = order(requester, runner, "ACCEPTED");
    }

    @Test
    void terminalOrderHistoryIsReadableAndExactCommittedRetryRemainsReplayable() throws Exception {
        JsonObject payload = payload(order, "  Sampai gerbang kampus ya.  ");
        UUID operationId = UUID.randomUUID();

        MessagingService.SendOutcome first = messaging.send(requester, operationId, bytes(payload),
                order, "  Sampai gerbang kampus ya.  ");
        MessagingService.SendOutcome replay = messaging.send(requester, operationId, bytes(payload),
                order, "  Sampai gerbang kampus ya.  ");

        assertNull(first.errorCode());
        assertTrue(first.createdNow());
        assertFalse(replay.createdNow());
        assertEquals(first.message(), replay.message());
        assertEquals("Sampai gerbang kampus ya.", first.message().get("text").getAsString());
        assertEquals(1, rowCount("messages"));
        assertEquals(1, rowCount("processed_operations"));

        try (Connection connection = database.openConnection(); PreparedStatement statement = connection.prepareStatement(
                "UPDATE orders SET status='CANCELLED', version=version+1 WHERE id=?")) {
            statement.setString(1, order.toString());
            statement.executeUpdate();
        }
        MessagingService.SendOutcome terminalReplay = messaging.send(requester, operationId, bytes(payload),
                order, "  Sampai gerbang kampus ya.  ");
        assertNull(terminalReplay.errorCode());
        assertFalse(terminalReplay.createdNow());
        assertEquals(first.message(), terminalReplay.message());

        MessagingService.SendOutcome fresh = messaging.send(requester, UUID.randomUUID(),
                bytes(payload(order, "Pesan baru setelah batal")), order, "Pesan baru setelah batal");
        assertEquals(ProtocolErrorCode.INVALID_TRANSITION, fresh.errorCode());
        MessagingService.Page history = messaging.listMessages(requester, order, 0, 4);
        assertEquals(1, history.payload().getAsJsonArray("messages").size());
        assertEquals(first.message().get("id"), history.payload().getAsJsonArray("messages")
                .get(0).getAsJsonObject().get("id"));
    }

    @Test
    void concurrentExactRetriesCreateOneMessage() throws Exception {
        JsonObject payload = payload(order, "Saya tiba di gerbang utara.");
        byte[] requestPayload = bytes(payload);
        UUID operationId = UUID.randomUUID();
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            var first = executor.submit(() -> {
                assertTrue(start.await(5, TimeUnit.SECONDS));
                return messaging.send(requester, operationId, requestPayload, order,
                        "Saya tiba di gerbang utara.");
            });
            var second = executor.submit(() -> {
                assertTrue(start.await(5, TimeUnit.SECONDS));
                return messaging.send(requester, operationId, requestPayload, order,
                        "Saya tiba di gerbang utara.");
            });
            start.countDown();
            MessagingService.SendOutcome left = first.get(10, TimeUnit.SECONDS);
            MessagingService.SendOutcome right = second.get(10, TimeUnit.SECONDS);
            assertNotEquals(left.createdNow(), right.createdNow());
            assertEquals(left.message(), right.message());
        }
        assertEquals(1, rowCount("messages"));
        assertEquals(1, rowCount("processed_operations"));
    }

    @Test
    void operationIdCollisionWithDifferentMessagePayloadIsRejected() throws Exception {
        UUID operationId = UUID.randomUUID();
        JsonObject firstPayload = payload(order, "Prima");
        messaging.send(requester, operationId, bytes(firstPayload), order, "Prima");

        JsonObject changedPayload = payload(order, "Pesan berbeda");
        assertThrows(IdempotencyConflictException.class,
                () -> messaging.send(requester, operationId, bytes(changedPayload), order, "Pesan berbeda"));
        assertEquals(1, rowCount("messages"));
        assertEquals(1, rowCount("processed_operations"));
    }

    @Test
    void outsiderCannotReadOrSendAndUnassignedOrderCannotStartChat() throws Exception {
        MessagingService.MessagingException readError = assertThrows(MessagingService.MessagingException.class,
                () -> messaging.listMessages(outsider, order, 0, 4));
        assertEquals(ProtocolErrorCode.NOT_FOUND, readError.code());

        MessagingService.SendOutcome denied = messaging.send(outsider, UUID.randomUUID(),
                bytes(payload(order, "Jangan bocorkan alamat.")), order, "Jangan bocorkan alamat.");
        assertEquals(ProtocolErrorCode.NOT_FOUND, denied.errorCode());
        assertEquals(0, rowCount("messages"));

        UUID openOrder = order(requester, null, "OPEN");
        MessagingService.SendOutcome notReady = messaging.send(requester, UUID.randomUUID(),
                bytes(payload(openOrder, "Belum ada kurir.")), openOrder, "Belum ada kurir.");
        assertEquals(ProtocolErrorCode.INVALID_TRANSITION, notReady.errorCode());
        assertEquals(0, rowCount("messages"));
    }

    @Test
    void messagePagesAreStableAndBounded() throws Exception {
        for (int index = 0; index < 3; index++) {
            String text = "Pesan " + index;
            messaging.send(index % 2 == 0 ? requester : runner, UUID.randomUUID(),
                    bytes(payload(order, text)), order, text);
        }

        JsonObject firstPage = messaging.listMessages(requester, order, 0, 2).payload();
        JsonObject secondPage = messaging.listMessages(runner, order, 1, 2).payload();
        assertEquals(3, firstPage.get("totalItems").getAsInt());
        assertTrue(firstPage.get("hasMore").getAsBoolean());
        assertFalse(secondPage.get("hasMore").getAsBoolean());
        List<String> ids = new ArrayList<>();
        firstPage.getAsJsonArray("messages").forEach(item -> ids.add(
                item.getAsJsonObject().get("id").getAsString()));
        secondPage.getAsJsonArray("messages").forEach(item -> ids.add(
                item.getAsJsonObject().get("id").getAsString()));
        List<String> sorted = ids.stream().sorted().toList();
        assertEquals(sorted, ids); // fixed test clock exercises UUID tie-breaking
        assertNotEquals(ids.get(0), ids.get(2));
        assertThrows(IllegalArgumentException.class, () -> messaging.listMessages(requester, order, -1, 4));
        assertThrows(IllegalArgumentException.class, () -> messaging.listMessages(requester, order, 0, 5));
    }

    @Test
    void freshMessagesAreRejectedForEveryTerminalState() throws Exception {
        UUID completed = order(requester, runner, "ACCEPTED");
        UUID cancelled = order(requester, runner, "ACCEPTED");
        UUID expired = order(requester, null, "EXPIRED");
        try (Connection connection = database.openConnection(); PreparedStatement statement = connection
                .prepareStatement("UPDATE orders SET status=?, actual_cost_minor=? WHERE id=?")) {
            statement.setString(1, "COMPLETED");
            statement.setLong(2, 100);
            statement.setString(3, completed.toString());
            statement.executeUpdate();

            statement.setString(1, "CANCELLED");
            statement.setNull(2, java.sql.Types.BIGINT);
            statement.setString(3, cancelled.toString());
            statement.executeUpdate();
        }

        for (UUID terminalOrder : List.of(completed, cancelled, expired)) {
            JsonObject payload = payload(terminalOrder, "Pesan baru ditolak.");
            MessagingService.SendOutcome outcome = messaging.send(requester, UUID.randomUUID(),
                    bytes(payload), terminalOrder, "Pesan baru ditolak.");
            assertEquals(ProtocolErrorCode.INVALID_TRANSITION, outcome.errorCode());
        }
        assertEquals(0, rowCount("messages"));
    }

    @Test
    void maximumMessagePageWithC0EscapesFitsJsonFrameLimit() throws Exception {
        String worstCaseText = "\u0001".repeat(2_000);
        for (int index = 0; index < 4; index++) {
            messaging.send(requester, UUID.randomUUID(), bytes(payload(order, worstCaseText)),
                    order, worstCaseText);
        }

        JsonObject page = messaging.listMessages(requester, order, 0, 4).payload();
        ProtocolEnvelope response = ProtocolEnvelope.success(
                "00000000-0000-0000-0000-000000000000", "MESSAGE_LIST", page);
        byte[] serialized = response.toJsonBytes();
        assertEquals(4, page.getAsJsonArray("messages").size());
        assertTrue(serialized.length <= FrameCodec.MAX_JSON_PAYLOAD_BYTES,
                "Maximum four-message response must remain within the JSON frame cap");
        assertTrue(serialized.length > 48_000, "Test must exercise near worst-case C0 escaping");
    }

    @Test
    void notificationsCombineAuthorizedHistoryMessagesAndReceiptWithoutPrivateOrderFields() throws Exception {
        messaging.send(requester, UUID.randomUUID(), bytes(payload(order, "Halo runner")), order, "Halo runner");
        insertReceipt(order, runner);
        insertStatusHistory(order, requester, "RUNNER_ACCEPTED", 1);
        insertStatusHistory(order, runner, "BUDGET_PROPOSED", 2);
        insertStatusHistory(order, requester, "BUDGET_APPROVED", 3);
        insertBudgetRequest(order, runner, "APPROVED", NOW + 3, NOW + 4);
        insertBudgetRequest(order, runner, "PENDING", NOW + 5, null);

        JsonObject result = messaging.listNotifications(requester, 0, 10).payload();
        assertEquals(6, result.get("totalItems").getAsInt());
        assertEquals(6, result.getAsJsonArray("notifications").size());
        List<String> kinds = new ArrayList<>();
        result.getAsJsonArray("notifications").forEach(item -> {
            JsonObject notification = item.getAsJsonObject();
            kinds.add(notification.get("kind").getAsString());
            assertFalse(notification.has("privateDeliveryAddress"));
            assertFalse(notification.has("details"));
            assertFalse(notification.has("notes"));
            assertTrue(notification.has("summary"));
        });
        assertEquals(3, kinds.stream().filter("BUDGET"::equals).count());
        assertEquals(1, kinds.stream().filter("ORDER_STATUS"::equals).count());
        assertEquals(3, rowCount("order_status_history"));
        assertTrue(kinds.containsAll(List.of("ORDER_STATUS", "MESSAGE", "RECEIPT", "BUDGET")));
        assertTrue(result.getAsJsonArray("notifications").asList().stream()
                .map(item -> item.getAsJsonObject())
                .filter(item -> item.get("kind").getAsString().equals("BUDGET"))
                .anyMatch(item -> item.get("summary").getAsString().equals("Anggaran baru disetujui.")));

        JsonObject outsiderResult = messaging.listNotifications(outsider, 0, 10).payload();
        assertEquals(0, outsiderResult.get("totalItems").getAsInt());
        assertEquals(0, outsiderResult.getAsJsonArray("notifications").size());
    }

    @Test
    void notificationReadStateIsPrivatePerAccountAndIdempotent() throws Exception {
        messaging.send(requester, UUID.randomUUID(), bytes(payload(order, "Pesan untuk notifikasi")),
                order, "Pesan untuk notifikasi");

        JsonObject requesterInitial = messaging.listNotifications(requester, 0, 10).payload();
        JsonObject messageNotification = requesterInitial.getAsJsonArray("notifications").asList().stream()
                .map(item -> item.getAsJsonObject())
                .filter(item -> item.get("kind").getAsString().equals("MESSAGE"))
                .findFirst().orElseThrow();
        String notificationId = messageNotification.get("id").getAsString();
        assertTrue(messageNotification.get("read").getAsBoolean(), "the sender has already seen their own message");

        messaging.markNotificationRead(requester, notificationId);
        messaging.markNotificationRead(requester, notificationId);

        JsonObject requesterAfter = messaging.listNotifications(requester, 0, 10).payload();
        JsonObject requesterMessageAfter = requesterAfter.getAsJsonArray("notifications").asList().stream()
                .map(item -> item.getAsJsonObject())
                .filter(item -> item.get("id").getAsString().equals(notificationId))
                .findFirst().orElseThrow();
        assertTrue(requesterMessageAfter.get("read").getAsBoolean());
        assertEquals(1, rowCountForUser("notification_reads", requester));

        JsonObject runnerBefore = messaging.listNotifications(runner, 0, 10).payload();
        JsonObject runnerMessage = runnerBefore.getAsJsonArray("notifications").asList().stream()
                .map(item -> item.getAsJsonObject())
                .filter(item -> item.get("id").getAsString().equals(notificationId))
                .findFirst().orElseThrow();
        assertFalse(runnerMessage.get("read").getAsBoolean(),
                "read state must be scoped to the authenticated account");

        MessagingService.MessagingException denied = assertThrows(MessagingService.MessagingException.class,
                () -> messaging.markNotificationRead(outsider, notificationId));
        assertEquals(ProtocolErrorCode.NOT_FOUND, denied.code());
        assertEquals(1, rowCount("notification_reads"));
    }

    @Test
    void invalidTextNeverEntersIdempotencyOrMessageTables() throws Exception {
        String[] invalid = {"", "   ", "\u0000", "bad\ud800text", "x".repeat(2_001)};
        for (String text : invalid) {
            JsonObject payload = payload(order, text);
            assertThrows(IllegalArgumentException.class,
                    () -> messaging.send(requester, UUID.randomUUID(), bytes(payload), order, text));
        }
        assertEquals(0, rowCount("messages"));
        assertEquals(0, rowCount("processed_operations"));
    }

    private UUID user(String username, String displayName) throws Exception {
        UUID id = UUID.randomUUID();
        try (Connection connection = database.openConnection(); PreparedStatement statement = connection
                .prepareStatement("""
                        INSERT INTO users(id, username_norm, display_name, password_hash, created_at_ms, updated_at_ms)
                        VALUES (?, ?, ?, ?, ?, ?)
                        """)) {
            statement.setString(1, id.toString());
            statement.setString(2, username);
            statement.setString(3, displayName);
            statement.setString(4, PASSWORD_HASH);
            statement.setLong(5, NOW);
            statement.setLong(6, NOW);
            statement.executeUpdate();
        }
        return id;
    }

    private UUID order(UUID requesterId, UUID runnerId, String status) throws Exception {
        UUID id = UUID.randomUUID();
        try (Connection connection = database.openConnection(); PreparedStatement statement = connection
                .prepareStatement("""
                        INSERT INTO orders(id, public_code, requester_id, runner_id, title, details,
                            purchase_location, private_delivery_address, notes, budget_minor, fee_minor,
                            actual_cost_minor, status, deadline_ms, version, created_at_ms, updated_at_ms, accepted_at_ms)
                        VALUES (?, ?, ?, ?, ?, '', ?, ?, '', 50_000, 0, NULL, ?, ?, 1, ?, ?, ?)
                        """)) {
            statement.setString(1, id.toString());
            statement.setString(2, "NY-" + id.toString().replace("-", "").substring(0, 26));
            statement.setString(3, requesterId.toString());
            statement.setString(4, runnerId == null ? null : runnerId.toString());
            statement.setString(5, "Jus jeruk sekitar kampus");
            statement.setString(6, "Kantin fakultas");
            statement.setString(7, "Alamat khusus sintetis");
            statement.setString(8, status);
            statement.setLong(9, NOW + 60_000);
            statement.setLong(10, NOW);
            statement.setLong(11, NOW);
            if (runnerId == null) {
                statement.setNull(12, java.sql.Types.BIGINT);
            } else {
                statement.setLong(12, NOW);
            }
            statement.executeUpdate();
        }
        return id;
    }

    private void insertReceipt(UUID orderId, UUID uploaderId) throws Exception {
        try (Connection connection = database.openConnection(); PreparedStatement statement = connection
                .prepareStatement("""
                        INSERT INTO attachments(id, order_id, uploader_id, content_type, size_bytes,
                            sha256, content, created_at_ms)
                        VALUES (?, ?, ?, 'image/png', 1, ?, X'00', ?)
                        """)) {
            statement.setString(1, UUID.randomUUID().toString());
            statement.setString(2, orderId.toString());
            statement.setString(3, uploaderId.toString());
            statement.setString(4, "a".repeat(64));
            statement.setLong(5, NOW + 2);
            statement.executeUpdate();
        }
    }

    private void insertStatusHistory(UUID orderId, UUID actorId, String reason, int version) throws Exception {
        try (Connection connection = database.openConnection(); PreparedStatement statement = connection
                .prepareStatement("""
                        INSERT INTO order_status_history(id, order_id, actor_id, from_status, to_status,
                            reason, occurred_at_ms, resulting_version)
                        VALUES (?, ?, ?, 'OPEN', 'ACCEPTED', ?, ?, ?)
                        """)) {
            statement.setString(1, UUID.randomUUID().toString());
            statement.setString(2, orderId.toString());
            statement.setString(3, actorId.toString());
            statement.setString(4, reason);
            statement.setLong(5, NOW + 1);
            statement.setInt(6, version);
            statement.executeUpdate();
        }
    }

    private void insertBudgetRequest(UUID orderId, UUID proposerId, String state,
            long createdAt, Long decisionAt) throws Exception {
        try (Connection connection = database.openConnection(); PreparedStatement statement = connection
                .prepareStatement("""
                        INSERT INTO budget_requests(id, order_id, proposer_id, proposed_budget_minor, state,
                            created_at_ms, decision_at_ms, order_version, version)
                        VALUES (?, ?, ?, 55000, ?, ?, ?, 1, 1)
                        """)) {
            statement.setString(1, UUID.randomUUID().toString());
            statement.setString(2, orderId.toString());
            statement.setString(3, proposerId.toString());
            statement.setString(4, state);
            statement.setLong(5, createdAt);
            if (decisionAt == null) {
                statement.setNull(6, java.sql.Types.BIGINT);
            } else {
                statement.setLong(6, decisionAt);
            }
            statement.executeUpdate();
        }
    }

    private int rowCount(String table) throws Exception {
        try (Connection connection = database.openConnection(); Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            assertTrue(result.next());
            return result.getInt(1);
        }
    }

    private int rowCountForUser(String table, UUID userId) throws Exception {
        try (Connection connection = database.openConnection(); PreparedStatement statement = connection
                .prepareStatement("SELECT COUNT(*) FROM " + table + " WHERE user_id = ?")) {
            statement.setString(1, userId.toString());
            try (ResultSet result = statement.executeQuery()) {
                assertTrue(result.next());
                return result.getInt(1);
            }
        }
    }

    private static JsonObject payload(UUID orderId, String text) {
        JsonObject payload = new JsonObject();
        payload.addProperty("orderId", orderId.toString());
        payload.addProperty("text", text);
        return payload;
    }

    private static byte[] bytes(JsonObject payload) {
        return GSON.toJson(payload).getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }
}
