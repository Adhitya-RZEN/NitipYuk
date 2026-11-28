package id.nitipyuk.server.auth;

import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.time.Duration;
import java.util.concurrent.atomic.AtomicLong;
import org.junit.jupiter.api.Test;

class LoginAttemptLimiterTest {
    @Test
    void separatelyExpiresFailuresFromTheRollingWindow() {
        AtomicLong time = new AtomicLong();
        LoginAttemptLimiter limiter = new LoginAttemptLimiter(time::get);
        for (int index = 0; index < 5; index++) {
            failLogin(limiter, "campus.user");
            time.addAndGet(Duration.ofSeconds(10).toNanos());
        }
        assertFalse(limiter.tryBegin("campus.user"));
        time.addAndGet(Duration.ofSeconds(10).toNanos());

        failLogin(limiter, "campus.user");
        assertFalse(limiter.tryBegin("campus.user"));
        time.addAndGet(Duration.ofSeconds(10).toNanos());
        assertTrue(limiter.tryBegin("campus.user"));
        limiter.finish("campus.user", false);
        assertTrue(limiter.tryBegin("campus.user"));
        limiter.finish("campus.user", false);
    }

    @Test
    void reservesCapacityForInFlightAttemptsAndBoundsTrackedNames() {
        AtomicLong time = new AtomicLong();
        LoginAttemptLimiter limiter = new LoginAttemptLimiter(time::get);
        for (int index = 0; index < 5; index++) {
            assertTrue(limiter.tryBegin("in.flight"));
        }
        assertFalse(limiter.tryBegin("in.flight"));
        for (int index = 1; index < 1_024; index++) {
            failLogin(limiter, "user" + index);
        }
        assertFalse(limiter.tryBegin("extra.user"));
        time.addAndGet(Duration.ofSeconds(60).toNanos());
        assertFalse(limiter.tryBegin("in.flight"));
        assertTrue(limiter.tryBegin("extra.user"));
        limiter.finish("extra.user", false);
        for (int index = 0; index < 5; index++) {
            limiter.finish("in.flight", false);
        }
        assertTrue(limiter.tryBegin("in.flight"));
        limiter.finish("in.flight", false);
    }

    private static void failLogin(LoginAttemptLimiter limiter, String username) {
        assertTrue(limiter.tryBegin(username));
        limiter.finish(username, true);
    }
}
