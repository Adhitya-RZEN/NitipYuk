package id.nitipyuk.server.auth;

import static id.nitipyuk.shared.auth.AuthActions.LOGIN;
import static id.nitipyuk.shared.auth.AuthActions.LOGOUT;
import static id.nitipyuk.shared.auth.AuthActions.PROFILE_GET;
import static id.nitipyuk.shared.auth.AuthActions.PROFILE_UPDATE;
import static id.nitipyuk.shared.auth.AuthActions.REGISTER;
import static id.nitipyuk.shared.protocol.ProtocolErrorCode.AUTH_RATE_LIMITED;
import static id.nitipyuk.shared.protocol.ProtocolErrorCode.AUTH_REQUIRED;
import static id.nitipyuk.shared.protocol.ProtocolErrorCode.FORBIDDEN;
import static id.nitipyuk.shared.protocol.ProtocolErrorCode.INVALID_CREDENTIALS;
import static id.nitipyuk.shared.protocol.ProtocolErrorCode.INVALID_REQUEST;
import static id.nitipyuk.shared.protocol.ProtocolErrorCode.SERVER_BUSY;
import static id.nitipyuk.shared.protocol.ProtocolErrorCode.USERNAME_TAKEN;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import id.nitipyuk.server.network.TcpRequestException;
import id.nitipyuk.server.network.TcpRequestHandler;
import id.nitipyuk.server.persistence.UserAccount;
import id.nitipyuk.server.persistence.UserAccountRepository;
import id.nitipyuk.server.persistence.UserAccountRepository.LoginAccount;
import id.nitipyuk.server.persistence.UserAccountRepository.UsernameTakenException;
import id.nitipyuk.server.security.PasswordHash;
import id.nitipyuk.server.security.PasswordHasher;
import id.nitipyuk.server.security.Session;
import id.nitipyuk.server.security.SessionRegistry;
import id.nitipyuk.shared.auth.UserProfile;
import id.nitipyuk.shared.protocol.ProtocolEnvelope;
import java.security.GeneralSecurityException;
import java.sql.SQLException;
import java.time.Clock;
import java.util.Arrays;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Semaphore;

/** Handles the WP-04 actions using server-owned account identities and socket-bound sessions. */
public final class AuthenticationRequestHandler implements TcpRequestHandler {
    static final int MAX_PASSWORD_WORK = 4;
    private static final int MAX_INPUT_LENGTH = 1_024;

    private final UserAccountRepository accounts;
    private final PasswordHasher hasher;
    private final PasswordVerifier verifier;
    private final SessionRegistry sessions;
    private final Clock clock;
    private final PasswordHash dummyHash;
    private final LoginAttemptLimiter loginAttempts = new LoginAttemptLimiter(System::nanoTime);
    private final Semaphore passwordWork = new Semaphore(MAX_PASSWORD_WORK);

    public AuthenticationRequestHandler(UserAccountRepository accounts, PasswordHasher hasher, SessionRegistry sessions)
            throws GeneralSecurityException {
        this(accounts, hasher, sessions, hasher::verify);
    }

    AuthenticationRequestHandler(UserAccountRepository accounts, PasswordHasher hasher, SessionRegistry sessions,
            PasswordVerifier verifier) throws GeneralSecurityException {
        this.accounts = Objects.requireNonNull(accounts, "accounts");
        this.hasher = Objects.requireNonNull(hasher, "hasher");
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.verifier = Objects.requireNonNull(verifier, "verifier");
        clock = Clock.systemUTC();
        // A missing account still uses a verifier with the same cost as a newly created account.
        dummyHash = hasher.hash(new char[] {'x'});
    }

    @Override
    public JsonObject handle(String sessionId, ProtocolEnvelope request) throws Exception {
        UUID connectionId = UUID.fromString(sessionId);
        if (request.operationId() != null) {
            throw invalidRequest();
        }
        JsonObject payload = request.payload();
        return switch (request.action()) {
            case REGISTER -> register(connectionId, payload);
            case LOGIN -> login(connectionId, payload);
            case LOGOUT -> logout(connectionId, payload);
            case PROFILE_GET -> getProfile(connectionId, payload);
            case PROFILE_UPDATE -> updateProfile(connectionId, payload);
            default -> throw invalidRequest();
        };
    }

    @Override
    public void connectionOpened(String sessionId) {
        sessions.openConnection(UUID.fromString(sessionId));
    }

    @Override
    public void connectionClosed(String sessionId) {
        sessions.disconnect(UUID.fromString(sessionId));
    }

    private JsonObject register(UUID connectionId, JsonObject payload)
            throws TcpRequestException, GeneralSecurityException, SQLException {
        requireFields(payload, Set.of("username", "displayName", "password"));
        requireLoggedOut(connectionId);
        String username = normalizedUsername(text(payload, "username"), false);
        String displayName = normalizedDisplayName(text(payload, "displayName"));

        String passwordText = nonEmptyPassword(payload);
        char[] password = passwordText.toCharArray();
        PasswordHash hash;
        try {
            requirePasswordCapacity();
            try {
                hash = hasher.hash(password);
            } finally {
                passwordWork.release();
            }
        } finally {
            Arrays.fill(password, '\0');
        }

        try {
            return profileResponse(accounts.create(UUID.randomUUID(), username, displayName, hash, clock.instant()));
        } catch (UsernameTakenException exception) {
            throw new TcpRequestException(USERNAME_TAKEN, "Username sudah digunakan.");
        }
    }

