package id.nitipyuk.server.persistence;

import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.List;

final class SchemaMigrator {
    private static final List<Migration> MIGRATIONS = List.of(new Migration(1, List.of(
            """
            CREATE TABLE users (
                id TEXT PRIMARY KEY NOT NULL CHECK(length(id) = 36),
                username_norm TEXT NOT NULL UNIQUE CHECK(length(username_norm) BETWEEN 3 AND 32),
                display_name TEXT NOT NULL CHECK(length(display_name) BETWEEN 1 AND 80),
                password_hash TEXT NOT NULL
                    CHECK(length(password_hash) BETWEEN 80 AND 256)
                    CHECK(substr(password_hash, 1, 14) = 'pbkdf2-sha256$'),
                created_at_ms INTEGER NOT NULL CHECK(created_at_ms >= 0),
                updated_at_ms INTEGER NOT NULL CHECK(updated_at_ms >= created_at_ms)
            ) STRICT
            """,
            """
            CREATE TABLE orders (
                id TEXT PRIMARY KEY NOT NULL CHECK(length(id) = 36),
                public_code TEXT NOT NULL UNIQUE CHECK(length(public_code) BETWEEN 1 AND 32),
                requester_id TEXT NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
                runner_id TEXT REFERENCES users(id) ON DELETE RESTRICT,
                title TEXT NOT NULL CHECK(length(trim(title)) BETWEEN 1 AND 120),
                details TEXT NOT NULL CHECK(length(details) <= 2000),
                purchase_location TEXT NOT NULL CHECK(length(trim(purchase_location)) BETWEEN 1 AND 160),
                private_delivery_address TEXT NOT NULL CHECK(length(trim(private_delivery_address)) BETWEEN 1 AND 500),
                notes TEXT NOT NULL DEFAULT '' CHECK(length(notes) <= 1000),
                budget_minor INTEGER NOT NULL CHECK(budget_minor > 0),
                fee_minor INTEGER NOT NULL CHECK(fee_minor >= 0),
                actual_cost_minor INTEGER CHECK(actual_cost_minor IS NULL OR actual_cost_minor BETWEEN 0 AND budget_minor),
                status TEXT NOT NULL CHECK(status IN (
                    'OPEN', 'ACCEPTED', 'PURCHASING', 'DELIVERING', 'DELIVERED', 'COMPLETED', 'CANCELLED', 'EXPIRED')),
                deadline_ms INTEGER NOT NULL CHECK(deadline_ms > 0),
                version INTEGER NOT NULL CHECK(version >= 1),
                created_at_ms INTEGER NOT NULL CHECK(created_at_ms >= 0),
                updated_at_ms INTEGER NOT NULL CHECK(updated_at_ms >= created_at_ms),
                accepted_at_ms INTEGER CHECK(accepted_at_ms IS NULL OR accepted_at_ms >= created_at_ms),
                CHECK(requester_id <> runner_id),
                CHECK(status <> 'OPEN' OR runner_id IS NULL),
                CHECK(status <> 'EXPIRED' OR runner_id IS NULL),
                CHECK(status NOT IN ('ACCEPTED', 'PURCHASING', 'DELIVERING', 'DELIVERED', 'COMPLETED') OR runner_id IS NOT NULL),
                CHECK(status NOT IN ('DELIVERING', 'DELIVERED', 'COMPLETED') OR actual_cost_minor IS NOT NULL),
                CHECK(status NOT IN ('OPEN', 'ACCEPTED', 'PURCHASING', 'EXPIRED', 'CANCELLED') OR actual_cost_minor IS NULL)
            ) STRICT
            """,
            """
            CREATE TABLE order_status_history (
                id TEXT PRIMARY KEY NOT NULL CHECK(length(id) = 36),
                order_id TEXT NOT NULL REFERENCES orders(id) ON DELETE RESTRICT,
                actor_id TEXT REFERENCES users(id) ON DELETE SET NULL,
                from_status TEXT CHECK(from_status IS NULL OR from_status IN (
                    'OPEN', 'ACCEPTED', 'PURCHASING', 'DELIVERING', 'DELIVERED', 'COMPLETED', 'CANCELLED', 'EXPIRED')),
                to_status TEXT NOT NULL CHECK(to_status IN (
                    'OPEN', 'ACCEPTED', 'PURCHASING', 'DELIVERING', 'DELIVERED', 'COMPLETED', 'CANCELLED', 'EXPIRED')),
                reason TEXT NOT NULL DEFAULT '' CHECK(length(reason) <= 512),
                occurred_at_ms INTEGER NOT NULL CHECK(occurred_at_ms >= 0)
            ) STRICT
            """,
            """
            CREATE TABLE processed_operations (
                actor_id TEXT NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
                operation_id TEXT NOT NULL CHECK(length(operation_id) = 36),
                action TEXT NOT NULL CHECK(length(action) BETWEEN 1 AND 64 AND action GLOB '[A-Z][A-Z0-9_]*'),
                payload_sha256 TEXT NOT NULL
                    CHECK(length(payload_sha256) = 64 AND payload_sha256 NOT GLOB '*[^0-9a-f]*'),
                response_json BLOB NOT NULL CHECK(typeof(response_json) = 'blob' AND length(response_json) BETWEEN 2 AND 65536),
                created_at_ms INTEGER NOT NULL CHECK(created_at_ms >= 0),
                PRIMARY KEY(actor_id, operation_id)
            ) STRICT
            """,
            "CREATE INDEX orders_status_deadline_idx ON orders(status, deadline_ms)",
            "CREATE INDEX orders_requester_created_idx ON orders(requester_id, created_at_ms DESC)",
            "CREATE INDEX orders_runner_created_idx ON orders(runner_id, created_at_ms DESC)",
            "CREATE INDEX status_history_order_time_idx ON order_status_history(order_id, occurred_at_ms, id)")),
            new Migration(2, List.of(
                    "ALTER TABLE order_status_history ADD COLUMN resulting_version INTEGER NOT NULL DEFAULT 1 CHECK(resulting_version >= 1)",
                    """
                    UPDATE order_status_history AS history SET resulting_version = (
                        SELECT COUNT(*) FROM order_status_history AS prior
                        WHERE prior.order_id = history.order_id
                          AND (prior.occurred_at_ms < history.occurred_at_ms
                               OR (prior.occurred_at_ms = history.occurred_at_ms AND prior.id <= history.id))
                    )
                    """,
                    "CREATE UNIQUE INDEX status_history_order_version_idx ON order_status_history(order_id, resulting_version)")),
            new Migration(3, List.of(
                    """
                    CREATE TABLE messages (
                        id TEXT PRIMARY KEY NOT NULL CHECK(length(id) = 36),
                        order_id TEXT NOT NULL REFERENCES orders(id) ON DELETE RESTRICT,
                        sender_id TEXT NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
                        text TEXT NOT NULL CHECK(length(trim(text)) BETWEEN 1 AND 2000),
                        created_at_ms INTEGER NOT NULL CHECK(created_at_ms >= 0)
                    ) STRICT
                    """,
                    "CREATE INDEX messages_order_created_idx ON messages(order_id, created_at_ms, id)",
                    """
                    CREATE TABLE attachments (
                        id TEXT PRIMARY KEY NOT NULL CHECK(length(id) = 36),
                        order_id TEXT NOT NULL UNIQUE REFERENCES orders(id) ON DELETE RESTRICT,
                        uploader_id TEXT NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
                        content_type TEXT NOT NULL CHECK(content_type IN ('image/jpeg', 'image/png')),
                        size_bytes INTEGER NOT NULL CHECK(size_bytes BETWEEN 1 AND 5242880),
                        sha256 TEXT NOT NULL CHECK(length(sha256) = 64 AND sha256 NOT GLOB '*[^0-9a-f]*'),
                        content BLOB NOT NULL CHECK(typeof(content) = 'blob' AND length(content) = size_bytes),
                        created_at_ms INTEGER NOT NULL CHECK(created_at_ms >= 0)
                    ) STRICT
                    """,
                    "CREATE INDEX attachments_uploader_idx ON attachments(uploader_id, created_at_ms)",
                    """
                    CREATE TABLE budget_requests (
                        id TEXT PRIMARY KEY NOT NULL CHECK(length(id) = 36),
                        order_id TEXT NOT NULL REFERENCES orders(id) ON DELETE RESTRICT,
                        proposer_id TEXT NOT NULL REFERENCES users(id) ON DELETE RESTRICT,
                        proposed_budget_minor INTEGER NOT NULL CHECK(proposed_budget_minor > 0),
                        state TEXT NOT NULL CHECK(state IN ('PENDING', 'APPROVED', 'REJECTED', 'CLEARED')),
                        created_at_ms INTEGER NOT NULL CHECK(created_at_ms >= 0),
                        decision_at_ms INTEGER CHECK(decision_at_ms IS NULL OR decision_at_ms >= created_at_ms),
                        order_version INTEGER NOT NULL CHECK(order_version >= 1),
                        version INTEGER NOT NULL CHECK(version >= 1)
                    ) STRICT
                    """,
                    "CREATE UNIQUE INDEX budget_requests_one_pending_order_idx ON budget_requests(order_id) WHERE state = 'PENDING'",
                    "CREATE INDEX budget_requests_order_created_idx ON budget_requests(order_id, created_at_ms, id)")),
            new Migration(4, List.of(
                    "ALTER TABLE users ADD COLUMN university TEXT CHECK(university IS NULL OR length(trim(university)) BETWEEN 1 AND 120)",
                    "ALTER TABLE users ADD COLUMN faculty TEXT CHECK(faculty IS NULL OR length(trim(faculty)) BETWEEN 1 AND 120)",
                    "ALTER TABLE users ADD COLUMN department TEXT CHECK(department IS NULL OR length(trim(department)) BETWEEN 1 AND 120)",
                    "ALTER TABLE users ADD COLUMN study_program TEXT CHECK(study_program IS NULL OR length(trim(study_program)) BETWEEN 1 AND 120)",
                    "ALTER TABLE users ADD COLUMN entry_year INTEGER CHECK(entry_year IS NULL OR entry_year BETWEEN 1900 AND 2150)",
                    "ALTER TABLE users ADD COLUMN bio TEXT CHECK(bio IS NULL OR length(trim(bio)) BETWEEN 1 AND 280)")),
            new Migration(5, List.of(
                    """
                    CREATE TABLE notification_reads (
                        user_id TEXT NOT NULL REFERENCES users(id) ON DELETE CASCADE,
                        notification_id TEXT NOT NULL CHECK(length(notification_id) BETWEEN 1 AND 45),
                        read_at_ms INTEGER NOT NULL CHECK(read_at_ms >= 0),
                        PRIMARY KEY(user_id, notification_id)
                    ) STRICT
                    """)));

