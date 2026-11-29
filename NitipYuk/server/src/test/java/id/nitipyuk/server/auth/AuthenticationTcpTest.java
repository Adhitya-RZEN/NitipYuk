package id.nitipyuk.server.auth;

import static id.nitipyuk.shared.auth.AuthActions.ALL;
import static id.nitipyuk.shared.auth.AuthActions.LOGIN;
import static id.nitipyuk.shared.auth.AuthActions.LOGOUT;
import static id.nitipyuk.shared.auth.AuthActions.PROFILE_GET;
import static id.nitipyuk.shared.auth.AuthActions.PROFILE_UPDATE;
import static id.nitipyuk.shared.auth.AuthActions.REGISTER;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import id.nitipyuk.server.network.TcpRequestException;
import id.nitipyuk.server.network.TcpRequestHandler;
import id.nitipyuk.server.network.TcpServer;
import id.nitipyuk.server.network.TcpServerConfig;
import id.nitipyuk.server.persistence.SqliteDatabase;
import id.nitipyuk.server.persistence.UserAccountRepository;
import id.nitipyuk.server.persistence.WriteCoordinator;
import id.nitipyuk.server.security.PasswordHasher;
import id.nitipyuk.server.security.SessionRegistry;
import id.nitipyuk.shared.protocol.FrameCodec;
import id.nitipyuk.shared.protocol.FrameType;
import id.nitipyuk.shared.protocol.ProtocolEnvelope;
import id.nitipyuk.shared.protocol.ProtocolErrorCode;
import id.nitipyuk.shared.protocol.WireFrame;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Path;
import java.sql.ResultSet;
import java.time.Clock;
import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

@Timeout(25)
class AuthenticationTcpTest {
    private static final String SYNTHETIC_PASSWORD = "synthetic-WP04-pass";
    private static final String OTHER_SYNTHETIC_PASSWORD = "synthetic-WP04-other";
    @TempDir Path temp;

