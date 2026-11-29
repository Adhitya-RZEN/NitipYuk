package id.nitipyuk.server.persistence;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Public user fields only; password verifiers are returned separately to the authentication layer. */
public record UserAccount(UUID id, String normalizedUsername, String displayName, Instant createdAt,
        String university, String faculty, String department, String studyProgram, Integer entryYear, String bio) {
    public UserAccount {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(normalizedUsername, "normalizedUsername");
        Objects.requireNonNull(displayName, "displayName");
        Objects.requireNonNull(createdAt, "createdAt");
    }

    public UserAccount(UUID id, String normalizedUsername, String displayName, Instant createdAt) {
        this(id, normalizedUsername, displayName, createdAt, null, null, null, null, null, null);
    }
}
