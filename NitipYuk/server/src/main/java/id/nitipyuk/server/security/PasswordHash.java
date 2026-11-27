package id.nitipyuk.server.security;

import java.util.Base64;
import java.util.Arrays;
import java.util.Objects;

/** Versioned, salted password verifier. Its text form is suitable for server-side persistence only. */
public final class PasswordHash {
    static final String ALGORITHM = "pbkdf2-sha256";
    static final int MIN_ITERATIONS = 600_000;
    static final int MAX_ITERATIONS = 2_000_000;
    static final int SALT_LENGTH_BYTES = 16;
    static final int DERIVED_KEY_LENGTH_BYTES = 32;

    private final int iterations;
    private final byte[] salt;
    private final byte[] derivedKey;
    private final String encoded;

    private PasswordHash(int iterations, byte[] salt, byte[] derivedKey) {
        this.iterations = iterations;
        this.salt = salt.clone();
        this.derivedKey = derivedKey.clone();
        this.encoded = ALGORITHM + "$" + iterations + "$" + encode(salt) + "$" + encode(derivedKey);
    }

    public static PasswordHash fromEncoded(String encoded) {
        Objects.requireNonNull(encoded, "encoded");
        String[] parts = encoded.split("\\$", -1);
        if (parts.length != 4 || !ALGORITHM.equals(parts[0])) {
            throw new IllegalArgumentException("Unsupported password hash format");
        }

        final int iterations;
        try {
            if (!parts[1].matches("[0-9]{1,7}")) {
                throw new NumberFormatException("Invalid iteration count");
            }
            iterations = Integer.parseInt(parts[1]);
        } catch (NumberFormatException exception) {
            throw new IllegalArgumentException("Invalid password hash iteration count", exception);
        }
        validateIterations(iterations);
        byte[] salt = decodeCanonical(parts[2], SALT_LENGTH_BYTES, "salt");
        byte[] derivedKey = decodeCanonical(parts[3], DERIVED_KEY_LENGTH_BYTES, "derived key");
        try {
            return new PasswordHash(iterations, salt, derivedKey);
        } finally {
            Arrays.fill(salt, (byte) 0);
            Arrays.fill(derivedKey, (byte) 0);
        }
    }

    static PasswordHash create(int iterations, byte[] salt, byte[] derivedKey) {
        validateIterations(iterations);
        if (salt.length != SALT_LENGTH_BYTES || derivedKey.length != DERIVED_KEY_LENGTH_BYTES) {
            throw new IllegalArgumentException("Password hash parameters have invalid lengths");
        }
        return new PasswordHash(iterations, salt, derivedKey);
    }

    public int iterations() {
        return iterations;
    }

    public String encoded() {
        return encoded;
    }

    byte[] salt() {
        return salt.clone();
    }

    byte[] derivedKey() {
        return derivedKey.clone();
    }

    @Override
    public String toString() {
        return "PasswordHash[redacted]";
    }

    private static void validateIterations(int iterations) {
        if (iterations < MIN_ITERATIONS || iterations > MAX_ITERATIONS) {
            throw new IllegalArgumentException("Password hash iteration count is outside the supported range");
        }
    }

    private static byte[] decodeCanonical(String text, int expectedLength, String field) {
        try {
            byte[] decoded = Base64.getUrlDecoder().decode(text);
            if (decoded.length != expectedLength || !encode(decoded).equals(text)) {
                throw new IllegalArgumentException("Invalid password hash " + field);
            }
            return decoded;
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException("Invalid password hash " + field, exception);
        }
    }

    private static String encode(byte[] value) {
        return Base64.getUrlEncoder().withoutPadding().encodeToString(value);
    }
}
