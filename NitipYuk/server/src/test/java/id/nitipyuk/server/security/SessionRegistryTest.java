package id.nitipyuk.server.security;

import java.time.Clock;
import java.time.Duration;
import java.time.Instant;
import java.time.ZoneOffset;
import java.util.UUID;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class SessionRegistryTest {
    @Test
    void bindsSessionToConnectionAndSupportsRevocationAndExpiry() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        SessionRegistry sessions = new SessionRegistry(Duration.ofMinutes(10), 2, clock);
        UUID connectionId = UUID.randomUUID();
        UUID actorId = UUID.randomUUID();

        Session session = sessions.issue(connectionId, actorId);

        assertEquals(actorId, sessions.find(connectionId).orElseThrow().actorId());
        assertTrue(session.expiresAt().isAfter(clock.instant()));
        assertTrue(sessions.revoke(connectionId));
        assertTrue(sessions.find(connectionId).isEmpty());

        sessions.issue(connectionId, actorId);
        clock.advance(Duration.ofMinutes(10));
        assertTrue(sessions.find(connectionId).isEmpty());
        assertEquals(0, sessions.size());

        SessionRegistry afterRestart = new SessionRegistry(Duration.ofMinutes(10), 2, clock);
        assertTrue(afterRestart.find(connectionId).isEmpty());
    }

    @Test
    void expiredSessionsDoNotConsumeBoundedCapacityAndSameConnectionReauthenticationReplaces() {
        MutableClock clock = new MutableClock(Instant.parse("2026-01-01T00:00:00Z"));
        SessionRegistry sessions = new SessionRegistry(Duration.ofSeconds(5), 1, clock);
        UUID firstConnection = UUID.randomUUID();
        UUID secondConnection = UUID.randomUUID();

        sessions.issue(firstConnection, UUID.randomUUID());
        Session replacement = sessions.issue(firstConnection, UUID.randomUUID());
        assertEquals(replacement, sessions.find(firstConnection).orElseThrow());
        assertThrows(SessionRegistry.CapacityExceededException.class,
                () -> sessions.issue(secondConnection, UUID.randomUUID()));

        clock.advance(Duration.ofSeconds(5));
        assertFalse(sessions.contains(firstConnection));
        UUID secondActor = UUID.randomUUID();
        assertEquals(secondActor, sessions.issue(secondConnection, secondActor).actorId());
    }

    @Test
    void revokesEveryConnectionForOneActorWithoutAffectingOtherActors() {
        SessionRegistry sessions = new SessionRegistry(Duration.ofMinutes(10), 3, Clock.systemUTC());
        UUID actorId = UUID.randomUUID();
        UUID unrelatedActor = UUID.randomUUID();
        UUID firstConnection = UUID.randomUUID();
        UUID secondConnection = UUID.randomUUID();
        UUID otherConnection = UUID.randomUUID();
        sessions.issue(firstConnection, actorId);
        sessions.issue(secondConnection, actorId);
        sessions.issue(otherConnection, unrelatedActor);

        assertEquals(2, sessions.revokeActor(actorId));
        assertFalse(sessions.contains(firstConnection));
        assertFalse(sessions.contains(secondConnection));
        assertTrue(sessions.contains(otherConnection));
    }

    private static final class MutableClock extends Clock {
        private Instant now;

        private MutableClock(Instant now) {
            this.now = now;
        }

        private void advance(Duration duration) {
            now = now.plus(duration);
        }

        @Override
        public ZoneOffset getZone() {
            return ZoneOffset.UTC;
        }

        @Override
        public Clock withZone(java.time.ZoneId zone) {
            return this;
        }

        @Override
        public Instant instant() {
            return now;
        }
    }
}
