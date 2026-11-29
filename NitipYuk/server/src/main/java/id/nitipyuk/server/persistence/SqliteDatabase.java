package id.nitipyuk.server.persistence;

import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;

/** Opens short-lived local SQLite connections and applies versioned schema migrations at startup. */
public final class SqliteDatabase {
    static final int BUSY_TIMEOUT_MILLIS = 5_000;

    private final Path path;
    private final String jdbcUrl;
    private final ConnectionConfigurer connectionConfigurer;
    private final ReentrantLock writerLock = new ReentrantLock(true);
    private final ThreadLocal<Boolean> writeActive = ThreadLocal.withInitial(() -> false);

    public SqliteDatabase(Path path) throws SQLException {
        this(path, connection -> { });
    }

    SqliteDatabase(Path path, ConnectionConfigurer connectionConfigurer) throws SQLException {
        this.path = Objects.requireNonNull(path, "path").toAbsolutePath().normalize();
        if (this.path.toString().isBlank()) {
            throw new IllegalArgumentException("Database path is required");
        }
        this.connectionConfigurer = Objects.requireNonNull(connectionConfigurer, "connectionConfigurer");
        jdbcUrl = "jdbc:sqlite:" + this.path;
        initializeSchema();
    }

    public Path path() {
        return path;
    }

    /** Returns a configured connection; callers must close it promptly and never retain it across I/O. */
    public Connection openConnection() throws SQLException {
        Connection connection = DriverManager.getConnection(jdbcUrl);
        try {
            try (Statement statement = connection.createStatement()) {
                statement.execute("PRAGMA foreign_keys = ON");
                statement.execute("PRAGMA busy_timeout = " + BUSY_TIMEOUT_MILLIS);
            }
            connectionConfigurer.configure(connection);
            return connection;
        } catch (SQLException exception) {
            try {
                connection.close();
            } catch (SQLException closeFailure) {
                exception.addSuppressed(closeFailure);
            }
            throw exception;
        }
    }

    public int currentSchemaVersion() throws SQLException {
        try (Connection connection = openConnection();
                PreparedStatement statement = connection.prepareStatement(
                        "SELECT version FROM schema_version WHERE singleton = 1");
                ResultSet result = statement.executeQuery()) {
            if (!result.next()) {
                throw new SQLException("Database schema version row is missing");
            }
            return result.getInt(1);
        }
    }

    ReentrantLock writerLock() {
        return writerLock;
    }

    boolean isWriteActiveOnCurrentThread() {
        return writeActive.get();
    }

    void setWriteActiveOnCurrentThread(boolean value) {
        if (value) {
            writeActive.set(true);
        } else {
            writeActive.remove();
        }
    }

    @FunctionalInterface
    interface ConnectionConfigurer {
        void configure(Connection connection) throws SQLException;
    }

    private void initializeSchema() throws SQLException {
        try (Connection connection = openConnection()) {
            connection.setAutoCommit(false);
            try {
                SchemaMigrator.migrate(connection);
                connection.commit();
            } catch (SQLException | RuntimeException | Error exception) {
                rollback(connection, exception);
                throw exception;
            }
        }
    }

    private static void rollback(Connection connection, Throwable originalFailure) {
        try {
            connection.rollback();
        } catch (SQLException rollbackFailure) {
            originalFailure.addSuppressed(rollbackFailure);
        }
    }
}
