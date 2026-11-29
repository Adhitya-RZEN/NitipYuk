package id.nitipyuk.server.persistence;

import java.nio.file.Path;
import java.sql.SQLException;
import java.util.concurrent.CountDownLatch;
import org.sqlite.BusyHandler;

/** Test-only latch for coordinating a caller with an actual SQLite busy-handler wait. */
public final class SqliteDatabaseBusyWaitProbe {
    private SqliteDatabaseBusyWaitProbe() { }

    public static SqliteDatabase open(Path path, CountDownLatch busyWaitStarted) throws SQLException {
        return new SqliteDatabase(path, connection -> {
            BusyHandler.setHandler(connection, new BusyHandler() {
                @Override
                protected int callback(int previousCalls) {
                    busyWaitStarted.countDown();
                    return 10;
                }
            });
        });
    }
}
