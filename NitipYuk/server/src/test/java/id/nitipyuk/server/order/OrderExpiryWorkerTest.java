package id.nitipyuk.server.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import id.nitipyuk.server.persistence.IdempotencyStore;
import id.nitipyuk.server.persistence.SqliteDatabase;
import id.nitipyuk.server.persistence.UserAccountRepository;
import id.nitipyuk.server.persistence.WriteCoordinator;
import id.nitipyuk.server.security.PasswordHash;
import id.nitipyuk.server.security.PasswordHasher;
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
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(30)
class OrderExpiryWorkerTest {
    private static final long FIXED_NOW = 1_800_000_000_000L;
    private static final int DUE_ORDER_COUNT = 450;

    @TempDir
    Path temporaryDirectory;

    @Test
    void drainsMultipleExpiryBatchesAndTerminatesItsWorkerOnClose() throws Exception {
        Clock clock = Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneId.of("UTC"));
        SqliteDatabase database = new SqliteDatabase(temporaryDirectory.resolve("expiry-worker.sqlite"));
        WriteCoordinator writes = new WriteCoordinator(database);
        UserAccountRepository accounts = new UserAccountRepository(database, writes);
        PasswordHash passwordHash = new PasswordHasher().hash("synthetic-expiry-worker-password".toCharArray());
        UUID requesterId = UUID.randomUUID();
        accounts.create(requesterId, "expiry.worker", "Synthetic Expiry Worker",
                passwordHash, clock.instant());

        List<UUID> orderIds = seedDueOrders(database, writes, requesterId);
        OrderService orders = new OrderService(database, writes, new IdempotencyStore(writes, clock), clock);
        OrderExpiryWorker worker = new OrderExpiryWorker(orders);
        try {
            worker.start();
            await(() -> count(database,
                    "SELECT COUNT(*) FROM orders WHERE status = 'EXPIRED'") == DUE_ORDER_COUNT,
                    Duration.ofSeconds(10));

            assertEquals(DUE_ORDER_COUNT, orderIds.size());
            assertEquals(0, count(database, "SELECT COUNT(*) FROM orders WHERE status = 'OPEN'"));
            assertEquals(DUE_ORDER_COUNT, count(database, "SELECT COUNT(*) FROM orders"));
            assertEquals(DUE_ORDER_COUNT * 2L, count(database, "SELECT COUNT(*) FROM order_status_history"));
            assertEveryOrderHasOneDurableExpiry(orderIds, requesterId, database);
            assertEquals(1, liveWorkerThreads(), "expiry is drained by one bounded worker thread");
        } finally {
            worker.close();
        }

