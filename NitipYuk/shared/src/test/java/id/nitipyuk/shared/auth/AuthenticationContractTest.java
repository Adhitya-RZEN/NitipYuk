package id.nitipyuk.shared.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class AuthenticationContractTest {
    @Test
    void exposesOnlyTheDocumentedAuthenticationActions() {
        assertEquals(Set.of("REGISTER", "LOGIN", "LOGOUT", "PROFILE_GET", "PROFILE_UPDATE"), AuthActions.ALL);
    }

    @Test
    void publicProfileRejectsBlankIdentityFields() {
        UUID id = UUID.randomUUID();
        assertThrows(IllegalArgumentException.class, () -> new UserProfile(id, "", "Nisa"));
        assertThrows(IllegalArgumentException.class, () -> new UserProfile(id, "nisa", " "));
    }
}