    @Test
    void persistsProfileAndBindsIdentityToTheAuthenticatedSocket() throws Exception {
        Fixture fixture = fixture();
        try (TcpServer server = start(fixture.handler);
                Peer first = new Peer(server.localPort()); Peer second = new Peer(server.localPort())) {
            expectError(first.request(PROFILE_GET), ProtocolErrorCode.AUTH_REQUIRED);
            expectError(first.request(PROFILE_UPDATE, fields("displayName", "Guest")), ProtocolErrorCode.AUTH_REQUIRED);
            JsonObject firstProfile = profile(first.request(REGISTER,
                    registration("  Ｋampus.User  ", "  Test User  ", SYNTHETIC_PASSWORD)));
            assertEquals("kampus.user", firstProfile.get("username").getAsString());
            assertEquals("Test User", firstProfile.get("displayName").getAsString());
            assertTrue(firstProfile.get("university").isJsonNull(), "existing/new accounts keep optional biodata empty by default");
            assertTrue(firstProfile.get("entryYear").isJsonNull());
            expectError(first.request(PROFILE_GET), ProtocolErrorCode.AUTH_REQUIRED);
            JsonObject secondProfile = profile(second.request(REGISTER,
                    registration("kampus.second", "Second User", OTHER_SYNTHETIC_PASSWORD)));

            ProtocolEnvelope unknownUser = first.request(LOGIN, credentials("missing.user", SYNTHETIC_PASSWORD));
            ProtocolEnvelope wrongPassword = first.request(LOGIN, credentials("kampus.user", OTHER_SYNTHETIC_PASSWORD));
            expectError(unknownUser, ProtocolErrorCode.INVALID_CREDENTIALS);
            assertEquals(unknownUser.error(), wrongPassword.error());

            assertEquals(firstProfile, profile(first.request(LOGIN, credentials("KAMPUS.USER", SYNTHETIC_PASSWORD))));
            assertEquals(secondProfile, profile(second.request(LOGIN, credentials("kampus.second", OTHER_SYNTHETIC_PASSWORD))));
            expectError(first.request(LOGIN, credentials("kampus.second", OTHER_SYNTHETIC_PASSWORD)), ProtocolErrorCode.FORBIDDEN);
            expectError(first.request(PROFILE_GET, fields("id", secondProfile.get("id").getAsString())),
                    ProtocolErrorCode.INVALID_REQUEST);
            JsonObject spoof = fields("displayName", "Spoofed");
            spoof.add("actorId", secondProfile.get("id"));
            expectError(first.request(PROFILE_UPDATE, spoof), ProtocolErrorCode.INVALID_REQUEST);
            expectError(first.request(PROFILE_UPDATE, fields("displayName", "\n")),
                    ProtocolErrorCode.INVALID_REQUEST);
            JsonObject update = fields("displayName", "  Updated User  ");
            update.addProperty("university", "Universitas Uji");
            update.addProperty("faculty", "Fakultas Teknik");
            update.addProperty("department", "Informatika");
            update.addProperty("studyProgram", "Teknik Informatika");
            update.addProperty("entryYear", 2024);
            update.addProperty("bio", "Senang membantu teman kampus.");
            JsonObject saved = profile(first.request(PROFILE_UPDATE, update));
            assertEquals(firstProfile.get("id"), saved.get("id"));
            assertEquals("Updated User", saved.get("displayName").getAsString());
            assertEquals("Universitas Uji", saved.get("university").getAsString());
            assertEquals(2024, saved.get("entryYear").getAsInt());
            assertEquals("Senang membantu teman kampus.", saved.get("bio").getAsString());
            JsonObject tooLong = update.deepCopy();
            tooLong.addProperty("university", "U".repeat(121));
            expectError(first.request(PROFILE_UPDATE, tooLong), ProtocolErrorCode.INVALID_REQUEST);
            JsonObject futureYear = update.deepCopy();
            futureYear.addProperty("entryYear", 9999);
            expectError(first.request(PROFILE_UPDATE, futureYear), ProtocolErrorCode.INVALID_REQUEST);
            JsonObject tooLongBio = update.deepCopy();
            tooLongBio.addProperty("bio", "B".repeat(281));
            expectError(first.request(PROFILE_UPDATE, tooLongBio), ProtocolErrorCode.INVALID_REQUEST);
            JsonObject renamedOnly = profile(first.request(PROFILE_UPDATE, fields("displayName", "Name Only")));
            assertEquals("Name Only", renamedOnly.get("displayName").getAsString());
            assertEquals("Universitas Uji", renamedOnly.get("university").getAsString(),
                    "legacy display-name-only updates must preserve the optional profile fields");
            saved = renamedOnly;
            assertEquals(secondProfile, profile(second.request(PROFILE_GET)));
            assertEquals(Set.of("loggedOut"), success(first.request(LOGOUT)).keySet());
            expectError(first.request(PROFILE_GET), ProtocolErrorCode.AUTH_REQUIRED);
            assertEquals(1, fixture.sessions.size());
            assertEquals(secondProfile, profile(second.request(PROFILE_GET)));

            try (Peer fresh = new Peer(server.localPort())) {
                expectError(fresh.request(PROFILE_GET), ProtocolErrorCode.AUTH_REQUIRED);
                assertEquals(saved, profile(fresh.request(LOGIN, credentials("kampus.user", SYNTHETIC_PASSWORD))));
            }
            awaitSessionCount(fixture.sessions, 1);
            assertEquals(secondProfile, profile(second.request(PROFILE_GET)));
            verifyPersistedUser(fixture.database, "kampus.user", "Name Only");
        }
        assertEquals(0, fixture.sessions.size());
        SqliteDatabase reopened = new SqliteDatabase(fixture.database.path());
        UserAccountRepository.LoginAccount reopenedAccount = new UserAccountRepository(
                reopened, new WriteCoordinator(reopened)).findForLogin("kampus.user").orElseThrow();
        assertEquals("Name Only", reopenedAccount.user().displayName());
        assertEquals("Universitas Uji", reopenedAccount.user().university());
        assertEquals("Informatika", reopenedAccount.user().department());
    }

