package id.nitipyuk.client.auth;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import org.junit.jupiter.api.Test;

class AuthInputTest {
    @Test
    void canonicalizesUsernameAndDisplayNameBeforeRequests() {
        assertEquals("nisa.05", AuthInput.username(" Ｎｉｓａ.05 "));
        assertEquals("Nisa Adi", AuthInput.displayName(" Ｎｉｓａ Adi "));
        assertThrows(IllegalArgumentException.class, () -> AuthInput.username("ni sa"));
        assertThrows(IllegalArgumentException.class, () -> AuthInput.displayName("test\u0000value"));
    }

    @Test
    void rejectsEmptyOversizedOrMalformedPasswords() {
        assertThrows(IllegalArgumentException.class, () -> AuthInput.validatePassword(""));
        assertThrows(IllegalArgumentException.class, () -> AuthInput.validatePassword("x".repeat(1025)));
        assertThrows(IllegalArgumentException.class, () -> AuthInput.validatePassword("\uD800"));
        assertDoesNotThrow(() -> AuthInput.validatePassword(" x "));
        assertDoesNotThrow(() -> AuthInput.validatePassword("🔑"));
    }

    @Test
    void acceptsOnlyPrivateOrLoopbackNumericEndpoints() {
        assertEquals("127.0.0.1", ServerEndpoint.parse("127.0.0.1", "5050").address().getHostAddress());
        assertEquals(5051, ServerEndpoint.parse("192.168.1.5", "5051").port());
        assertDoesNotThrow(() -> ServerEndpoint.parse("::1", "5050"));
        assertDoesNotThrow(() -> ServerEndpoint.parse("fd00::7", "5050"));
        assertThrows(IllegalArgumentException.class, () -> ServerEndpoint.parse("localhost", "5050"));
        assertThrows(IllegalArgumentException.class, () -> ServerEndpoint.parse("192.0.2.2", "5050"));
        assertThrows(IllegalArgumentException.class, () -> ServerEndpoint.parse("0.0.0.0", "5050"));
        assertThrows(IllegalArgumentException.class, () -> ServerEndpoint.parse("127.0.0.999", "5050"));
        assertThrows(IllegalArgumentException.class, () -> ServerEndpoint.parse("127.0.0.1", "0"));
        assertThrows(IllegalArgumentException.class, () -> ServerEndpoint.parse("127.0.0.1", "65536"));
    }
}
