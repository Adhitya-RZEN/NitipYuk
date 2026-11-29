package id.nitipyuk.server.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.List;
import java.util.UUID;

/** Bounded, in-memory sessions bound to sockets; reconnects require fresh authentication. */
public final class SessionRegistry {
    private final Duration lifetime;
    private final int maximumSessions;
    private final Clock clock;
    private final Map<UUID, Session> byConnection = new HashMap<>();
    private final Set<UUID> liveConnections = new HashSet<>();

    public SessionRegistry(Duration lifetime, int maximumSessions, Clock clock) {
        this.lifetime = Objects.requireNonNull(lifetime, "lifetime");
        this.clock = Objects.requireNonNull(clock, "clock");
        if (lifetime.isZero() || lifetime.isNegative()) {
            throw new IllegalArgumentException("Session lifetime must be positive");
        }
        if (maximumSessions < 1) {
            throw new IllegalArgumentException("Maximum session count must be positive");
        }
        this.maximumSessions = maximumSessions;
    }

    synchronized Session issue(UUID connectionId, UUID actorId) {
        Objects.requireNonNull(connectionId, "connectionId");
        Objects.requireNonNull(actorId, "actorId");
        purgeExpired(clock.instant());
        if (!byConnection.containsKey(connectionId) && byConnection.size() >= maximumSessions) {
            throw new CapacityExceededException("The active session limit has been reached");
        }
        Session session = new Session(connectionId, actorId, clock.instant().plus(lifetime), UUID.randomUUID());
        byConnection.put(connectionId, session);
        return session;
    }

    public synchronized void openConnection(UUID connectionId) {
        Objects.requireNonNull(connectionId, "connectionId");
        if (!liveConnections.contains(connectionId) && liveConnections.size() >= maximumSessions) {
            throw new CapacityExceededException("The active connection limit has been reached");
        }
        liveConnections.add(connectionId);
    }

    /** Checks liveness and installs the session under the same monitor used by disconnect. */
    public synchronized Optional<Session> issueForLiveConnection(UUID connectionId, UUID actorId) {
        Objects.requireNonNull(connectionId, "connectionId");
        return liveConnections.contains(connectionId)
                ? Optional.of(issue(connectionId, actorId))
                : Optional.empty();
    }

    public synchronized void disconnect(UUID connectionId) {
        Objects.requireNonNull(connectionId, "connectionId");
        liveConnections.remove(connectionId);
        byConnection.remove(connectionId);
    }

    public synchronized Optional<Session> find(UUID connectionId) {
        Objects.requireNonNull(connectionId, "connectionId");
        purgeExpired(clock.instant());
        return Optional.ofNullable(byConnection.get(connectionId));
    }

    /** Returns the current authentication generation for guarding a queued private event. */
    public synchronized boolean isCurrent(UUID connectionId, UUID generation) {
        Objects.requireNonNull(connectionId, "connectionId");
        Objects.requireNonNull(generation, "generation");
        purgeExpired(clock.instant());
        Session session = byConnection.get(connectionId);
        return session != null && session.generation().equals(generation);
    }

    /** Snapshot of authenticated sockets for one actor; callers must not retain it across requests. */
    public synchronized Set<Session> sessionsForActor(UUID actorId) {
        Objects.requireNonNull(actorId, "actorId");
        purgeExpired(clock.instant());
        return byConnection.values().stream().filter(session -> session.actorId().equals(actorId))
                .collect(java.util.stream.Collectors.toUnmodifiableSet());
    }

    /** Bounded snapshot for generic authenticated hints; contains at most the configured session count. */
    public synchronized List<Session> authenticatedSessions() {
        purgeExpired(clock.instant());
        return List.copyOf(byConnection.values());
    }

    public synchronized boolean revoke(UUID connectionId) {
        Objects.requireNonNull(connectionId, "connectionId");
        return byConnection.remove(connectionId) != null;
    }

    public synchronized int revokeActor(UUID actorId) {
        Objects.requireNonNull(actorId, "actorId");
        int previousSize = byConnection.size();
        byConnection.values().removeIf(session -> session.actorId().equals(actorId));
        return previousSize - byConnection.size();
    }

    public synchronized boolean contains(UUID connectionId) {
        return find(connectionId).isPresent();
    }

    public synchronized int size() {
        purgeExpired(clock.instant());
        return byConnection.size();
    }

    private void purgeExpired(Instant now) {
        byConnection.values().removeIf(session -> !session.expiresAt().isAfter(now));
    }

    public static final class CapacityExceededException extends IllegalStateException {
        public CapacityExceededException(String message) {
            super(message);
        }
    }
}