        worker.close();
        await(() -> liveWorkerThreads() == 0, Duration.ofSeconds(3));
        assertFalse(hasLiveWorkerThread(), "close must leave no expiry worker thread behind");
    }

    @Test
    void closeInterruptsExpiryWaitingForWriteLockAndPreventsPostCloseMutation() throws Exception {
        Clock clock = Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneId.of("UTC"));
        SqliteDatabase database = new SqliteDatabase(temporaryDirectory.resolve("expiry-worker-cancel.sqlite"));
        WriteCoordinator writes = new WriteCoordinator(database);
        UserAccountRepository accounts = new UserAccountRepository(database, writes);
        PasswordHash passwordHash = new PasswordHasher().hash("synthetic-expiry-worker-password".toCharArray());
        UUID requesterId = UUID.randomUUID();
        accounts.create(requesterId, "expiry.cancel", "Synthetic Expiry Cancel",
                passwordHash, clock.instant());
        seedDueOrders(database, writes, requesterId);

        CountDownLatch writerHoldingLock = new CountDownLatch(1);
        CountDownLatch releaseWriter = new CountDownLatch(1);
        ExecutorService writer = Executors.newSingleThreadExecutor();
        OrderExpiryWorker worker = new OrderExpiryWorker(
                new OrderService(database, writes, new IdempotencyStore(writes, clock), clock));
        try {
            var heldWrite = writer.submit(() -> writes.write(connection -> {
                writerHoldingLock.countDown();
                try {
                    releaseWriter.await();
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                    throw new SQLException("test writer was interrupted", interrupted);
                }
                return null;
            }));
            assertTrue(writerHoldingLock.await(2, TimeUnit.SECONDS), "test writer should own the database lock");

            worker.start();
            await(OrderExpiryWorkerTest::expiryWorkerIsWaitingOnWriterLock, Duration.ofSeconds(3));
            worker.close();
            assertFalse(hasLiveWorkerThread(), "close must cancel the scheduled writer-lock wait");

            releaseWriter.countDown();
            heldWrite.get(2, TimeUnit.SECONDS);
            assertEquals(DUE_ORDER_COUNT, count(database, "SELECT COUNT(*) FROM orders WHERE status = 'OPEN'"),
                    "a cancelled maintenance worker must not start its write after shutdown");
            assertEquals(0, count(database,
                    "SELECT COUNT(*) FROM order_status_history WHERE to_status = 'EXPIRED'"));
            assertEquals(DUE_ORDER_COUNT, count(database, "SELECT COUNT(*) FROM order_status_history"));
        } finally {
            releaseWriter.countDown();
            worker.close();
            writer.shutdownNow();
            assertTrue(writer.awaitTermination(3, TimeUnit.SECONDS));
        }
    }

    @Test
    void closeDuringActiveJdbcWriteReturnsBoundedlyAndLeavesWorkerAndDatabaseConsistent() throws Exception {
        Clock clock = Clock.fixed(Instant.ofEpochMilli(FIXED_NOW), ZoneId.of("UTC"));
        SqliteDatabase database = new SqliteDatabase(temporaryDirectory.resolve("expiry-worker-active-jdbc.sqlite"));
        WriteCoordinator writes = new WriteCoordinator(database);
        UserAccountRepository accounts = new UserAccountRepository(database, writes);
        PasswordHash passwordHash = new PasswordHasher().hash("synthetic-expiry-active-jdbc-password".toCharArray());
        UUID requesterId = UUID.randomUUID();
        accounts.create(requesterId, "expiry.active.jdbc", "Synthetic Active JDBC",
                passwordHash, clock.instant());
        List<UUID> orderIds = seedDueOrders(database, writes, requesterId);

        OrderExpiryWorker worker = new OrderExpiryWorker(
                new OrderService(database, writes, new IdempotencyStore(writes, clock), clock));
        try (Connection blocker = database.openConnection()) {
            blocker.setAutoCommit(false);
            try (PreparedStatement statement = blocker.prepareStatement("UPDATE orders SET notes = ? WHERE id = ?")) {
                statement.setString(1, "Synthetic lock held for shutdown test");
                statement.setString(2, orderIds.getFirst().toString());
                assertEquals(1, statement.executeUpdate(), "the second connection should hold SQLite's writer lock");
            }

            worker.start();
            await(OrderExpiryWorkerTest::expiryWorkerIsExecutingJdbcWrite, Duration.ofSeconds(4));
            long closeStarted = System.nanoTime();
            worker.close();
            long closeMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - closeStarted);
            assertTrue(closeMillis < 3_000,
                    "close has a bounded wait even while the scheduled task is inside a SQLite JDBC write");

            blocker.rollback();
            await(() -> !hasLiveWorkerThread(), Duration.ofSeconds(4));
        } finally {
            worker.close();
        }

        int expired = count(database, "SELECT COUNT(*) FROM orders WHERE status = 'EXPIRED'");
        int open = count(database, "SELECT COUNT(*) FROM orders WHERE status = 'OPEN'");
        assertTrue(expired == 0 || expired == 200,
                "shutdown may cancel the active batch or let that one atomic batch finish, but cannot partially expire it");
        assertEquals(DUE_ORDER_COUNT, open + expired);
        assertEquals(DUE_ORDER_COUNT + expired, count(database, "SELECT COUNT(*) FROM order_status_history"));
        assertEquals(0, count(database, """
                SELECT COUNT(*) FROM orders o
                WHERE (o.status = 'OPEN' AND (o.version <> 1 OR
                        (SELECT COUNT(*) FROM order_status_history h WHERE h.order_id = o.id) <> 1))
                   OR (o.status = 'EXPIRED' AND (o.version <> 2 OR
                        (SELECT COUNT(*) FROM order_status_history h WHERE h.order_id = o.id) <> 2))
                   OR o.status NOT IN ('OPEN', 'EXPIRED')
                """));
        assertFalse(hasLiveWorkerThread(), "the active JDBC task must terminate after the bounded SQLite wait releases");
    }

    private static List<UUID> seedDueOrders(SqliteDatabase database, WriteCoordinator writes, UUID requesterId)
            throws SQLException {
        List<UUID> ids = new ArrayList<>(DUE_ORDER_COUNT);
        writes.write(connection -> {
            try (PreparedStatement order = connection.prepareStatement("""
                    INSERT INTO orders(id, public_code, requester_id, title, details, purchase_location,
                        private_delivery_address, notes, budget_minor, fee_minor, status, deadline_ms,
                        version, created_at_ms, updated_at_ms)
                    VALUES (?, ?, ?, ?, '', ?, 'Synthetic campus address', '', 10000, 100,
                        'OPEN', ?, 1, ?, ?)
                    """);
                    PreparedStatement history = connection.prepareStatement("""
                    INSERT INTO order_status_history(id, order_id, actor_id, from_status, to_status,
                        reason, occurred_at_ms, resulting_version)
                    VALUES (?, ?, ?, NULL, 'OPEN', '', ?, 1)
                    """)) {
                for (int index = 0; index < DUE_ORDER_COUNT; index++) {
                    UUID orderId = UUID.randomUUID();
                    long createdAt = FIXED_NOW - 10_000 + index;
                    ids.add(orderId);
                    order.setString(1, orderId.toString());
                    order.setString(2, "NY-" + orderId.toString().replace("-", "").substring(0, 26));
                    order.setString(3, requesterId.toString());
                    order.setString(4, "Synthetic overdue order " + index);
                    order.setString(5, "Synthetic campus location");
                    order.setLong(6, FIXED_NOW - 1);
                    order.setLong(7, createdAt);
                    order.setLong(8, createdAt);
                    order.addBatch();

                    history.setString(1, UUID.randomUUID().toString());
                    history.setString(2, orderId.toString());
                    history.setString(3, requesterId.toString());
                    history.setLong(4, createdAt);
                    history.addBatch();
                }
                order.executeBatch();
                history.executeBatch();
            }
            return null;
        });
        return List.copyOf(ids);
    }

    private static void assertEveryOrderHasOneDurableExpiry(
            List<UUID> expectedIds, UUID requesterId, SqliteDatabase database) throws SQLException {
        try (Connection connection = database.openConnection(); Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery("""
                        SELECT o.id, o.status, o.version, COUNT(h.id) AS history_count,
                               SUM(CASE WHEN h.resulting_version = 1 AND h.actor_id = o.requester_id
                                        AND h.from_status IS NULL AND h.to_status = 'OPEN'
                                        THEN 1 ELSE 0 END) AS initial_history_count,
                               SUM(CASE WHEN h.resulting_version = 2 AND h.actor_id IS NULL
                                        AND h.from_status = 'OPEN' AND h.to_status = 'EXPIRED'
                                        THEN 1 ELSE 0 END) AS expiry_history_count
                        FROM orders o JOIN order_status_history h ON h.order_id = o.id
                        GROUP BY o.id ORDER BY o.id
                        """)) {
            int seen = 0;
            while (result.next()) {
                UUID id = UUID.fromString(result.getString("id"));
                assertTrue(expectedIds.contains(id));
                assertEquals("EXPIRED", result.getString("status"));
                assertEquals(2, result.getLong("version"));
                assertEquals(2, result.getInt("history_count"));
                assertEquals(1, result.getInt("initial_history_count"));
                assertEquals(1, result.getInt("expiry_history_count"));
                assertEquals(requesterId.toString(), singleText(connection,
                        "SELECT requester_id FROM orders WHERE id = '" + id + "'"));
                seen++;
            }
            assertEquals(expectedIds.size(), seen, "every seeded order must have exactly one expiry row");
        }
    }

    private static int count(SqliteDatabase database, String sql) throws SQLException {
        try (Connection connection = database.openConnection(); Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery(sql)) {
            assertTrue(result.next());
            return result.getInt(1);
        }
    }

    private static String singleText(Connection connection, String sql) throws SQLException {
        try (Statement statement = connection.createStatement(); ResultSet result = statement.executeQuery(sql)) {
            if (!result.next()) {
                throw new SQLException("Expected a test row");
            }
            return result.getString(1);
        }
    }

    private static void await(Condition condition, Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.isTrue()) {
                return;
            }
            Thread.yield();
        }
        assertTrue(condition.isTrue(), "condition was not observed before deadline");
    }

    private static int liveWorkerThreads() {
        return (int) Thread.getAllStackTraces().keySet().stream()
                .filter(thread -> thread.isAlive() && thread.getName().equals("nitipyuk-order-expiry"))
                .count();
    }

    private static boolean hasLiveWorkerThread() {
        return Thread.getAllStackTraces().keySet().stream()
                .anyMatch(thread -> thread.isAlive() && thread.getName().equals("nitipyuk-order-expiry"));
    }

    private static boolean expiryWorkerIsWaitingOnWriterLock() {
        return Thread.getAllStackTraces().entrySet().stream()
                .filter(entry -> entry.getKey().isAlive()
                        && entry.getKey().getName().equals("nitipyuk-order-expiry"))
                .flatMap(entry -> java.util.Arrays.stream(entry.getValue()))
                .anyMatch(frame -> frame.getMethodName().equals("acquireInterruptibly")
                        || frame.getMethodName().equals("lockInterruptibly"));
    }

    private static boolean expiryWorkerIsExecutingJdbcWrite() {
        return Thread.getAllStackTraces().entrySet().stream()
                .filter(entry -> entry.getKey().isAlive()
                        && entry.getKey().getName().equals("nitipyuk-order-expiry"))
                .flatMap(entry -> java.util.Arrays.stream(entry.getValue()))
                .anyMatch(frame -> frame.getClassName().startsWith("org.sqlite.")
                        && (frame.getMethodName().equals("executeUpdate")
                                || frame.getMethodName().equals("executeLargeUpdate")));
    }

    @FunctionalInterface
    private interface Condition {
        boolean isTrue() throws Exception;
    }
}
