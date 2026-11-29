package id.nitipyuk.client.auth;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import id.nitipyuk.client.network.TcpClient;
import id.nitipyuk.client.network.TcpClientConfig;
import id.nitipyuk.shared.auth.AuthActions;
import id.nitipyuk.shared.auth.ProfileUpdate;
import id.nitipyuk.shared.auth.UserProfile;
import id.nitipyuk.shared.protocol.ProtocolEnvelope;
import id.nitipyuk.shared.protocol.ProtocolErrorCode;
import id.nitipyuk.shared.protocol.FrameType;
import java.io.IOException;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.Callable;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.Function;
import java.util.function.Supplier;
import java.util.function.Consumer;

/** Typed requests and socket lifecycle for one desktop window. All transport calls are queued off the UI thread. */
public final class AuthenticationService implements AutoCloseable {
    private final TcpClientConfig config;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Object scheduling = new Object();
    private final ThreadPoolExecutor worker = new ThreadPoolExecutor(
            1, 1, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(5), task -> {
                Thread thread = new Thread(task, "nitipyuk-auth-client");
                thread.setDaemon(true);
                return thread;
            });
    private TcpClient current;

    public AuthenticationService(TcpClientConfig config) {
        this.config = config;
    }

    public CompletableFuture<Connection> connect(ServerEndpoint endpoint) {
        return submit(() -> {
            closeCurrent();
            current = TcpClient.connect(endpoint.address(), endpoint.port(), config);
            if (closed.get()) {
                closeCurrent();
                throw new IOException("Authentication client closed");
            }
            return new Connection(current);
        });
    }

    @Override
    public void close() {
        synchronized (scheduling) {
            if (closed.compareAndSet(false, true)) {
                // Ordinary submissions always leave a queue slot for cleanup.
                worker.execute(this::closeCurrent);
                worker.shutdown();
            }
        }
    }

    private void closeCurrent() {
        if (current != null) {
            current.close();
            current = null;
        }
    }

    private <T> CompletableFuture<T> submit(Callable<T> task) {
        CompletableFuture<T> result = new CompletableFuture<>();
        synchronized (scheduling) {
            if (closed.get() || worker.getQueue().remainingCapacity() <= 1) {
                return CompletableFuture.failedFuture(new RejectedExecutionException("Authentication client unavailable"));
            }
            worker.execute(() -> {
                try {
                    if (closed.get()) {
                        throw new IOException("Authentication client closed");
                    }
                    result.complete(task.call());
                } catch (Exception failure) {
                    result.completeExceptionally(failure);
                }
            });
        }
        return result;
    }

    public final class Connection {
        private final TcpClient transport;

        private Connection(TcpClient transport) {
            this.transport = transport;
        }

        public CompletableFuture<UserProfile> register(String username, String displayName, String password) {
            return request(AuthActions.REGISTER, () -> {
                JsonObject payload = credentials(username, password);
                payload.addProperty("displayName", displayName);
                return payload;
            }, AuthenticationService::profile);
        }

        public CompletableFuture<UserProfile> login(String username, String password) {
            return request(AuthActions.LOGIN, () -> credentials(username, password), AuthenticationService::profile);
        }

        public CompletableFuture<UserProfile> getProfile() {
            return request(AuthActions.PROFILE_GET, JsonObject::new, AuthenticationService::profile);
        }

        public CompletableFuture<UserProfile> updateProfile(String displayName) {
            return request(AuthActions.PROFILE_UPDATE, () -> {
                JsonObject payload = new JsonObject();
                payload.addProperty("displayName", displayName);
                return payload;
            }, AuthenticationService::profile);
        }

        public CompletableFuture<UserProfile> updateProfile(ProfileUpdate update) {
            Objects.requireNonNull(update, "update");
            return request(AuthActions.PROFILE_UPDATE, () -> {
                JsonObject payload = new JsonObject();
                payload.addProperty("displayName", update.displayName());
                addOptional(payload, "university", update.university());
                addOptional(payload, "faculty", update.faculty());
                addOptional(payload, "department", update.department());
                addOptional(payload, "studyProgram", update.studyProgram());
                if (update.entryYear() == null) {
                    payload.add("entryYear", com.google.gson.JsonNull.INSTANCE);
                } else {
                    payload.addProperty("entryYear", update.entryYear());
                }
                addOptional(payload, "bio", update.bio());
                return payload;
            }, AuthenticationService::profile);
        }

        public CompletableFuture<Void> logout() {
            return request(AuthActions.LOGOUT, JsonObject::new, payload -> {
                JsonElement confirmed = payload.get("loggedOut");
                if (!payload.keySet().equals(Set.of("loggedOut")) || confirmed == null
                        || !confirmed.isJsonPrimitive() || !confirmed.getAsJsonPrimitive().isBoolean()
                        || !confirmed.getAsBoolean()) {
                    throw invalidReply();
                }
                return null;
            });
        }

        /** Sends a typed-order service JSON request on this session's bounded network worker. */
        public CompletableFuture<JsonObject> requestJson(String action, JsonObject payload) {
            return requestJson(action, null, payload);
        }

        /** Sends a mutation with its caller-retained idempotency key on the same bounded worker. */
        public CompletableFuture<JsonObject> requestJson(String action, String operationId, JsonObject payload) {
            Objects.requireNonNull(action, "action");
            Objects.requireNonNull(payload, "payload");
            return submit(() -> transport.request(action, operationId, payload.deepCopy()))
                    .thenCompose(response -> response)
                    .thenApply(AuthenticationService::checkedPayload);
        }