    @Test
    void concurrentEquivalentRegistrationsCreateExactlyOneAccount() throws Exception {
        Fixture fixture = fixture();
        var workers = Executors.newFixedThreadPool(2);
        try (TcpServer server = start(fixture.handler);
                Peer first = new Peer(server.localPort()); Peer second = new Peer(server.localPort())) {
            CountDownLatch ready = new CountDownLatch(2);
            CountDownLatch start = new CountDownLatch(1);
            var resultA = workers.submit(() -> {
                ready.countDown();
                assertTrue(start.await(5, TimeUnit.SECONDS));
                return first.request(REGISTER, registration("Kampus.Quick", "First User", SYNTHETIC_PASSWORD));
            });
            var resultB = workers.submit(() -> {
                ready.countDown();
                assertTrue(start.await(5, TimeUnit.SECONDS));
                return second.request(REGISTER, registration("  kampus.quick  ", "Second User", SYNTHETIC_PASSWORD));
            });
            assertTrue(ready.await(5, TimeUnit.SECONDS));
            start.countDown();
            ProtocolEnvelope a = resultA.get(8, TimeUnit.SECONDS);
            ProtocolEnvelope b = resultB.get(8, TimeUnit.SECONDS);
            assertNotEquals(a.success(), b.success());
            expectError(a.success() ? b : a, ProtocolErrorCode.USERNAME_TAKEN);
            JsonObject winner = profile(a.success() ? a : b);
            verifyPersistedUser(fixture.database, "kampus.quick", winner.get("displayName").getAsString());
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void lostCommittedRegistrationCanBeRecoveredByLoginWithoutDuplicateAccount() throws Exception {
        Fixture fixture = fixture();
        CountDownLatch accountCommitted = new CountDownLatch(1);
        CountDownLatch releaseResponse = new CountDownLatch(1);
        TcpRequestHandler delayFirstReply = new TcpRequestHandler() {
            @Override
            public JsonObject handle(String connectionId, ProtocolEnvelope request) throws Exception {
                JsonObject response = fixture.handler.handle(connectionId, request);
                if (REGISTER.equals(request.action())) {
                    accountCommitted.countDown();
                    if (!releaseResponse.await(5, TimeUnit.SECONDS)) {
                        throw new IllegalStateException("Registration response test deadline");
                    }
                }
                return response;
            }

            @Override
            public void connectionOpened(String connectionId) {
                fixture.handler.connectionOpened(connectionId);
            }

            @Override
            public void connectionClosed(String connectionId) {
                fixture.handler.connectionClosed(connectionId);
            }
        };
        try (TcpServer server = start(delayFirstReply)) {
            try (Peer original = new Peer(server.localPort())) {
                original.send(REGISTER, null, registration("retry.user", "Retry User", SYNTHETIC_PASSWORD));
                assertTrue(accountCommitted.await(5, TimeUnit.SECONDS));
                verifyPersistedUser(fixture.database, "retry.user", "Retry User");
                original.socket.setSoLinger(true, 0);
            } finally {
                releaseResponse.countDown();
            }
            try (Peer recovery = new Peer(server.localPort())) {
                expectError(recovery.request(REGISTER, registration("RETRY.USER", "Retry User", SYNTHETIC_PASSWORD)),
                        ProtocolErrorCode.USERNAME_TAKEN);
                assertEquals("retry.user", profile(recovery.request(LOGIN,
                        credentials("retry.user", SYNTHETIC_PASSWORD))).get("username").getAsString());
            }
            verifyPersistedUser(fixture.database, "retry.user", "Retry User");
        }
    }

    @Test
    void loginCompletingAfterSocketShutdownCannotLeaveAnAuthenticatedSession() throws Exception {
        CountDownLatch passwordVerified = new CountDownLatch(1);
        CountDownLatch disconnected = new CountDownLatch(1);
        CompletableFuture<Void> proceed = new CompletableFuture<>();
        CompletableFuture<ProtocolErrorCode> authResult = new CompletableFuture<>();
        PasswordHasher actual = new PasswordHasher();
        Fixture fixture = fixture(actual, (password, hash) -> {
            boolean verified = actual.verify(password, hash);
            passwordVerified.countDown();
            proceed.join();
            return verified;
        });
        TcpRequestHandler delayedLogin = new TcpRequestHandler() {
            @Override
            public JsonObject handle(String connectionId, ProtocolEnvelope request) throws Exception {
                if (!LOGIN.equals(request.action())) {
                    return fixture.handler.handle(connectionId, request);
                }
                try {
                    JsonObject response = fixture.handler.handle(connectionId, request);
                    authResult.completeExceptionally(new IllegalStateException("Closed socket authenticated"));
                    return response;
                } catch (TcpRequestException rejection) {
                    authResult.complete(rejection.error().code());
                    throw rejection;
                }
            }

            @Override
            public void connectionOpened(String connectionId) {
                fixture.handler.connectionOpened(connectionId);
            }

            @Override
            public void connectionClosed(String connectionId) {
                fixture.handler.connectionClosed(connectionId);
                disconnected.countDown();
            }
        };
        var closer = Executors.newSingleThreadExecutor();
        try (TcpServer server = start(delayedLogin); Peer peer = new Peer(server.localPort())) {
            profile(peer.request(REGISTER, registration("closing.user", "Closing User", SYNTHETIC_PASSWORD)));
            peer.send(LOGIN, null, credentials("closing.user", SYNTHETIC_PASSWORD));
            try {
                assertTrue(passwordVerified.await(5, TimeUnit.SECONDS));
                var closing = closer.submit(server::close);
                assertTrue(disconnected.await(3, TimeUnit.SECONDS));
                proceed.complete(null);
                assertEquals(ProtocolErrorCode.AUTH_REQUIRED, authResult.get(5, TimeUnit.SECONDS));
                closing.get(5, TimeUnit.SECONDS);
                assertEquals(0, fixture.sessions.size());
            } finally {
                proceed.complete(null);
            }
        } finally {
            closer.shutdownNow();
        }
    }

    @Test
    void registrationAndLoginShareAnAuthenticationWorkLimit() throws Exception {
        PasswordHasher actual = new PasswordHasher();
        CountDownLatch verifying = new CountDownLatch(4);
        CompletableFuture<Void> release = new CompletableFuture<>();
        Fixture fixture = fixture(actual, (password, hash) -> {
            verifying.countDown();
            release.join();
            return actual.verify(password, hash);
        });
        var workers = Executors.newFixedThreadPool(4);
        try (TcpServer server = start(fixture.handler);
                Peer extra = new Peer(server.localPort());
                Peer first = new Peer(server.localPort()); Peer second = new Peer(server.localPort());
                Peer third = new Peer(server.localPort()); Peer fourth = new Peer(server.localPort())) {
            profile(extra.request(REGISTER, registration("bounded.user", "Bounded User", SYNTHETIC_PASSWORD)));
            var logins = new ArrayList<Future<ProtocolEnvelope>>(4);
            try {
                for (Peer peer : List.of(first, second, third, fourth)) {
                    logins.add(workers.submit(() -> peer.request(LOGIN, credentials("bounded.user", SYNTHETIC_PASSWORD))));
                }
                assertTrue(verifying.await(5, TimeUnit.SECONDS));
                expectError(extra.request(REGISTER,
                        registration("another.user", "Another User", SYNTHETIC_PASSWORD)), ProtocolErrorCode.SERVER_BUSY);
                expectError(extra.request(LOGIN, credentials("bounded.user", SYNTHETIC_PASSWORD)),
                        ProtocolErrorCode.SERVER_BUSY);
            } finally {
                release.complete(null);
            }
            for (var login : logins) {
                assertEquals("bounded.user", profile(login.get(8, TimeUnit.SECONDS)).get("username").getAsString());
            }
            profile(extra.request(REGISTER, registration("another.user", "Another User", SYNTHETIC_PASSWORD)));
        } finally {
            workers.shutdownNow();
        }
    }

    @Test
    void rejectsInvalidFieldsAndSharesLoginLimitAcrossConnections() throws Exception {
        Fixture fixture = fixture();
        try (TcpServer server = start(fixture.handler);
                Peer first = new Peer(server.localPort()); Peer second = new Peer(server.localPort())) {
            JsonObject malformed = credentials("limit.user", SYNTHETIC_PASSWORD);
            malformed.addProperty("password", 42);
            expectError(first.request(LOGIN, malformed), ProtocolErrorCode.INVALID_REQUEST);
            expectError(first.request(LOGIN, credentials("limit.user", "x".repeat(1025))),
                    ProtocolErrorCode.INVALID_REQUEST);
            expectError(first.requestWithOperationId(REGISTER, registration("limit.user", "Rate Test", SYNTHETIC_PASSWORD)),
                    ProtocolErrorCode.INVALID_REQUEST);
            profile(first.request(REGISTER, registration("limit.user", "Rate Test", SYNTHETIC_PASSWORD)));

            for (int index = 0; index < 5; index++) {
                Peer peer = index % 2 == 0 ? first : second;
                expectError(peer.request(LOGIN, credentials("  LIMIT.User ", OTHER_SYNTHETIC_PASSWORD)),
                        ProtocolErrorCode.INVALID_CREDENTIALS);
            }
            expectError(second.request(LOGIN, credentials("limit.user", SYNTHETIC_PASSWORD)),
                    ProtocolErrorCode.AUTH_RATE_LIMITED);
            expectError(second.request(LOGIN, credentials("untracked.user", SYNTHETIC_PASSWORD)),
                    ProtocolErrorCode.INVALID_CREDENTIALS);
        }
    }

    private Fixture fixture() throws Exception {
        PasswordHasher hasher = new PasswordHasher();
        return fixture(hasher, hasher::verify);
    }

    private Fixture fixture(PasswordHasher hasher, AuthenticationRequestHandler.PasswordVerifier verifier)
            throws Exception {
        SqliteDatabase database = new SqliteDatabase(temp.resolve("auth.db"));
        var users = new UserAccountRepository(database, new WriteCoordinator(database));
        var sessions = new SessionRegistry(Duration.ofMinutes(10), 8, Clock.systemUTC());
        return new Fixture(database, sessions, new AuthenticationRequestHandler(users, hasher, sessions, verifier));
    }

    private static TcpServer start(TcpRequestHandler handler) throws IOException {
        TcpServerConfig defaults = TcpServerConfig.defaults();
        TcpServer server = new TcpServer(new TcpServerConfig(defaults.bindAddress(), 0, 8, defaults.idleReadTimeout(),
                defaults.maxFrameDuration(), defaults.maxWriteDuration(), defaults.maxOutboundMessages(),
                defaults.maxOutboundBytes()), ALL, handler);
        server.start();
        return server;
    }

    private static void awaitSessionCount(SessionRegistry sessions, int expected) throws InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(3);
        while (sessions.size() != expected && System.nanoTime() < deadline) {
            Thread.sleep(10);
        }
        assertEquals(expected, sessions.size());
    }

    private static void verifyPersistedUser(SqliteDatabase database, String username, String displayName) throws Exception {
        try (var connection = database.openConnection();
                var statement = connection.prepareStatement(
                        "SELECT display_name, password_hash FROM users WHERE username_norm = ?")) {
            statement.setString(1, username);
            try (ResultSet rows = statement.executeQuery()) {
                assertTrue(rows.next());
                assertEquals(displayName, rows.getString("display_name"));
                String verifier = rows.getString("password_hash");
                assertTrue(verifier.startsWith("pbkdf2-sha256$600000$"));
                assertFalse(verifier.contains(SYNTHETIC_PASSWORD));
                assertFalse(rows.next());
            }
        }
    }

    private static JsonObject credentials(String username, String password) {
        JsonObject data = fields("username", username);
        data.addProperty("password", password);
        return data;
    }

    private static JsonObject registration(String username, String displayName, String password) {
        JsonObject data = credentials(username, password);
        data.addProperty("displayName", displayName);
        return data;
    }

    private static JsonObject fields(String name, String value) {
        JsonObject data = new JsonObject();
        data.addProperty(name, value);
        return data;
    }

    private static JsonObject profile(ProtocolEnvelope response) {
        JsonObject data = success(response);
        assertEquals(Set.of("profile"), data.keySet());
        JsonObject profile = data.getAsJsonObject("profile");
        assertEquals(Set.of("id", "username", "displayName", "university", "faculty", "department",
                "studyProgram", "entryYear", "bio"), profile.keySet());
        return profile;
    }

    private static JsonObject success(ProtocolEnvelope response) {
        assertTrue(response.success(), () -> "Expected success for " + response.action());
        return response.payload();
    }

    private static void expectError(ProtocolEnvelope response, ProtocolErrorCode code) {
        assertFalse(response.success(), () -> "Expected failure for " + response.action());
        assertEquals(code, response.error().code());
        assertNull(response.payload());
    }

    private record Fixture(SqliteDatabase database, SessionRegistry sessions, AuthenticationRequestHandler handler) { }

    private static final class Peer implements AutoCloseable {
        private final Socket socket = new Socket();

        Peer(int port) throws IOException {
            try {
                socket.connect(new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), port), 2000);
                socket.setSoTimeout(8000);
                JsonObject hello = new JsonObject();
                hello.addProperty("protocolVersion", 1);
                success(request("HELLO", hello));
            } catch (IOException | RuntimeException | Error failure) {
                socket.close();
                throw failure;
            }
        }

