package id.nitipyuk.server.security;

import java.time.Instant;
import java.util.Objects;
import java.util.UUID;

/** Server-side identity binding for one live TCP connection; never send this record to clients. */
public record Session(UUID connectionId, UUID actorId, Instant expiresAt, UUID generation) {
    public Session {
        Objects.requireNonNull(connectionId, "connectionId");
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(expiresAt, "expiresAt");
        Objects.requireNonNull(generation, "generation");
    }

    public Session(UUID connectionId, UUID actorId, Instant expiresAt) {
        this(connectionId, actorId, expiresAt, UUID.randomUUID());
    }
}
