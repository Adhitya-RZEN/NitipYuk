package id.nitipyuk.server.discovery;

import id.nitipyuk.shared.discovery.DiscoveryProtocol;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.SocketTimeoutException;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class UdpDiscoveryServerTest {
    private static final InetAddress LOOPBACK = ipv4Loopback();

    @Test
    void respondsWithMatchingNonceAndConfiguredTcpPortOverLoopback() throws Exception {
        try (UdpDiscoveryServer server = startServer(6102);
                DatagramSocket client = new DatagramSocket()) {
            String nonce = DiscoveryProtocol.newNonce();
            byte[] request = DiscoveryProtocol.encodeRequest(nonce);
            client.setSoTimeout(1000);
            client.send(new DatagramPacket(request, request.length,
                    new InetSocketAddress(LOOPBACK, server.localPort())));
            byte[] buffer = new byte[DiscoveryProtocol.MAX_DATAGRAM_BYTES + 1];
            DatagramPacket response = new DatagramPacket(buffer, buffer.length);
            client.receive(response);
            byte[] received = new byte[response.getLength()];
            System.arraycopy(response.getData(), response.getOffset(), received, 0, response.getLength());
            assertEquals(new DiscoveryProtocol.Response(nonce, 6102), DiscoveryProtocol.decodeResponse(received));
            assertTrue(received.length <= request.length * 2);
            assertEquals(LOOPBACK, response.getAddress());
        }
    }

    @Test
    void rejectsMalformedAndOversizedRequestsWithoutStoppingListener() throws Exception {
        try (UdpDiscoveryServer server = startServer(5050);
                DatagramSocket client = new DatagramSocket()) {
            client.setSoTimeout(250);
            byte[] malformed = "{\"type\":\"DISCOVER\"}".getBytes(StandardCharsets.UTF_8);
            client.send(new DatagramPacket(malformed, malformed.length,
                    new InetSocketAddress(LOOPBACK, server.localPort())));
            byte[] oversized = new byte[DiscoveryProtocol.MAX_DATAGRAM_BYTES + 1];
            client.send(new DatagramPacket(oversized, oversized.length,
                    new InetSocketAddress(LOOPBACK, server.localPort())));
            assertThrows(SocketTimeoutException.class, () -> receive(client));

            byte[] valid = DiscoveryProtocol.encodeRequest(DiscoveryProtocol.newNonce());
            client.send(new DatagramPacket(valid, valid.length,
                    new InetSocketAddress(LOOPBACK, server.localPort())));
            assertEquals(5050, DiscoveryProtocol.decodeResponse(receive(client)).tcpPort());
        }
    }

    @Test
    void rateLimitsRepeatedRepliesFromTheSameSourceAndStopsCleanly() throws Exception {
        UdpDiscoveryServer server = startServer(5050);
        DatagramSocket client = new DatagramSocket();
        try {
            byte[] request = DiscoveryProtocol.encodeRequest(DiscoveryProtocol.newNonce());
            InetSocketAddress destination = new InetSocketAddress(LOOPBACK, server.localPort());
            client.setSoTimeout(1000);
            client.send(new DatagramPacket(request, request.length, destination));
            receive(client);

            client.setSoTimeout(400);
            client.send(new DatagramPacket(request, request.length, destination));
            assertThrows(SocketTimeoutException.class, () -> receive(client));
        } finally {
            client.close();
            server.close();
        }
        assertTrue(server.awaitStopped(Duration.ofSeconds(1)));
    }

    @Test
    void refusesPublicBindAddressesAndInvalidTcpPorts() throws Exception {
        assertThrows(IllegalArgumentException.class,
                () -> new UdpDiscoveryServer(InetAddress.getByName("8.8.8.8"), 5050));
        assertThrows(IllegalArgumentException.class, () -> new UdpDiscoveryServer(LOOPBACK, 0));
    }

    private static UdpDiscoveryServer startServer(int tcpPort) throws Exception {
        UdpDiscoveryServer server = new UdpDiscoveryServer(LOOPBACK, tcpPort, 0);
        server.start();
        return server;
    }

    private static InetAddress ipv4Loopback() {
        try {
            return InetAddress.getByName("127.0.0.1");
        } catch (java.net.UnknownHostException exception) {
            throw new ExceptionInInitializerError(exception);
        }
    }

    private static byte[] receive(DatagramSocket socket) throws Exception {
        byte[] bytes = new byte[DiscoveryProtocol.MAX_DATAGRAM_BYTES + 1];
        DatagramPacket packet = new DatagramPacket(bytes, bytes.length);
        socket.receive(packet);
        byte[] result = new byte[packet.getLength()];
        System.arraycopy(packet.getData(), packet.getOffset(), result, 0, packet.getLength());
        return result;
    }
}
