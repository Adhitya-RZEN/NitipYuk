package id.nitipyuk.client.discovery;

import id.nitipyuk.shared.discovery.DiscoveryProtocol;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UdpDiscoveryClientTest {
    private static final InetAddress LOOPBACK = ipv4Loopback();

    @Test
    void discoversPrivateLoopbackCandidateWithoutAuthenticating() throws Exception {
        try (DatagramSocket peer = peer(); ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<?> responder = executor.submit(() -> respondOnce(peer, nonce ->
                    DiscoveryProtocol.encodeResponse(nonce, 6200)));
            List<ServerCandidate> candidates = UdpDiscoveryClient.discoverAt(
                    LOOPBACK, peer.getLocalPort(), Duration.ofMillis(800));
            responder.get();
            assertEquals(List.of(new ServerCandidate(LOOPBACK, 6200)), candidates);
        }
    }

    @Test
    void discardsWrongNonceAndMalformedResponses() throws Exception {
        assertEquals(List.of(), discoverWithResponse(nonce ->
                DiscoveryProtocol.encodeResponse(DiscoveryProtocol.newNonce(), 5050)));
        assertEquals(List.of(), discoverWithResponse(nonce -> new byte[] {'{', '}'}));
    }

    @Test
    void completesOnTimeoutAndDeduplicatesRepeatedCandidates() throws Exception {
        try (DatagramSocket silent = peer()) {
            assertTrue(UdpDiscoveryClient.discoverAt(LOOPBACK, silent.getLocalPort(), Duration.ofMillis(100)).isEmpty());
        }

        try (DatagramSocket first = peer(); DatagramSocket second = peer();
                ExecutorService executor = Executors.newFixedThreadPool(2)) {
            Future<?> firstReply = executor.submit(() -> respondOnce(first,
                    nonce -> DiscoveryProtocol.encodeResponse(nonce, 7001)));
            Future<?> secondReply = executor.submit(() -> respondOnce(second,
                    nonce -> DiscoveryProtocol.encodeResponse(nonce, 7001)));
            List<ServerCandidate> candidates = UdpDiscoveryClient.discoverTargets(List.of(
                    new InetSocketAddress(LOOPBACK, first.getLocalPort()),
                    new InetSocketAddress(LOOPBACK, second.getLocalPort())), Duration.ofMillis(700));
            firstReply.get();
            secondReply.get();
            assertEquals(1, candidates.size());
            assertEquals(new ServerCandidate(LOOPBACK, 7001), candidates.getFirst());
        }
    }

    @Test
    void ignoresUniqueCandidatesAfterTheResultBoundIsReached() throws Exception {
        int replyCount = UdpDiscoveryClient.MAX_CANDIDATES + 1;
        try (DatagramSocket peer = peer(); ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<?> responder = executor.submit(() -> {
                byte[] buffer = new byte[DiscoveryProtocol.MAX_DATAGRAM_BYTES + 1];
                try {
                    for (int index = 0; index < replyCount; index++) {
                        DatagramPacket request = new DatagramPacket(buffer, buffer.length);
                        peer.setSoTimeout(1500);
                        peer.receive(request);
                        byte[] bytes = new byte[request.getLength()];
                        System.arraycopy(request.getData(), request.getOffset(), bytes, 0, request.getLength());
                        String nonce = DiscoveryProtocol.decodeRequest(bytes).nonce();
                        byte[] response = DiscoveryProtocol.encodeResponse(nonce, 20_000 + index);
                        peer.send(new DatagramPacket(response, response.length,
                                request.getAddress(), request.getPort()));
                    }
                } catch (Exception exception) {
                    throw new RuntimeException(exception);
                }
            });
            InetSocketAddress destination = new InetSocketAddress(LOOPBACK, peer.getLocalPort());
            List<ServerCandidate> candidates = UdpDiscoveryClient.discoverTargets(
                    java.util.Collections.nCopies(replyCount, destination), Duration.ofMillis(1500));
            responder.get();
            assertEquals(UdpDiscoveryClient.MAX_CANDIDATES, candidates.size());
        }
    }

    @Test
    void rejectsPublicTargetsAndUnboundedTimeouts() throws Exception {
        var publicAddress = InetAddress.getByName("8.8.8.8");
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> UdpDiscoveryClient.discoverAt(publicAddress, 5051, Duration.ofSeconds(1)));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> UdpDiscoveryClient.discoverTargets(List.of(), Duration.ZERO));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> UdpDiscoveryClient.discoverTargets(List.of(), Duration.ofSeconds(11)));
    }

    private static List<ServerCandidate> discoverWithResponse(java.util.function.Function<String, byte[]> response)
            throws Exception {
        try (DatagramSocket peer = peer(); ExecutorService executor = Executors.newSingleThreadExecutor()) {
            Future<?> responder = executor.submit(() -> respondOnce(peer, response));
            List<ServerCandidate> candidates = UdpDiscoveryClient.discoverAt(
                    LOOPBACK, peer.getLocalPort(), Duration.ofMillis(150));
            responder.get();
            return candidates;
        }
    }

    private static void respondOnce(DatagramSocket socket,
            java.util.function.Function<String, byte[]> responseFactory) {
        try {
            byte[] buffer = new byte[DiscoveryProtocol.MAX_DATAGRAM_BYTES + 1];
            DatagramPacket request = new DatagramPacket(buffer, buffer.length);
            socket.setSoTimeout(1000);
            socket.receive(request);
            byte[] requestBytes = new byte[request.getLength()];
            System.arraycopy(request.getData(), request.getOffset(), requestBytes, 0, request.getLength());
            String nonce = DiscoveryProtocol.decodeRequest(requestBytes).nonce();
            byte[] response = responseFactory.apply(nonce);
            socket.send(new DatagramPacket(response, response.length, request.getAddress(), request.getPort()));
        } catch (Exception exception) {
            throw new RuntimeException(exception);
        }
    }

    private static DatagramSocket peer() throws Exception {
        return new DatagramSocket(new InetSocketAddress(LOOPBACK, 0));
    }

    private static InetAddress ipv4Loopback() {
        try {
            return InetAddress.getByName("127.0.0.1");
        } catch (java.net.UnknownHostException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }
}
