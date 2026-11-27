package id.nitipyuk.server.persistence;

import java.util.Objects;

/**
 * Result of an operation attempt. JSON is only the committed action result payload, never a RESPONSE
 * envelope; networking wraps it with the current requestId for each request attempt.
 */
public record IdempotencyResult(boolean replayed, byte[] resultJson) {
    public IdempotencyResult {
        resultJson = Objects.requireNonNull(resultJson, "resultJson").clone();
    }

    @Override
    public byte[] resultJson() {
        return resultJson.clone();
    }
}