    private SchemaMigrator() {
    }

    static void migrate(Connection connection) throws SQLException {
        try (Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TABLE IF NOT EXISTS schema_version (
                        singleton INTEGER PRIMARY KEY CHECK(singleton = 1),
                        version INTEGER NOT NULL CHECK(version >= 0)
                    ) STRICT
                    """);
            statement.execute("INSERT OR IGNORE INTO schema_version(singleton, version) VALUES (1, 0)");
        }

        int currentVersion = readVersion(connection);
        if (currentVersion > latestVersion()) {
            throw new SQLException("Database schema is newer than this server supports");
        }
        for (Migration migration : MIGRATIONS) {
            if (migration.version() <= currentVersion) {
                continue;
            }
            if (migration.version() != currentVersion + 1) {
                throw new SQLException("Database schema migration sequence is incomplete");
            }
            for (String sql : migration.statements()) {
                try (Statement statement = connection.createStatement()) {
                    statement.execute(sql);
                }
            }
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE schema_version SET version = ? WHERE singleton = 1 AND version = ?")) {
                statement.setInt(1, migration.version());
                statement.setInt(2, currentVersion);
                if (statement.executeUpdate() != 1) {
                    throw new SQLException("Database schema version changed during migration");
                }
            }
            currentVersion = migration.version();
        }
    }

    private static int readVersion(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT version FROM schema_version WHERE singleton = 1");
                ResultSet result = statement.executeQuery()) {
            if (!result.next()) {
                throw new SQLException("Database schema version row is missing");
            }
            return result.getInt(1);
        }
    }

    private static int latestVersion() {
        return MIGRATIONS.getLast().version();
    }

    private record Migration(int version, List<String> statements) {
    }
}