        ProtocolEnvelope request(String action) throws IOException {
            return request(action, new JsonObject());
        }

        ProtocolEnvelope request(String action, JsonObject data) throws IOException {
            return readFor(send(action, null, data));
        }

        ProtocolEnvelope requestWithOperationId(String action, JsonObject data) throws IOException {
            return readFor(send(action, UUID.randomUUID().toString(), data));
        }

        ProtocolEnvelope send(String action, String operationId, JsonObject data) throws IOException {
            var request = ProtocolEnvelope.request(UUID.randomUUID().toString(), operationId, action, data);
            FrameCodec.write(new WireFrame(FrameType.JSON, request.toJsonBytes()), socket.getOutputStream());
            return request;
        }

        private ProtocolEnvelope readFor(ProtocolEnvelope request) throws IOException {
            WireFrame frame = FrameCodec.read(socket.getInputStream());
            if (frame == null) {
                throw new EOFException("Expected a server response");
            }
            assertEquals(FrameType.JSON, frame.type());
            ProtocolEnvelope response = ProtocolEnvelope.fromJsonBytes(frame.payload());
            assertEquals(request.requestId(), response.requestId());
            assertEquals(request.action(), response.action());
            return response;
        }

        @Override
        public void close() throws IOException {
            socket.close();
        }
    }
}
