package id.nitipyuk.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.net.InetAddress;
import org.junit.jupiter.api.Test;

class AuthenticationServerApplicationTest {
    @Test
    void acceptsOnlyNumericIpv4AndIpv6OrLocalhost() throws Exception {
        assertEquals(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}),
                AuthenticationServerApplication.parseBind("localhost"));
        assertEquals(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}),
                AuthenticationServerApplication.parseBind("127.0.0.1"));
        assertEquals(InetAddress.getByName("::1"), AuthenticationServerApplication.parseBind("::1"));

        assertThrows(IllegalArgumentException.class, () -> AuthenticationServerApplication.parseBind("example.com"));
        assertThrows(IllegalArgumentException.class, () -> AuthenticationServerApplication.parseBind("deadbeef"));
        assertThrows(IllegalArgumentException.class, () -> AuthenticationServerApplication.parseBind("127.1"));
        assertThrows(IllegalArgumentException.class, () -> AuthenticationServerApplication.parseBind("127.0.0.256"));
    }
}
