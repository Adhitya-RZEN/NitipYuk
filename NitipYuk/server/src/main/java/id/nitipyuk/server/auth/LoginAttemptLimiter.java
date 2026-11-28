package id.nitipyuk.server.auth;

import java.time.Duration;
import java.util.ArrayDeque;
import java.util.HashMap;
import java.util.Map;
import java.util.Objects;
import java.util.function.LongSupplier;

/** Bounded rolling window of failed and in-flight login attempts by canonical username. */
final class LoginAttemptLimiter {
    static final int MAX_FAILURES = 5;
    static final int MAX_TRACKED_USERNAMES = 1_024;
    static final long WINDOW_NANOS = Duration.ofSeconds(60).toNanos();

    private final LongSupplier clock;
    private final Map<String, Attempts> attemptsByUsername = new HashMap<>();

    LoginAttemptLimiter(LongSupplier clock) {
        this.clock = Objects.requireNonNull(clock, "clock");
    }

    synchronized boolean tryBegin(String username) {
        long now = clock.getAsLong();
        Attempts attempts = attemptsByUsername.get(username);
        if (attempts == null) {
            if (attemptsByUsername.size() >= MAX_TRACKED_USERNAMES) {
                attemptsByUsername.values().removeIf(entry -> {
                    entry.expireFailures(now);
                    return entry.isEmpty();
                });
                if (attemptsByUsername.size() >= MAX_TRACKED_USERNAMES) {
                    return false;
                }
            }
            attempts = new Attempts();
            attemptsByUsername.put(username, attempts);
        }
        attempts.expireFailures(now);
        if (attempts.failures.size() + attempts.inFlight >= MAX_FAILURES) {
            return false;
        }
        attempts.inFlight++;
        return true;
    }

    synchronized void finish(String username, boolean failed) {
        Attempts attempts = attemptsByUsername.get(username);
        long now = clock.getAsLong();
        attempts.inFlight--;
        attempts.expireFailures(now);
        if (failed) {
            attempts.failures.addLast(now);
        }
        if (attempts.isEmpty()) {
            attemptsByUsername.remove(username);
        }
    }

    private static final class Attempts {
        private final ArrayDeque<Long> failures = new ArrayDeque<>();
        private int inFlight;

        private void expireFailures(long now) {
            while (!failures.isEmpty() && now - failures.getFirst() >= WINDOW_NANOS) {
                failures.removeFirst();
            }
        }

        private boolean isEmpty() {
            return inFlight == 0 && failures.isEmpty();
        }
    }
}
