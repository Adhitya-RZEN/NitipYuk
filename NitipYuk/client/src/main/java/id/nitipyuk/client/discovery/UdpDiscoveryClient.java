package id.nitipyuk.client.discovery;

import id.nitipyuk.shared.discovery.DiscoveryProtocol;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.SocketException;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Enumeration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/** Blocking UDP discovery helper. Invoke it from a background executor, never the JavaFX thread. */
public final class UdpDiscoveryClient {
    public static final int MAX_CANDIDATES = 32;
    private static final Duration DEFAULT_TIMEOUT = Duration.ofSeconds(2);
    private static final Duration MAX_TIMEOUT = Duration.ofSeconds(10);

    private UdpDiscoveryClient() { }

    /** Sends to broadcast addresses of eligible private IPv4 interfaces and returns untrusted candidates. */
    public static List<ServerCandidate> discover() throws IOException {
        return discover(DEFAULT_TIMEOUT);
    }

    public static List<ServerCandidate> discover(Duration timeout) throws IOException {
        return discoverTargets(privateBroadcastTargets(), timeout);
    }

    /** Loopback/private unicast entry point, also used for deterministic local integration checks. */
    public static List<ServerCandidate> discoverAt(InetAddress target, int udpPort, Duration timeout)
            throws IOException {
        Objects.requireNonNull(target, "target");
        if (!DiscoveryProtocol.isAllowedPrivateAddress(target)) {
            throw new IllegalArgumentException("Discovery target must be loopback or private");
        }
        return discoverTargets(List.of(new InetSocketAddress(target, validPort(udpPort))), timeout);
    }

    /**
     * Sends one nonce to each supplied private/broadcast target, deduplicates endpoint responses, and waits no
     * longer than {@code timeout}. This overload allows callers and tests to provide explicit private targets.
     */
    public static List<ServerCandidate> discoverTargets(
            Collection<InetSocketAddress> targets, Duration timeout) throws IOException {
        Objects.requireNonNull(targets, "targets");
        validateTimeout(timeout);
        if (targets.size() > 64) {
            throw new IllegalArgumentException("Discovery target count exceeds the supported bound");
        }
        if (targets.isEmpty()) {
            return List.of();
        }

        String nonce = DiscoveryProtocol.newNonce();
        byte[] request = DiscoveryProtocol.encodeRequest(nonce);
        Map<String, ServerCandidate> candidates = new LinkedHashMap<>();
        long deadline = System.nanoTime() + timeout.toNanos();
        try (DatagramSocket socket = new DatagramSocket()) {
            socket.setBroadcast(true);
            for (InetSocketAddress target : targets) {
                validateTarget(target);
                socket.send(new DatagramPacket(request, request.length, target));
            }

            byte[] buffer = new byte[DiscoveryProtocol.MAX_DATAGRAM_BYTES + 1];
            while (true) {
                long remainingNanos = deadline - System.nanoTime();
                if (remainingNanos <= 0) {
                    break;
                }
                long remainingMillis = Math.max(1, (remainingNanos + 999_999) / 1_000_000);
                socket.setSoTimeout((int) Math.min(Integer.MAX_VALUE, remainingMillis));
                DatagramPacket reply = new DatagramPacket(buffer, buffer.length);
                try {
                    socket.receive(reply);
                } catch (SocketTimeoutException timeoutException) {
                    break;
                }
                if (reply.getLength() < 2 || reply.getLength() > DiscoveryProtocol.MAX_DATAGRAM_BYTES
                        || !DiscoveryProtocol.isAllowedPrivateAddress(reply.getAddress())) {
                    continue;
                }
                byte[] responseBytes = new byte[reply.getLength()];
                System.arraycopy(reply.getData(), reply.getOffset(), responseBytes, 0, reply.getLength());
                try {
                    DiscoveryProtocol.Response response = DiscoveryProtocol.decodeResponse(responseBytes);
                    if (!nonce.equals(response.nonce())) {
                        continue;
                    }
                    ServerCandidate candidate = new ServerCandidate(reply.getAddress(), response.tcpPort());
                    if (candidates.size() < MAX_CANDIDATES) {
                        candidates.putIfAbsent(candidate.address().getHostAddress() + ':' + candidate.tcpPort(), candidate);
                    }
                } catch (IOException | IllegalArgumentException ignored) {
                    // UDP is untrusted discovery input; malformed candidates are discarded without failing others.
                }
            }
        }
        return List.copyOf(candidates.values());
    }

    private static List<InetSocketAddress> privateBroadcastTargets() throws SocketException {
        List<InetSocketAddress> targets = new ArrayList<>();
        Enumeration<NetworkInterface> interfaces = NetworkInterface.getNetworkInterfaces();
        if (interfaces == null) {
            return List.of();
        }
        while (interfaces.hasMoreElements()) {
            NetworkInterface network = interfaces.nextElement();
            if (!network.isUp() || network.isLoopback() || network.isPointToPoint()) {
                continue;
            }
            var addresses = network.getInterfaceAddresses();
            for (var interfaceAddress : addresses) {
                InetAddress local = interfaceAddress.getAddress();
                InetAddress broadcast = interfaceAddress.getBroadcast();
                if (local instanceof Inet4Address && broadcast != null
                        && DiscoveryProtocol.isEligibleBroadcast(local)
                        && DiscoveryProtocol.isAllowedPrivateAddress(broadcast)) {
                    targets.add(new InetSocketAddress(broadcast, DiscoveryProtocol.DEFAULT_PORT));
                    if (targets.size() >= 64) {
                        return List.copyOf(targets);
                    }
                }
            }
        }
        return List.copyOf(targets);
    }

    private static void validateTarget(InetSocketAddress target) {
        Objects.requireNonNull(target, "target");
        InetAddress address = target.getAddress();
        if (target.isUnresolved() || address == null || address.isMulticastAddress()
                || !DiscoveryProtocol.isAllowedPrivateAddress(address)) {
            throw new IllegalArgumentException("Discovery target must be a numeric loopback/private address");
        }
        validPort(target.getPort());
    }

    private static int validPort(int port) {
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("UDP port must be 1..65535");
        }
        return port;
    }

    private static void validateTimeout(Duration timeout) {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isNegative() || timeout.isZero() || timeout.compareTo(MAX_TIMEOUT) > 0) {
            throw new IllegalArgumentException("Discovery timeout must be greater than zero and at most ten seconds");
        }
    }
}
