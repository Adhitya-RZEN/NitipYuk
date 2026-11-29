package id.nitipyuk.server.network;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.time.Duration;
import java.util.Objects;

/** Bounded socket and timeout policy for one local NitipYuk server. */
public record TcpServerConfig(
        InetAddress bindAddress,
        int port,
        int maxSessions,
        Duration idleReadTimeout,
        Duration maxFrameDuration,
        Duration maxWriteDuration,
        int maxOutboundMessages,
        long maxOutboundBytes) {

    public static final int ABSOLUTE_MAX_SESSIONS = 16;

    public TcpServerConfig {
        Objects.requireNonNull(bindAddress, "bindAddress");
        Objects.requireNonNull(idleReadTimeout, "idleReadTimeout");
        Objects.requireNonNull(maxFrameDuration, "maxFrameDuration");
        Objects.requireNonNull(maxWriteDuration, "maxWriteDuration");
        if (port < 0 || port > 65535) {
            throw new IllegalArgumentException("Port must be 0..65535");
        }
        if (maxSessions < 1 || maxSessions > ABSOLUTE_MAX_SESSIONS) {
            throw new IllegalArgumentException("Session limit must be 1..16");
        }
        requirePositive(idleReadTimeout, "idleReadTimeout");
        requirePositive(maxFrameDuration, "maxFrameDuration");
        requirePositive(maxWriteDuration, "maxWriteDuration");
        checkedMillis(idleReadTimeout, "idleReadTimeout");
        checkedMillis(maxFrameDuration, "maxFrameDuration");
        checkedMillis(maxWriteDuration, "maxWriteDuration");
        if (maxOutboundMessages < 1 || maxOutboundMessages > 1024
                || maxOutboundBytes < 1 || maxOutboundBytes > 64L * 1024 * 1024) {
            throw new IllegalArgumentException("Outbound queue bounds must be within safe limits");
        }
        if (!bindAddress.isLoopbackAddress() && !bindAddress.isSiteLocalAddress()
                && !bindAddress.isLinkLocalAddress() && !isUniqueLocalIpv6(bindAddress)) {
            throw new IllegalArgumentException("Bind address must be loopback or a private/local address");
        }
    }

    public static TcpServerConfig defaults() {
        try {
            return new TcpServerConfig(InetAddress.getByName("127.0.0.1"), 5050, ABSOLUTE_MAX_SESSIONS,
                    Duration.ofSeconds(30), Duration.ofSeconds(5), Duration.ofSeconds(5), 64, 8L * 1024 * 1024);
        } catch (UnknownHostException impossible) {
            throw new IllegalStateException("IPv4 loopback is unavailable", impossible);
        }
    }

    static int millis(Duration duration, String name) {
        return checkedMillis(duration, name);
    }

    private static void requirePositive(Duration duration, String name) {
        if (duration.isZero() || duration.isNegative()) {
            throw new IllegalArgumentException(name + " must be positive");
        }
    }

    private static boolean isUniqueLocalIpv6(InetAddress address) {
        byte[] bytes = address.getAddress();
        return bytes.length == 16 && (bytes[0] & 0xff & 0xfe) == 0xfc;
    }

    private static int checkedMillis(Duration duration, String name) {
        try {
            long millis = duration.toMillis();
            if (millis < 1 || millis > Integer.MAX_VALUE) {
                throw new IllegalArgumentException(name + " must be between 1 ms and Integer.MAX_VALUE ms");
            }
            return (int) millis;
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException(name + " is too large", exception);
        }
    }
}
