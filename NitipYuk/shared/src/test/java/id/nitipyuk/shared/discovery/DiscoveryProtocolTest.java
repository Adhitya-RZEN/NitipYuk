package id.nitipyuk.shared.discovery;

import java.io.IOException;
import java.net.InetAddress;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class DiscoveryProtocolTest {
    private static final String NONCE = "0123456789abcdef0123456789abcdef";

    @Test
    void encodesAndParsesVersionedRequestAndResponse() throws Exception {
        byte[] request = DiscoveryProtocol.encodeRequest(NONCE);
        assertEquals("{\"version\":1,\"type\":\"DISCOVER\",\"nonce\":\"" + NONCE
                + "\",\"service\":\"NitipYuk\"}", new String(request, StandardCharsets.UTF_8));
        assertEquals(new DiscoveryProtocol.Request(NONCE), DiscoveryProtocol.decodeRequest(request));

        byte[] response = DiscoveryProtocol.encodeResponse(NONCE, 5050);
        assertEquals(new DiscoveryProtocol.Response(NONCE, 5050), DiscoveryProtocol.decodeResponse(response));
        assertTrue(response.length <= request.length * 2);
    }

    @Test
    void rejectsMalformedUtf8JsonTrailingDataUnexpectedFieldsAndOversize() throws Exception {
        assertThrows(IOException.class, () -> DiscoveryProtocol.decodeRequest(new byte[] {(byte) 0xc3, 0x28}));
        assertThrows(IOException.class, () -> DiscoveryProtocol.decodeRequest("{oops".getBytes(StandardCharsets.UTF_8)));
        assertThrows(IOException.class, () -> DiscoveryProtocol.decodeRequest(
                (new String(DiscoveryProtocol.encodeRequest(NONCE), StandardCharsets.UTF_8) + "{}")
                        .getBytes(StandardCharsets.UTF_8)));
        assertThrows(IOException.class, () -> DiscoveryProtocol.decodeRequest(
                ("{\"version\":1,\"type\":\"DISCOVER\",\"nonce\":\"" + NONCE
                        + "\",\"service\":\"NitipYuk\",\"extra\":true}").getBytes(StandardCharsets.UTF_8)));
        byte[] oversized = new byte[DiscoveryProtocol.MAX_DATAGRAM_BYTES + 1];
        Arrays.fill(oversized, (byte) ' ');
        assertThrows(IOException.class, () -> DiscoveryProtocol.decodeRequest(oversized));
    }

    @Test
    void validatesNonceTypeAndTcpPortAsExactValues() {
        assertThrows(IllegalArgumentException.class, () -> DiscoveryProtocol.encodeRequest("not-a-nonce"));
        assertThrows(IllegalArgumentException.class, () -> DiscoveryProtocol.encodeResponse(NONCE, 0));
        assertThrows(IOException.class, () -> DiscoveryProtocol.decodeRequest(
                ("{\"version\":1.0,\"type\":\"DISCOVER\",\"nonce\":\"" + NONCE
                        + "\",\"service\":\"NitipYuk\"}").getBytes(StandardCharsets.UTF_8)));
        assertThrows(IOException.class, () -> DiscoveryProtocol.decodeResponse(
                ("{\"version\":1,\"type\":\"SERVER\",\"nonce\":\"" + NONCE
                        + "\",\"service\":\"NitipYuk\",\"tcpPort\":65536}").getBytes(StandardCharsets.UTF_8)));
        assertEquals(32, DiscoveryProtocol.newNonce().length());
    }

    @Test
    void permitsOnlyLoopbackAndPrivateCandidateAddresses() throws Exception {
        assertTrue(DiscoveryProtocol.isAllowedPrivateAddress(InetAddress.getByName("127.0.0.1")));
        assertTrue(DiscoveryProtocol.isAllowedPrivateAddress(InetAddress.getByName("192.168.1.2")));
        assertFalse(DiscoveryProtocol.isAllowedPrivateAddress(InetAddress.getByName("8.8.8.8")));
        assertFalse(DiscoveryProtocol.isAllowedPrivateAddress(InetAddress.getByName("224.0.0.1")));
    }
}
