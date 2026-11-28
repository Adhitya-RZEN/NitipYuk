package id.nitipyuk.shared.auth;

import java.util.Objects;
import java.util.UUID;

/** Allowlisted profile data. Password verifiers and session identifiers are never represented here. */
public record UserProfile(UUID id, String username, String displayName) {
    public UserProfile {
        Objects.requireNonNull(id, "id");
        Objects.requireNonNull(username, "username");
        Objects.requireNonNull(displayName, "displayName");
        if (username.isBlank() || displayName.isBlank()) {
            throw new IllegalArgumentException("Profile fields must not be blank");
        }
    }
}
