package id.nitipyuk.server.persistence;

import id.nitipyuk.server.security.PasswordHash;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class IdempotencyStoreTest {
    private static final PasswordHash TEST_HASH = PasswordHash.fromEncoded(
            "pbkdf2-sha256$600000$AAAAAAAAAAAAAAAAAAAAAA$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA");

    @TempDir
    Path temporaryDirectory;

    private SqliteDatabase database;
    private WriteCoordinator writes;
    private IdempotencyStore operations;
    private UUID actorId;
    private UUID runnerId;
    private UUID orderId;

    @BeforeEach
    void setUp() throws Exception {
        database = new SqliteDatabase(temporaryDirectory.resolve("idempotency.sqlite"));
        writes = new WriteCoordinator(database);
        operations = new IdempotencyStore(writes);
        actorId = UUID.randomUUID();
        runnerId = UUID.randomUUID();
        orderId = UUID.randomUUID();
        UserAccountRepository users = new UserAccountRepository(database, writes);
        users.create(actorId, "test.actor", "Test Actor", TEST_HASH, Instant.now());
        users.create(runnerId, "test.runner", "Test Runner", TEST_HASH, Instant.now());
        writes.write(connection -> {
            insertOpenOrder(connection, orderId, actorId);
            return null;
        });
    }

    @Test
    void atomicallyStoresAndReplaysSafeResultAfterDatabaseReopen() throws Exception {
        UUID operationId = UUID.randomUUID();
        OperationIdentity identity = OperationIdentity.forCanonicalPayload(
                actorId, operationId, "ORDER_ACCEPT",
                "{ \"orderId\": \"synthetic\", \"expectedVersion\": 1.0 }".getBytes(StandardCharsets.UTF_8));
        OperationIdentity canonicalRetry = OperationIdentity.forCanonicalPayload(
                actorId, operationId, "ORDER_ACCEPT",
                "{\"expectedVersion\":1,\"orderId\":\"synthetic\"}".getBytes(StandardCharsets.UTF_8));
        byte[] expected = "{\"orderVersion\":2}".getBytes(StandardCharsets.UTF_8);

        IdempotencyResult first = operations.execute(identity, connection -> {
            acceptOrder(connection);
            return expected;
        });
        IdempotencyResult replay = operations.execute(canonicalRetry, connection -> {
            throw new AssertionError("replayed operation must not run its effect again");
        });

        assertFalse(first.replayed());
        assertTrue(replay.replayed());
        assertArrayEquals(expected, replay.resultJson());
        assertEquals("ACCEPTED", orderStatus());
        assertEquals(1, countRows("order_status_history"));
        assertEquals(1, countRows("processed_operations"));

        SqliteDatabase reopened = new SqliteDatabase(database.path());
        IdempotencyStore restartedOperations = new IdempotencyStore(new WriteCoordinator(reopened));
        IdempotencyResult restartReplay = restartedOperations.execute(canonicalRetry, connection -> {
            throw new AssertionError("persisted result must replay after database reopen");
        });
        assertTrue(restartReplay.replayed());
        assertArrayEquals(expected, restartReplay.resultJson());
    }

    @Test
    void rejectsReuseWithDifferentPayloadAndRollsBackEffectAndOutcomeTogether() throws Exception {
        UUID operationId = UUID.randomUUID();
        OperationIdentity original = OperationIdentity.forCanonicalPayload(
                actorId, operationId, "PROFILE_UPDATE", "{\"displayName\":\"A\"}".getBytes(StandardCharsets.UTF_8));
        operations.execute(original, connection -> "{\"ok\":true}".getBytes(StandardCharsets.UTF_8));

        OperationIdentity collision = OperationIdentity.forCanonicalPayload(
                actorId, operationId, "PROFILE_UPDATE", "{\"displayName\":\"B\"}".getBytes(StandardCharsets.UTF_8));
        assertThrows(IdempotencyConflictException.class,
                () -> operations.execute(collision, connection -> "{\"ok\":true}".getBytes(StandardCharsets.UTF_8)));

        OperationIdentity failing = OperationIdentity.forCanonicalPayload(
                actorId, UUID.randomUUID(), "ORDER_ACCEPT", "{\"orderId\":\"synthetic-failure\"}".getBytes(StandardCharsets.UTF_8));
        assertThrows(SQLException.class, () -> operations.execute(failing, connection -> {
            acceptOrder(connection);
            throw new SQLException("synthetic failure before commit");
        }));

        assertEquals(1, countRows("processed_operations"));
        assertEquals("OPEN", orderStatus());
        assertEquals(0, countRows("order_status_history"));
    }

    @Test
    void serializesConcurrentRetriesSoTheEffectRunsOnce() throws Exception {
        OperationIdentity identity = OperationIdentity.forCanonicalPayload(
                actorId, UUID.randomUUID(), "ORDER_ACCEPT", "{\"orderId\":\"concurrent\"}".getBytes(StandardCharsets.UTF_8));
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);

        try (var executor = Executors.newFixedThreadPool(2)) {
            Future<IdempotencyResult> first = executor.submit(() -> runConcurrentAttempt(identity, ready, start));
            Future<IdempotencyResult> second = executor.submit(() -> runConcurrentAttempt(identity, ready, start));
            boolean bothReady = ready.await(5, TimeUnit.SECONDS);
            start.countDown();
            assertTrue(bothReady, "both concurrent attempts should be ready before release");

            IdempotencyResult firstResult = first.get(10, TimeUnit.SECONDS);
            IdempotencyResult secondResult = second.get(10, TimeUnit.SECONDS);
            assertTrue(firstResult.replayed() ^ secondResult.replayed());
        }
        assertEquals("ACCEPTED", orderStatus());
        assertEquals(1, countRows("order_status_history"));
        assertEquals(1, countRows("processed_operations"));
    }

    @Test
    void refusesCredentialsAndAuthenticationActionsInOperationFingerprints() {
        assertThrows(IllegalArgumentException.class, () -> OperationIdentity.forCanonicalPayload(
                actorId, UUID.randomUUID(), "LOGIN", "{\"username\":\"synthetic\"}".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> OperationIdentity.forCanonicalPayload(
                actorId, UUID.randomUUID(), "PROFILE_UPDATE",
                "{\"newPassword\":\"synthetic-secret\"}".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> OperationIdentity.forCanonicalPayload(
                actorId, UUID.randomUUID(), "PROFILE_UPDATE",
                "{\"password_hash\":\"synthetic-hash\"}".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> OperationIdentity.forCanonicalPayload(
                actorId, UUID.randomUUID(), "PROFILE_UPDATE",
                "{\"passphrase\":\"synthetic-secret\"}".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> OperationIdentity.forCanonicalPayload(
                actorId, UUID.randomUUID(), "PROFILE_UPDATE",
                "{\"sessionToken\":\"synthetic-token\"}".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> OperationIdentity.forCanonicalPayload(
                actorId, UUID.randomUUID(), "PROFILE_UPDATE",
                "{\"authToken\":\"synthetic-token\"}".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void rollsBackMutationWhenResultContainsAStoredCredentialField() throws SQLException {
        OperationIdentity identity = OperationIdentity.forCanonicalPayload(
                actorId, UUID.randomUUID(), "ORDER_ACCEPT", "{\"orderId\":\"synthetic\"}".getBytes(StandardCharsets.UTF_8));

        assertThrows(SQLException.class, () -> operations.execute(identity, connection -> {
            acceptOrder(connection);
            return "{\"sessionToken\":\"synthetic-token\"}".getBytes(StandardCharsets.UTF_8);
        }));

        assertEquals("OPEN", orderStatus());
        assertEquals(0, countRows("order_status_history"));
        assertEquals(0, countRows("processed_operations"));
    }

    private IdempotencyResult runConcurrentAttempt(
            OperationIdentity identity, CountDownLatch ready, CountDownLatch start) throws Exception {
        ready.countDown();
        start.await();
        return operations.execute(identity, connection -> {
            acceptOrder(connection);
            return "{\"ok\":true}".getBytes(StandardCharsets.UTF_8);
        });
    }

    private void acceptOrder(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                UPDATE orders SET runner_id = ?, status = 'ACCEPTED', version = 2,
                    updated_at_ms = 2, accepted_at_ms = 2
                WHERE id = ? AND status = 'OPEN' AND runner_id IS NULL AND requester_id <> ? AND version = 1
                """)) {
            statement.setString(1, runnerId.toString());
            statement.setString(2, orderId.toString());
            statement.setString(3, runnerId.toString());
            if (statement.executeUpdate() != 1) {
                throw new SQLException("Synthetic acceptance lost its conditional update");
            }
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO order_status_history(id, order_id, actor_id, from_status, to_status, reason, occurred_at_ms)
                VALUES (?, ?, ?, 'OPEN', 'ACCEPTED', '', 2)
                """)) {
            statement.setString(1, UUID.randomUUID().toString());
            statement.setString(2, orderId.toString());
            statement.setString(3, runnerId.toString());
            statement.executeUpdate();
        }
    }

    private String orderStatus() throws SQLException {
        try (Connection connection = database.openConnection();
                PreparedStatement statement = connection.prepareStatement("SELECT status FROM orders WHERE id = ?")) {
            statement.setString(1, orderId.toString());
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new SQLException("Synthetic order disappeared");
                }
                return result.getString(1);
            }
        }
    }

    private static void insertOpenOrder(Connection connection, UUID id, UUID requesterId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO orders(id, public_code, requester_id, runner_id, title, details, purchase_location,
                    private_delivery_address, notes, budget_minor, fee_minor, actual_cost_minor, status, deadline_ms,
                    version, created_at_ms, updated_at_ms, accepted_at_ms)
                VALUES (?, ?, ?, NULL, 'Synthetic item', '', 'Synthetic shop', 'Synthetic address', '',
                    1000, 0, NULL, 'OPEN', 9999999999999, 1, 1, 1, NULL)
                """)) {
            statement.setString(1, id.toString());
            statement.setString(2, "NY-" + id.toString().substring(0, 8));
            statement.setString(3, requesterId.toString());
            statement.executeUpdate();
        }
    }

    private int countRows(String table) throws SQLException {
        try (Connection connection = database.openConnection();
                Statement statement = connection.createStatement();
                ResultSet rows = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            return rows.getInt(1);
        }
    }
}
