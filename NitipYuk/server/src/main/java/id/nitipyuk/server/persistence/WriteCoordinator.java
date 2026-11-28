package id.nitipyuk.server.persistence;

import java.sql.Connection;
import java.sql.SQLException;
import java.util.Objects;
import java.util.concurrent.locks.ReentrantLock;

/** Serializes short SQLite write transactions. The callback must do SQL only: no network I/O or hashing. */
public final class WriteCoordinator {
    private final SqliteDatabase database;

    public WriteCoordinator(SqliteDatabase database) {
        this.database = Objects.requireNonNull(database, "database");
    }

    public <T> T write(SqlWork<T> work) throws SQLException {
        requireTopLevelWork(work);
        ReentrantLock lock = database.writerLock();
        lock.lock();
        return writeLocked(lock, work);
    }

    /** Acquires the writer lock interruptibly for cancellable background maintenance work. */
    public <T> T writeInterruptibly(SqlWork<T> work) throws SQLException, InterruptedException {
        requireTopLevelWork(work);
        ReentrantLock lock = database.writerLock();
        lock.lockInterruptibly();
        if (Thread.currentThread().isInterrupted()) {
            lock.unlock();
            throw new InterruptedException("Interrupted before the write transaction started");
        }
        return writeLocked(lock, work);
    }

    private void requireTopLevelWork(SqlWork<?> work) {
        Objects.requireNonNull(work, "work");
        if (database.isWriteActiveOnCurrentThread()) {
            throw new IllegalStateException("Nested write transaction; pass the current connection instead");
        }
    }

    private <T> T writeLocked(ReentrantLock lock, SqlWork<T> work) throws SQLException {
        database.setWriteActiveOnCurrentThread(true);
        try (Connection connection = database.openConnection()) {
            connection.setAutoCommit(false);
            try {
                T result = work.execute(connection);
                connection.commit();
                return result;
            } catch (SQLException | RuntimeException | Error exception) {
                rollback(connection, exception);
                throw exception;
            }
        } finally {
            database.setWriteActiveOnCurrentThread(false);
            lock.unlock();
        }
    }

    SqliteDatabase database() {
        return database;
    }

    private static void rollback(Connection connection, Throwable originalFailure) {
        try {
            connection.rollback();
        } catch (SQLException rollbackFailure) {
            originalFailure.addSuppressed(rollbackFailure);
        }
    }

    @FunctionalInterface
    public interface SqlWork<T> {
        T execute(Connection connection) throws SQLException;
    }
}
