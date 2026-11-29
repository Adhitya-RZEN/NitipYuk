package id.nitipyuk.server.persistence;

import id.nitipyuk.server.security.PasswordHash;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteDatabaseTest {
    private static final PasswordHash TEST_HASH = PasswordHash.fromEncoded(
            "pbkdf2-sha256$600000$AAAAAAAAAAAAAAAAAAAAAA$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA");

    @TempDir
    Path temporaryDirectory;

    @Test
    void appliesMigrationsAndPersistsAccountsAcrossDatabaseReopen() throws Exception {
        Path path = temporaryDirectory.resolve("nitipyuk-test.sqlite");
        SqliteDatabase firstOpen = new SqliteDatabase(path);
        WriteCoordinator firstWrites = new WriteCoordinator(firstOpen);
        UserAccountRepository firstAccounts = new UserAccountRepository(firstOpen, firstWrites);
        UUID accountId = UUID.randomUUID();

        firstAccounts.create(accountId, "  Nitip.YUK ", "  Nitip Yuk User ", TEST_HASH, Instant.parse("2026-01-01T00:00:00Z"));

        SqliteDatabase reopened = new SqliteDatabase(path);
        UserAccountRepository reopenedAccounts = new UserAccountRepository(reopened, new WriteCoordinator(reopened));
        assertEquals(5, reopened.currentSchemaVersion());
        assertEquals(TEST_HASH.encoded(), reopenedAccounts.findPasswordHash("NITIP.YUK").orElseThrow().encoded());
        assertEquals("nitip.yuk", reopenedAccounts.findById(accountId).orElseThrow().normalizedUsername());
    }

    @Test
    void migratesVersionThreeAccountsWithoutChangingTheirIdentityOrPassword() throws Exception {
        Path path = temporaryDirectory.resolve("legacy-v3.sqlite");
        UUID accountId = UUID.randomUUID();
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + path);
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE schema_version (singleton INTEGER PRIMARY KEY CHECK(singleton=1), "
                    + "version INTEGER NOT NULL CHECK(version >= 0)) STRICT");
            statement.execute("INSERT INTO schema_version(singleton, version) VALUES(1, 3)");
            statement.execute("CREATE TABLE users (id TEXT PRIMARY KEY NOT NULL, username_norm TEXT NOT NULL UNIQUE, "
                    + "display_name TEXT NOT NULL, password_hash TEXT NOT NULL, created_at_ms INTEGER NOT NULL, "
                    + "updated_at_ms INTEGER NOT NULL) STRICT");
        }
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + path);
                PreparedStatement statement = connection.prepareStatement(
                        "INSERT INTO users(id, username_norm, display_name, password_hash, created_at_ms, updated_at_ms) "
                                + "VALUES (?, ?, ?, ?, ?, ?)")) {
            statement.setString(1, accountId.toString());
            statement.setString(2, "legacy.user");
            statement.setString(3, "Legacy User");
            statement.setString(4, TEST_HASH.encoded());
            statement.setLong(5, 10);
            statement.setLong(6, 20);
            statement.executeUpdate();
        }

        SqliteDatabase migrated = new SqliteDatabase(path);
        UserAccountRepository.LoginAccount account = new UserAccountRepository(migrated,
                new WriteCoordinator(migrated)).findForLogin("legacy.user").orElseThrow();
        assertEquals(5, migrated.currentSchemaVersion());
        assertEquals(accountId, account.user().id());
        assertEquals("Legacy User", account.user().displayName());
        assertEquals(TEST_HASH.encoded(), account.passwordHash().encoded());
        assertEquals(null, account.user().university());
        assertEquals(null, account.user().entryYear());
    }

    @Test
    void rollsBackSchemaVersionWhenInitialMigrationFails() throws Exception {
        Path path = temporaryDirectory.resolve("migration-rollback.sqlite");
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + path);
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE orders (existing_schema_marker TEXT)");
        }

        assertThrows(SQLException.class, () -> new SqliteDatabase(path));

        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + path);
                PreparedStatement statement = connection.prepareStatement(
                        "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' "
                                + "AND name IN ('schema_version', 'users')");
                ResultSet result = statement.executeQuery()) {
            assertTrue(result.next());
            assertEquals(0, result.getInt(1), "Version row and prior V1 tables must roll back with failed DDL");
        }
    }

    @Test
    void enforcesDatabaseUniquenessAndRejectsForeignKeyViolations() throws Exception {
        SqliteDatabase database = new SqliteDatabase(temporaryDirectory.resolve("constraints.sqlite"));
        WriteCoordinator writes = new WriteCoordinator(database);
        UserAccountRepository accounts = new UserAccountRepository(database, writes);
        UUID ownerId = UUID.randomUUID();
        UUID runnerId = UUID.randomUUID();
        accounts.create(ownerId, "same.name", "First", TEST_HASH, Instant.now());
        accounts.create(runnerId, "second.name", "Second", TEST_HASH, Instant.now());

        assertThrows(SQLException.class,
                () -> accounts.create(UUID.randomUUID(), " SAME.NAME ", "Second", TEST_HASH, Instant.now()));
        accounts.create(UUID.randomUUID(), "ＮＩＴＩＰ．ＹＵＫ", "Unicode Synthetic", TEST_HASH, Instant.now());
        assertThrows(SQLException.class,
                () -> accounts.create(UUID.randomUUID(), "nitip.yuk", "ASCII Synthetic", TEST_HASH, Instant.now()));
        UUID orderId = UUID.randomUUID();
        writes.write(connection -> {
            insertOrder(connection, orderId, ownerId, null, 1_000, 0, null, "OPEN");
            return null;
        });
        assertThrows(SQLException.class, () -> writes.write(connection -> {
            insertOrder(connection, UUID.randomUUID(), ownerId, ownerId, 1_000, 0, null, "ACCEPTED");
            return null;
        }));
        assertThrows(SQLException.class, () -> writes.write(connection -> {
            insertOrder(connection, UUID.randomUUID(), ownerId, runnerId, -1, 0, null, "ACCEPTED");
            return null;
        }));
        assertThrows(SQLException.class, () -> writes.write(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO order_status_history(id, order_id, actor_id, from_status, to_status, reason, occurred_at_ms)
                    VALUES (?, ?, ?, ?, ?, ?, ?)
                    """)) {
                statement.setString(1, UUID.randomUUID().toString());
                statement.setString(2, UUID.randomUUID().toString());
                statement.setString(3, ownerId.toString());
                statement.setString(4, null);
                statement.setString(5, "OPEN");
                statement.setString(6, "");
                statement.setLong(7, 1);
                statement.executeUpdate();
            }
            return null;
        }));
        assertThrows(SQLException.class, () -> {
            try (Connection connection = database.openConnection();
                    PreparedStatement statement = connection.prepareStatement(
                            "INSERT INTO processed_operations(actor_id, operation_id, action, payload_sha256, response_json, created_at_ms) "
                                    + "VALUES (?, ?, ?, ?, ?, ?)")) {
                statement.setString(1, UUID.randomUUID().toString());
                statement.setString(2, UUID.randomUUID().toString());
                statement.setString(3, "PROFILE_UPDATE");
                statement.setString(4, "a".repeat(64));
                statement.setBytes(5, "{}".getBytes(java.nio.charset.StandardCharsets.UTF_8));
                statement.setLong(6, 1);
                statement.executeUpdate();
            }
        });
    }

    @Test
    void transactionCoordinatorCommitsAndRollsBackAtomically() throws Exception {
        SqliteDatabase database = new SqliteDatabase(temporaryDirectory.resolve("transactions.sqlite"));
        WriteCoordinator writes = new WriteCoordinator(database);
        UUID rolledBackId = UUID.randomUUID();

        assertThrows(SQLException.class, () -> writes.write(connection -> {
            insertSyntheticAccount(connection, rolledBackId);
            throw new SQLException("synthetic forced rollback");
        }));
        assertTrue(new UserAccountRepository(database, writes).findById(rolledBackId).isEmpty());

        UUID committedId = UUID.randomUUID();
        writes.write(connection -> {
            insertSyntheticAccount(connection, committedId);
            return null;
        });
        assertTrue(new UserAccountRepository(database, writes).findById(committedId).isPresent());
    }

    @Test
    void transactionCoordinatorRejectsNestedWriterCallbacks() throws Exception {
        SqliteDatabase database = new SqliteDatabase(temporaryDirectory.resolve("nested-write.sqlite"));
        WriteCoordinator writes = new WriteCoordinator(database);

        assertThrows(IllegalStateException.class,
                () -> writes.write(connection -> writes.write(nested -> null)));
    }

    private static void insertSyntheticAccount(Connection connection, UUID id) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "INSERT INTO users(id, username_norm, display_name, password_hash, created_at_ms, updated_at_ms) "
                        + "VALUES (?, ?, ?, ?, ?, ?)")) {
            statement.setString(1, id.toString());
            statement.setString(2, "synthetic." + id.toString().substring(0, 8));
            statement.setString(3, "Synthetic Account");
            statement.setString(4, TEST_HASH.encoded());
            statement.setLong(5, 1);
            statement.setLong(6, 1);
            statement.executeUpdate();
        }
    }

    private static void insertOrder(
            Connection connection, UUID id, UUID requesterId, UUID runnerId,
            long budget, long fee, Long actualCost, String status) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO orders(id, public_code, requester_id, runner_id, title, details, purchase_location,
                    private_delivery_address, notes, budget_minor, fee_minor, actual_cost_minor, status, deadline_ms,
                    version, created_at_ms, updated_at_ms, accepted_at_ms)
                VALUES (?, ?, ?, ?, 'Synthetic item', '', 'Synthetic shop', 'Synthetic address', '', ?, ?, ?, ?, 9999999999999, 1, 1, 1, NULL)
                """)) {
            statement.setString(1, id.toString());
            statement.setString(2, "NY-" + id.toString().substring(0, 8));
            statement.setString(3, requesterId.toString());
            statement.setString(4, runnerId == null ? null : runnerId.toString());
            statement.setLong(5, budget);
            statement.setLong(6, fee);
            if (actualCost == null) {
                statement.setNull(7, java.sql.Types.BIGINT);
            } else {
                statement.setLong(7, actualCost);
            }
            statement.setString(8, status);
            statement.executeUpdate();
        }
    }
}
