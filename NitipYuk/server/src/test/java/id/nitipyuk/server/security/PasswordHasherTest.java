package id.nitipyuk.server.security;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

class PasswordHasherTest {
    private final PasswordHasher hasher = new PasswordHasher();

    @Test
    void hashesWithVersionedSaltedPbkdf2AndVerifiesWithoutPlaintextStorage() throws Exception {
        char[] password = "synthetic-passphrase-1".toCharArray();

        PasswordHash hash = hasher.hash(password);

        assertTrue(hash.encoded().startsWith("pbkdf2-sha256$"));
        assertTrue(hash.iterations() >= 600_000);
        assertFalse(hash.encoded().contains(new String(password)));
        assertTrue(hasher.verify("synthetic-passphrase-1".toCharArray(), hash));
        assertFalse(hasher.verify("synthetic-passphrase-2".toCharArray(), hash));
    }

    @Test
    void eachHashUsesAnIndependentSalt() throws Exception {
        char[] password = "synthetic-passphrase".toCharArray();

        PasswordHash first = hasher.hash(password);
        PasswordHash second = hasher.hash(password);

        assertNotEquals(first.encoded(), second.encoded());
    }

    @Test
    void rejectsMalformedOrUnboundedStoredParameters() {
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> PasswordHash.fromEncoded("pbkdf2-sha256$1$bad$bad"));
        org.junit.jupiter.api.Assertions.assertThrows(IllegalArgumentException.class,
                () -> PasswordHash.fromEncoded("pbkdf2-sha256$999999999$AAAAAAAAAAAAAAAAAAAAAA$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA"));
    }
}
