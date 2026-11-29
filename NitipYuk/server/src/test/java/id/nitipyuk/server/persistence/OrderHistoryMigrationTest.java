package id.nitipyuk.server.persistence;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.Statement;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class OrderHistoryMigrationTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void v1HistoryBackfillsStableCausalVersionsOnMigration() throws Exception {
        Path path = temporaryDirectory.resolve("schema-v1.sqlite");
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + path);
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE schema_version(singleton INTEGER PRIMARY KEY, version INTEGER NOT NULL)");
            statement.execute("INSERT INTO schema_version(singleton, version) VALUES (1, 1)");
            statement.execute("CREATE TABLE users(id TEXT PRIMARY KEY NOT NULL) STRICT");
            statement.execute("""
                    CREATE TABLE order_status_history(
                        id TEXT PRIMARY KEY, order_id TEXT NOT NULL, actor_id TEXT,
                        from_status TEXT, to_status TEXT NOT NULL, reason TEXT NOT NULL,
                        occurred_at_ms INTEGER NOT NULL)
                    """);
            statement.execute("INSERT INTO order_status_history VALUES ('b', 'order-a', NULL, NULL, 'OPEN', '', 10)");
            statement.execute("INSERT INTO order_status_history VALUES ('a', 'order-a', NULL, 'OPEN', 'OPEN', '', 10)");
            statement.execute("INSERT INTO order_status_history VALUES ('c', 'order-a', NULL, 'OPEN', 'CANCELLED', '', 11)");
            statement.execute("INSERT INTO order_status_history VALUES ('x', 'order-b', NULL, NULL, 'OPEN', '', 10)");
        }

        SqliteDatabase migrated = new SqliteDatabase(path);
        assertEquals(5, migrated.currentSchemaVersion());
        try (Connection connection = migrated.openConnection();
                PreparedStatement statement = connection.prepareStatement(
                        "SELECT id, resulting_version FROM order_status_history ORDER BY order_id, resulting_version");
                ResultSet rows = statement.executeQuery()) {
            assertTrue(rows.next());
            assertEquals("a", rows.getString("id"));
            assertEquals(1, rows.getLong("resulting_version"));
            rows.next();
            assertEquals("b", rows.getString("id"));
            assertEquals(2, rows.getLong("resulting_version"));
            rows.next();
            assertEquals("c", rows.getString("id"));
            assertEquals(3, rows.getLong("resulting_version"));
            rows.next();
            assertEquals("x", rows.getString("id"));
            assertEquals(1, rows.getLong("resulting_version"));
            assertFalse(rows.next());
        }
        try (Connection connection = migrated.openConnection(); Statement statement = connection.createStatement()) {
            assertThrows(java.sql.SQLException.class, () -> statement.execute("""
                    INSERT INTO order_status_history(id, order_id, actor_id, from_status, to_status,
                        reason, occurred_at_ms, resulting_version)
                    VALUES ('duplicate-version', 'order-a', NULL, 'OPEN', 'OPEN', '', 12, 2)
                    """));
        }
    }

    @Test
    void failedV2IndexCreationRollsBackColumnBackfillAndSchemaVersion() throws Exception {
        Path path = temporaryDirectory.resolve("schema-v2-rollback.sqlite");
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + path);
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE schema_version(singleton INTEGER PRIMARY KEY, version INTEGER NOT NULL)");
            statement.execute("INSERT INTO schema_version(singleton, version) VALUES (1, 1)");
            statement.execute("""
                    CREATE TABLE order_status_history(
                        id TEXT PRIMARY KEY, order_id TEXT NOT NULL, actor_id TEXT,
                        from_status TEXT, to_status TEXT NOT NULL, reason TEXT NOT NULL,
                        occurred_at_ms INTEGER NOT NULL)
                    """);
            statement.execute("CREATE INDEX status_history_order_version_idx ON order_status_history(id)");
        }

        assertThrows(java.sql.SQLException.class, () -> new SqliteDatabase(path));
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + path);
                Statement statement = connection.createStatement()) {
            try (ResultSet version = statement.executeQuery("SELECT version FROM schema_version WHERE singleton = 1")) {
                assertTrue(version.next());
                assertEquals(1, version.getInt(1));
            }
            try (ResultSet columns = statement.executeQuery("PRAGMA table_info(order_status_history)")) {
                while (columns.next()) {
                    assertFalse("resulting_version".equals(columns.getString("name")));
                }
            }
        }
    }

    @Test
    void failedV3MigrationRollsBackEarlierTablesAndKeepsVersionTwo() throws Exception {
        Path path = temporaryDirectory.resolve("schema-v2-p1-rollback.sqlite");
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + path);
                Statement statement = connection.createStatement()) {
            statement.execute("CREATE TABLE schema_version(singleton INTEGER PRIMARY KEY, version INTEGER NOT NULL)");
            statement.execute("INSERT INTO schema_version(singleton, version) VALUES (1, 2)");
            statement.execute("CREATE TABLE attachments (preexisting_migration_conflict TEXT)");
        }

        assertThrows(java.sql.SQLException.class, () -> new SqliteDatabase(path));
        try (Connection connection = DriverManager.getConnection("jdbc:sqlite:" + path);
                Statement statement = connection.createStatement()) {
            try (ResultSet version = statement.executeQuery("SELECT version FROM schema_version WHERE singleton = 1")) {
                assertTrue(version.next());
                assertEquals(2, version.getInt(1));
            }
            try (ResultSet messages = statement.executeQuery(
                    "SELECT COUNT(*) FROM sqlite_master WHERE type = 'table' AND name = 'messages'")) {
                assertTrue(messages.next());
                assertEquals(0, messages.getInt(1), "V3 must roll back tables created before the conflict");
            }
        }
    }
}