        /** Uploads one caller-retained binary operation without moving socket I/O onto the UI thread. */
        public CompletableFuture<JsonObject> requestBinaryUpload(
                String action, String operationId, JsonObject payload, byte[] content) {
            Objects.requireNonNull(action, "action");
            Objects.requireNonNull(operationId, "operationId");
            Objects.requireNonNull(payload, "payload");
            Objects.requireNonNull(content, "content");
            byte[] copy = content.clone();
            return submit(() -> transport.requestBinary(action, operationId, payload.deepCopy(), copy))
                    .thenCompose(response -> response)
                    .thenApply(AuthenticationService::checkedPayload);
        }

        /** Downloads an authorized binary response after validating its ordinary protocol envelope. */
        public CompletableFuture<BinaryDownload> requestBinaryDownload(String action, JsonObject payload) {
            Objects.requireNonNull(action, "action");
            Objects.requireNonNull(payload, "payload");
            return submit(() -> transport.requestResponseFrame(action, payload.deepCopy()))
                    .thenCompose(response -> response)
                    .thenApply(response -> {
                        ProtocolEnvelope envelope = response.envelope();
                        if (!Boolean.TRUE.equals(envelope.success())) {
                            throw new Rejected(envelope.error().code());
                        }
                        byte[] content = response.binaryContent();
                        if (response.frameType() != FrameType.BINARY || content == null) {
                            throw invalidReply();
                        }
                        return new BinaryDownload(envelope, content);
                    });
        }

        /** Installs the bounded transport event callback; the callback runs off the JavaFX thread. */
        public void setEventHandler(Consumer<ProtocolEnvelope> handler) {
            transport.setEventHandler(Objects.requireNonNull(handler, "handler"));
        }

        public CompletableFuture<Void> termination() {
            return transport.termination().copy();
        }

        public void disconnect() {
            submit(() -> {
                if (transport == current) {
                    closeCurrent();
                }
                return null;
            });
        }

        private <T> CompletableFuture<T> request(String action, Supplier<JsonObject> payload,
                Function<JsonObject, T> decode) {
            return submit(() -> transport.request(action, payload.get()))
                    .thenCompose(response -> response)
                    .thenApply(response -> decode.apply(checkedPayload(response)));
        }
    }

    public static final class Rejected extends RuntimeException {
        private final ProtocolErrorCode code;

        private Rejected(ProtocolErrorCode code) {
            super("Authentication request rejected");
            this.code = code;
        }

        public ProtocolErrorCode code() {
            return code;
        }
    }

    public record BinaryDownload(ProtocolEnvelope envelope, byte[] bytes) {
        public BinaryDownload {
            Objects.requireNonNull(envelope, "envelope");
            bytes = Objects.requireNonNull(bytes, "bytes").clone();
        }

        @Override
        public byte[] bytes() {
            return bytes.clone();
        }
    }

    private static JsonObject credentials(String username, String password) {
        JsonObject payload = new JsonObject();
        payload.addProperty("username", username);
        payload.addProperty("password", password);
        return payload;
    }

    private static JsonObject checkedPayload(ProtocolEnvelope response) {
        if (!Boolean.TRUE.equals(response.success())) {
            throw new Rejected(response.error().code());
        }
        return response.payload();
    }

    private static UserProfile profile(JsonObject wrapper) {
        JsonElement model = wrapper.get("profile");
        if (!wrapper.keySet().equals(Set.of("profile")) || model == null || !model.isJsonObject()) {
            throw invalidReply();
        }
        JsonObject profile = model.getAsJsonObject();
        if (!profile.keySet().equals(Set.of("id", "username", "displayName", "university", "faculty",
                "department", "studyProgram", "entryYear", "bio"))) {
            throw invalidReply();
        }
        try {
            String idText = string(profile, "id");
            UUID id = UUID.fromString(idText);
            String username = string(profile, "username");
            String displayName = string(profile, "displayName");
            if (!id.toString().equals(idText) || !AuthInput.username(username).equals(username)) {
                throw invalidReply();
            }
            AuthInput.displayName(displayName);
            Integer entryYear = optionalInteger(profile, "entryYear");
            return new UserProfile(id, username, displayName,
                    optionalString(profile, "university"), optionalString(profile, "faculty"),
                    optionalString(profile, "department"), optionalString(profile, "studyProgram"),
                    entryYear, optionalString(profile, "bio"));
        } catch (IllegalArgumentException ignored) {
            throw invalidReply();
        }
    }

    private static String string(JsonObject payload, String name) {
        JsonElement value = payload.get(name);
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw invalidReply();
        }
        return value.getAsString();
    }

    private static String optionalString(JsonObject payload, String name) {
        JsonElement value = payload.get(name);
        if (value == null || value.isJsonNull()) {
            return null;
        }
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw invalidReply();
        }
        return value.getAsString();
    }

    private static Integer optionalInteger(JsonObject payload, String name) {
        JsonElement value = payload.get(name);
        if (value == null || value.isJsonNull()) {
            return null;
        }
        if (!value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw invalidReply();
        }
        try {
            int parsed = Integer.parseInt(value.getAsString());
            if (!Integer.toString(parsed).equals(value.getAsString())) {
                throw invalidReply();
            }
            return parsed;
        } catch (NumberFormatException exception) {
            throw invalidReply();
        }
    }

    private static void addOptional(JsonObject payload, String key, String value) {
        if (value == null) {
            payload.add(key, com.google.gson.JsonNull.INSTANCE);
        } else {
            payload.addProperty(key, value);
        }
    }

    private static CompletionException invalidReply() {
        return new CompletionException(new IOException("Invalid authentication response"));
    }
}
