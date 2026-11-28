package id.nitipyuk.server.persistence;

import com.google.gson.JsonElement;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;

/** Stores safe operation results in the same SQLite transaction as the SQL mutation. */
public final class IdempotencyStore {
    private static final int MAX_RESULT_BYTES = 64 * 1024;

    private final WriteCoordinator writes;
    private final Clock clock;

    public IdempotencyStore(WriteCoordinator writes) {
        this(writes, Clock.systemUTC());
    }

    public IdempotencyStore(WriteCoordinator writes, Clock clock) {
        this.writes = Objects.requireNonNull(writes, "writes");
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    /**
     * Runs a SQL-only mutation and stores its bounded JSON result atomically. Do not hash passwords,
     * perform network I/O, or store credentials/private file bytes in this callback/result.
     */
    public IdempotencyResult execute(
            OperationIdentity identity, WriteCoordinator.SqlWork<byte[]> sqlEffect) throws SQLException {
        Objects.requireNonNull(identity, "identity");
        Objects.requireNonNull(sqlEffect, "sqlEffect");
        return writes.write(connection -> executeInTransaction(connection, identity, sqlEffect));
    }

    /**
     * Returns one actor-scoped stored result, if present. A missing row is only a point-in-time
     * observation and does not prove that a concurrent operation will not commit later.
     */
    public Optional<byte[]> find(UUID actorId, UUID operationId) throws SQLException {
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(operationId, "operationId");
        try (Connection connection = writes.database().openConnection();
                PreparedStatement statement = connection.prepareStatement("""
                        SELECT response_json FROM processed_operations WHERE actor_id = ? AND operation_id = ?
                        """)) {
            statement.setString(1, actorId.toString());
            statement.setString(2, operationId.toString());
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    return Optional.empty();
                }
                byte[] storedResult = result.getBytes(1);
                validateJsonObject(storedResult);
                return Optional.of(storedResult.clone());
            }
        }
    }

    private IdempotencyResult executeInTransaction(
            Connection connection, OperationIdentity identity, WriteCoordinator.SqlWork<byte[]> sqlEffect)
            throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT action, payload_sha256, response_json
                FROM processed_operations WHERE actor_id = ? AND operation_id = ?
                """)) {
            statement.setString(1, identity.actorId().toString());
            statement.setString(2, identity.operationId().toString());
            try (ResultSet result = statement.executeQuery()) {
                if (result.next()) {
                    if (!identity.action().equals(result.getString("action"))
                            || !identity.payloadSha256().equals(result.getString("payload_sha256"))) {
                        throw new IdempotencyConflictException();
                    }
                    byte[] storedResult = result.getBytes("response_json");
                    validateJsonObject(storedResult);
                    return new IdempotencyResult(true, storedResult);
                }
            }
        }

        byte[] resultJson = Objects.requireNonNull(sqlEffect.execute(connection), "sqlEffect result").clone();
        validateJsonObject(resultJson);
        long createdAtMillis = clock.millis();
        if (createdAtMillis < 0) {
            throw new SQLException("Operation timestamp must not precede the Unix epoch");
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                INSERT INTO processed_operations(actor_id, operation_id, action, payload_sha256, response_json, created_at_ms)
                VALUES (?, ?, ?, ?, ?, ?)
                """)) {
            statement.setString(1, identity.actorId().toString());
            statement.setString(2, identity.operationId().toString());
            statement.setString(3, identity.action());
            statement.setString(4, identity.payloadSha256());
            statement.setBytes(5, resultJson);
            statement.setLong(6, createdAtMillis);
            statement.executeUpdate();
        }
        return new IdempotencyResult(false, resultJson);
    }

    private static void validateJsonObject(byte[] json) throws SQLException {
        if (json == null || json.length < 2 || json.length > MAX_RESULT_BYTES) {
            throw new SQLException("Stored operation result is outside the supported size range");
        }
        final String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(json))
                    .toString();
        } catch (CharacterCodingException exception) {
            throw new SQLException("Operation result is not valid UTF-8", exception);
        }
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setStrictness(Strictness.STRICT);
            JsonElement result = JsonParser.parseReader(reader);
            if (!result.isJsonObject() || reader.peek() != com.google.gson.stream.JsonToken.END_DOCUMENT) {
                throw new SQLException("Operation result must be one JSON object");
            }
            try {
                OperationIdentity.ensureCredentialFree(result);
            } catch (IllegalArgumentException exception) {
                throw new SQLException("Operation result must not contain credentials", exception);
            }
        } catch (IOException | RuntimeException exception) {
            throw new SQLException("Operation result is invalid JSON", exception);
        }
    }
}
