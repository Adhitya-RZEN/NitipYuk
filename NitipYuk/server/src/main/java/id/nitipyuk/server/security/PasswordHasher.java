package id.nitipyuk.server.security;

import java.security.GeneralSecurityException;
import java.security.MessageDigest;
import java.security.SecureRandom;
import java.util.Arrays;
import java.util.Objects;
import javax.crypto.SecretKeyFactory;
import javax.crypto.spec.PBEKeySpec;

/** PBKDF2-HMAC-SHA256 password hashing. Call this before starting a database write transaction. */
public final class PasswordHasher {
    private static final int MAX_PASSWORD_CHARACTERS = 1_024;

    private final SecureRandom secureRandom;

    public PasswordHasher() {
        secureRandom = new SecureRandom();
    }

    public PasswordHash hash(char[] password) throws GeneralSecurityException {
        validatePassword(password);
        byte[] salt = new byte[PasswordHash.SALT_LENGTH_BYTES];
        secureRandom.nextBytes(salt);
        try {
            byte[] derivedKey = derive(password, salt, PasswordHash.MIN_ITERATIONS);
            try {
                return PasswordHash.create(PasswordHash.MIN_ITERATIONS, salt, derivedKey);
            } finally {
                Arrays.fill(derivedKey, (byte) 0);
            }
        } finally {
            Arrays.fill(salt, (byte) 0);
        }
    }

    public boolean verify(char[] password, PasswordHash storedHash) throws GeneralSecurityException {
        validatePassword(password);
        Objects.requireNonNull(storedHash, "storedHash");
        byte[] salt = storedHash.salt();
        byte[] actual;
        try {
            actual = derive(password, salt, storedHash.iterations());
        } finally {
            Arrays.fill(salt, (byte) 0);
        }
        byte[] expected = storedHash.derivedKey();
        try {
            return MessageDigest.isEqual(expected, actual);
        } finally {
            Arrays.fill(actual, (byte) 0);
            Arrays.fill(expected, (byte) 0);
        }
    }

    private static byte[] derive(char[] password, byte[] salt, int iterations) throws GeneralSecurityException {
        PBEKeySpec specification = new PBEKeySpec(
                password, salt, iterations, PasswordHash.DERIVED_KEY_LENGTH_BYTES * Byte.SIZE);
        try {
            return SecretKeyFactory.getInstance("PBKDF2WithHmacSHA256").generateSecret(specification).getEncoded();
        } finally {
            specification.clearPassword();
        }
    }

    private static void validatePassword(char[] password) {
        Objects.requireNonNull(password, "password");
        if (password.length == 0 || password.length > MAX_PASSWORD_CHARACTERS) {
            throw new IllegalArgumentException("Password length is outside the supported range");
        }
    }
}
