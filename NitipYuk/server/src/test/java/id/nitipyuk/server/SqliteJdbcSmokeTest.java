package id.nitipyuk.server;

import java.sql.DriverManager;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SqliteJdbcSmokeTest {
    @Test
    void loadsNativeDriverAndQueriesInMemory() throws SQLException {
        try (var connection = DriverManager.getConnection("jdbc:sqlite::memory:");
             var statement = connection.createStatement();
             var result = statement.executeQuery("SELECT 21")) {
            assertTrue(result.next());
            assertEquals(21, result.getInt(1));
        }
    }

    @Test
    void reportsInvalidQueryAsSqlException() throws SQLException {
        try (var connection = DriverManager.getConnection("jdbc:sqlite::memory:");
             var statement = connection.createStatement()) {
            assertThrows(SQLException.class, () -> statement.executeQuery("SELECT FROM"));
        }
    }
}
