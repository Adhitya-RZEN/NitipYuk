package id.nitipyuk.client.network;

import java.time.Duration;
import java.util.Objects;

/** Per-connection client bounds. A client instance represents one logged-out TCP session. */
public record TcpClientConfig(
        Duration connectTimeout,
        Duration handshakeTimeout,
        Duration requestTimeout,
        Duration heartbeatInterval,
        Duration heartbeatFailureThreshold,
        Duration idleReadTimeout,
        Duration maxFrameDuration,
        Duration maxWriteDuration,
        int maxPendingRequests,
        int maxOutboundMessages,
        long maxOutboundBytes) {

    public TcpClientConfig {
        Objects.requireNonNull(connectTimeout, "connectTimeout");
        Objects.requireNonNull(handshakeTimeout, "handshakeTimeout");
        Objects.requireNonNull(requestTimeout, "requestTimeout");
        Objects.requireNonNull(heartbeatInterval, "heartbeatInterval");
        Objects.requireNonNull(heartbeatFailureThreshold, "heartbeatFailureThreshold");
        Objects.requireNonNull(idleReadTimeout, "idleReadTimeout");
        Objects.requireNonNull(maxFrameDuration, "maxFrameDuration");
        Objects.requireNonNull(maxWriteDuration, "maxWriteDuration");
        validate(connectTimeout, "connectTimeout");
        validate(handshakeTimeout, "handshakeTimeout");
        validate(requestTimeout, "requestTimeout");
        validate(heartbeatInterval, "heartbeatInterval");
        validate(heartbeatFailureThreshold, "heartbeatFailureThreshold");
        if (heartbeatFailureThreshold.compareTo(heartbeatInterval) <= 0) {
            throw new IllegalArgumentException("Heartbeat failure threshold must exceed its interval");
        }
        validate(idleReadTimeout, "idleReadTimeout");
        validate(maxFrameDuration, "maxFrameDuration");
        validate(maxWriteDuration, "maxWriteDuration");
        if (maxPendingRequests < 1 || maxPendingRequests > 1024) {
            throw new IllegalArgumentException("Pending request limit must be 1..1024");
        }
        if (maxOutboundMessages < 1 || maxOutboundMessages > 1024
                || maxOutboundBytes < 1 || maxOutboundBytes > 64L * 1024 * 1024) {
            throw new IllegalArgumentException("Outbound queue bounds must be within safe limits");
        }
    }

    public static TcpClientConfig defaults() {
        return new TcpClientConfig(Duration.ofSeconds(5), Duration.ofSeconds(5), Duration.ofSeconds(10),
                Duration.ofSeconds(15), Duration.ofSeconds(45), Duration.ofSeconds(60),
                Duration.ofSeconds(5), Duration.ofSeconds(5),
                64, 64, 2L * 1024 * 1024);
    }

    static int millis(Duration duration, String name) {
        try {
            long value = duration.toMillis();
            if (value < 1 || value > Integer.MAX_VALUE) {
                throw new IllegalArgumentException(name + " must be between 1 ms and Integer.MAX_VALUE ms");
            }
            return (int) value;
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException(name + " is too large", exception);
        }
    }

    private static void validate(Duration duration, String name) {
        if (duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
        millis(duration, name);
    }
}
