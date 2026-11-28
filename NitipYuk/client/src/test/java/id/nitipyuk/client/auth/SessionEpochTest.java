package id.nitipyuk.client.auth;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import java.util.concurrent.CompletableFuture;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;

class SessionEpochTest {
    @Test
    void ignoresOldLoginAndProfileRepliesAfterLogoutAndReconnect() {
        SessionEpoch epoch = new SessionEpoch();
        AtomicReference<String> identity = new AtomicReference<>();
        CompletableFuture<String> oldLogin = new CompletableFuture<>();
        CompletableFuture<String> oldProfile = new CompletableFuture<>();
        long previous = epoch.advance();
        applyWhenCurrent(epoch, previous, oldLogin, identity);
        applyWhenCurrent(epoch, previous, oldProfile, identity);

        epoch.advance(); // Logout invalidates the active generation.
        assertFalse(epoch.accepts(previous));
        long current = epoch.advance();
        CompletableFuture<String> newLogin = new CompletableFuture<>();
        applyWhenCurrent(epoch, current, newLogin, identity);
        assertTrue(epoch.accepts(current));

        newLogin.complete("new session");
        oldLogin.complete("old login");
        oldProfile.complete("old profile");
        assertEquals("new session", identity.get());
    }

    private static void applyWhenCurrent(SessionEpoch epoch, long submitted, CompletableFuture<String> reply,
            AtomicReference<String> identity) {
        reply.thenAccept(value -> {
            if (epoch.accepts(submitted)) {
                identity.set(value);
            }
        });
    }
}
