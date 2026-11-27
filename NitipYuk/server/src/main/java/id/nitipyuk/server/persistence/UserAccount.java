package id.nitipyuk.server.persistence;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Public user fields only; password verifiers are returned separately to the authentication layer. */
public record UserAccount(UUID id, String normalizedUsername, String displayName, Instant createdAt) {
    public UserAccount {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(normalizedUsername, "normalizedUsername");
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(createdAt, "createdAt");
    }
}