    private JsonObject login(UUID connectionId, JsonObject payload)
            throws TcpRequestException, GeneralSecurityException, SQLException {
        requireFields(payload, Set.of("username", "password"));
        requireLoggedOut(connectionId);
        String username = normalizedUsername(text(payload, "username"), true);
        String passwordText = nonEmptyPassword(payload);
        if (!loginAttempts.tryBegin(username)) {
            throw new TcpRequestException(AUTH_RATE_LIMITED, "Terlalu banyak percobaan masuk. Coba lagi sebentar.");
        }

        boolean failed = false;
        UserAccount user;
        char[] password = passwordText.toCharArray();
        try {
            requirePasswordCapacity();
            try {
                Optional<LoginAccount> account = accounts.findForLogin(username);
                PasswordHash hash = account.map(LoginAccount::passwordHash).orElse(dummyHash);
                boolean verified = verifier.verify(password, hash);
                if (!verified || account.isEmpty()) {
                    failed = true;
                    throw invalidCredentials();
                }
                user = account.orElseThrow().user();
            } finally {
                passwordWork.release();
            }
        } finally {
            Arrays.fill(password, '\0');
            loginAttempts.finish(username, failed);
        }

        try {
            if (sessions.issueForLiveConnection(connectionId, user.id()).isEmpty()) {
                throw authRequired();
            }
        } catch (SessionRegistry.CapacityExceededException exception) {
            throw serverBusy();
        }
        return profileResponse(user);
    }

    private JsonObject logout(UUID connectionId, JsonObject payload) throws TcpRequestException {
        requireFields(payload, Set.of());
        sessions.revoke(connectionId);
        JsonObject response = new JsonObject();
        response.addProperty("loggedOut", true);
        return response;
    }

    private JsonObject getProfile(UUID connectionId, JsonObject payload) throws TcpRequestException, SQLException {
        requireFields(payload, Set.of());
        UUID actorId = authenticatedActor(connectionId);
        return currentProfile(connectionId, accounts.findById(actorId));
    }

    private JsonObject updateProfile(UUID connectionId, JsonObject payload) throws TcpRequestException, SQLException {
        requireFields(payload, Set.of("displayName"));
        UUID actorId = authenticatedActor(connectionId);
        String displayName = normalizedDisplayName(text(payload, "displayName"));
        return currentProfile(connectionId, accounts.updateDisplayName(actorId, displayName, clock.instant()));
    }

    private JsonObject currentProfile(UUID connectionId, Optional<UserAccount> account) throws TcpRequestException {
        if (account.isEmpty()) {
            sessions.revoke(connectionId);
            throw authRequired();
        }
        return profileResponse(account.orElseThrow());
    }

    private UUID authenticatedActor(UUID connectionId) throws TcpRequestException {
        return sessions.find(connectionId).map(Session::actorId)
                .orElseThrow(AuthenticationRequestHandler::authRequired);
    }

    private void requireLoggedOut(UUID connectionId) throws TcpRequestException {
        if (sessions.contains(connectionId)) {
            throw new TcpRequestException(FORBIDDEN, "Keluar dari akun sebelum masuk atau mendaftar lagi.");
        }
    }

    private void requirePasswordCapacity() throws TcpRequestException {
        if (!passwordWork.tryAcquire()) {
            throw serverBusy();
        }
    }

    private static void requireFields(JsonObject payload, Set<String> expected) throws TcpRequestException {
        if (!payload.keySet().equals(expected)) {
            throw invalidRequest();
        }
    }

    private static String text(JsonObject payload, String key) throws TcpRequestException {
        JsonElement value = payload.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw invalidRequest();
        }
        String text = value.getAsString();
        if (text.length() > MAX_INPUT_LENGTH || text.codePoints().anyMatch(
                point -> point >= Character.MIN_SURROGATE && point <= Character.MAX_SURROGATE)) {
            throw invalidRequest();
        }
        return text;
    }

    private static String nonEmptyPassword(JsonObject payload) throws TcpRequestException {
        String value = text(payload, "password");
        if (value.isEmpty()) {
            throw invalidRequest();
        }
        return value;
    }

    private static String normalizedUsername(String value, boolean login) throws TcpRequestException {
        try {
            return UserAccountRepository.normalizeUsername(value);
        } catch (IllegalArgumentException exception) {
            throw login ? invalidCredentials() : invalidRequest();
        }
    }

    private static String normalizedDisplayName(String value) throws TcpRequestException {
        try {
            return UserAccountRepository.normalizeDisplayName(value);
        } catch (IllegalArgumentException exception) {
            throw invalidRequest();
        }
    }

    private static JsonObject profileResponse(UserAccount account) {
        UserProfile profile = new UserProfile(account.id(), account.normalizedUsername(), account.displayName());
        JsonObject profileJson = new JsonObject();
        profileJson.addProperty("id", profile.id().toString());
        profileJson.addProperty("username", profile.username());
        profileJson.addProperty("displayName", profile.displayName());
        JsonObject response = new JsonObject();
        response.add("profile", profileJson);
        return response;
    }

    private static TcpRequestException invalidRequest() {
        return new TcpRequestException(INVALID_REQUEST, "Periksa kembali informasi yang diisi.");
    }

    private static TcpRequestException invalidCredentials() {
        return new TcpRequestException(INVALID_CREDENTIALS, "Username atau password tidak sesuai.");
    }

    private static TcpRequestException authRequired() {
        return new TcpRequestException(AUTH_REQUIRED, "Masuk untuk melanjutkan.");
    }

    private static TcpRequestException serverBusy() {
        return new TcpRequestException(SERVER_BUSY, "Server sedang sibuk. Coba lagi sebentar.");
    }

    @FunctionalInterface
    interface PasswordVerifier {
        boolean verify(char[] password, PasswordHash hash) throws GeneralSecurityException;
    }
}
