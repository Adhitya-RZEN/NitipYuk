package id.nitipyuk.server.network;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import id.nitipyuk.server.attachment.AttachmentService;
import id.nitipyuk.server.auth.AuthenticationRequestHandler;
import id.nitipyuk.server.messaging.MessagingService;
import id.nitipyuk.server.order.BudgetRequestHandler;
import id.nitipyuk.server.order.BudgetService;
import id.nitipyuk.server.order.OrderRequestHandler;
import id.nitipyuk.server.order.OrderService;
import id.nitipyuk.server.persistence.IdempotencyStore;
import id.nitipyuk.server.persistence.SqliteDatabase;
import id.nitipyuk.server.persistence.UserAccountRepository;
import id.nitipyuk.server.persistence.WriteCoordinator;
import id.nitipyuk.server.security.PasswordHasher;
import id.nitipyuk.server.security.SessionRegistry;
import id.nitipyuk.shared.auth.AuthActions;
import id.nitipyuk.shared.order.OrderActions;
import id.nitipyuk.shared.protocol.FrameCodec;
import id.nitipyuk.shared.protocol.FrameType;
import id.nitipyuk.shared.protocol.MessageType;
import id.nitipyuk.shared.protocol.P1Actions;
import id.nitipyuk.shared.protocol.ProtocolEnvelope;
import id.nitipyuk.shared.protocol.ProtocolErrorCode;
import id.nitipyuk.shared.protocol.WireFrame;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.time.Duration;
import java.util.Arrays;
import java.util.List;
import java.util.Random;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.BlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

/** Real V1 frame path from independent authenticated TCP sessions through SQLite. */
@Timeout(90)
class P1TcpIntegrationTest {
    private static final String PASSWORD = "synthetic-M4-password";
    private static final String PRIVATE_ADDRESS = "Synthetic residence, Block 3";

    @TempDir
    Path temporaryDirectory;

    @Test
    void threeAuthenticatedSessionsCompleteChatBudgetReceiptAndReconnectLifecycle() throws Exception {
        try (Fixture fixture = new Fixture(temporaryDirectory.resolve("p1-lifecycle.sqlite"));
                Peer requester = fixture.peer(); Peer runner = fixture.peer(); Peer outsider = fixture.peer()) {
            UUID requesterId = requester.register("requester", "Mira Peminta");
            UUID runnerId = runner.register("runner", "Ardi Runner");
            outsider.register("outsider", "Sari Pengamat");
            requester.login("requester");
            runner.login("runner");
            outsider.login("outsider");

            JsonObject order = new JsonObject();
            order.addProperty("title", "Air mineral dari kantin");
            order.addProperty("details", "Botol 600 ml untuk kelas pagi");
            order.addProperty("purchaseLocation", "Kantin Utara kampus");
            order.addProperty("privateDeliveryAddress", PRIVATE_ADDRESS);
            order.addProperty("notes", "Titip di meja kelas");
            order.addProperty("budgetMinor", 10_000);
            order.addProperty("feeMinor", 2_000);
            order.addProperty("deadlineMs", System.currentTimeMillis() + 60_000);
            JsonObject created = requester.success(OrderActions.ORDER_CREATE, UUID.randomUUID(), order);
            UUID orderId = UUID.fromString(created.get("orderId").getAsString());
            assertEquals(1, created.get("version").getAsLong());

            JsonObject accept = idAndVersion(orderId, 1);
            JsonObject accepted = runner.success(OrderActions.ORDER_ACCEPT, UUID.randomUUID(), accept);
            assertEquals("ACCEPTED", accepted.get("status").getAsString());
            runner.success(OrderActions.ORDER_TRANSITION, UUID.randomUUID(),
                    transition(orderId, 2, "PURCHASING", null));

            JsonObject proposal = new JsonObject();
            proposal.addProperty("orderId", orderId.toString());
            proposal.addProperty("expectedVersion", 3);
            proposal.addProperty("proposedBudgetMinor", 15_000);
            JsonObject proposed = runner.success(P1Actions.BUDGET_PROPOSE, UUID.randomUUID(), proposal);
            UUID budgetRequestId = UUID.fromString(proposed.get("budgetRequestId").getAsString());
            assertEquals(4, proposed.get("version").getAsLong());
            JsonObject pendingBudget = requester.success(P1Actions.BUDGET_GET, null, id(orderId));
            assertEquals(10_000, pendingBudget.get("budgetMinor").getAsLong(),
                    "pending proposal must not alter the active approved budget");
            assertEquals("PENDING", pendingBudget.getAsJsonObject("request").get("state").getAsString());

            JsonObject decision = new JsonObject();
            decision.addProperty("orderId", orderId.toString());
            decision.addProperty("budgetRequestId", budgetRequestId.toString());
            decision.addProperty("expectedVersion", 4);
            decision.addProperty("expectedRequestVersion", 1);
            decision.addProperty("decision", "APPROVE");
            JsonObject approved = requester.success(P1Actions.BUDGET_DECIDE, UUID.randomUUID(), decision);
            assertEquals(15_000, approved.get("budgetMinor").getAsLong());
            assertEquals(5, approved.get("version").getAsLong());

            JsonObject chat = new JsonObject();
            chat.addProperty("orderId", orderId.toString());
            chat.addProperty("text", "Saya tiba lima menit lagi di Kantin Utara.");
            UUID chatOperation = UUID.randomUUID();
            long pushStartedAt = System.nanoTime();
            CompletableFuture<ResponseFrame> messageResponse = requester.requestFrame(
                    P1Actions.MESSAGE_SEND, chatOperation, chat, FrameType.JSON, null);
            ProtocolEnvelope pushedMessage = runner.awaitEvent("MESSAGE_CREATED");
            long pushLatencyMillis = TimeUnit.NANOSECONDS.toMillis(System.nanoTime() - pushStartedAt);
            assertTrue(pushLatencyMillis < 2_000, "local push hint should arrive within the configured two-second target");
            System.out.println("M4 participant MESSAGE_CREATED loopback push latency: " + pushLatencyMillis + " ms");
            ProtocolEnvelope messageEnvelope = messageResponse.get(10, TimeUnit.SECONDS).envelope();
            assertTrue(messageEnvelope.success());
            JsonObject sent = messageEnvelope.payload();
            UUID messageId = UUID.fromString(sent.getAsJsonObject("message").get("id").getAsString());
            assertEquals(messageId.toString(), pushedMessage.payload().get("id").getAsString());
            assertFalse(pushedMessage.payload().toString().contains(PRIVATE_ADDRESS));
            assertNull(outsider.pollEvent(Duration.ofMillis(250)), "an outsider must not receive private chat events");
            assertEquals(1, requester.success(P1Actions.MESSAGE_LIST, null, page(orderId, 0, 4))
                    .getAsJsonArray("messages").size());
            assertError(outsider.request(P1Actions.MESSAGE_LIST, null, page(orderId, 0, 4)),
                    ProtocolErrorCode.NOT_FOUND);
            JsonObject replay = requester.success(P1Actions.MESSAGE_SEND, chatOperation, chat);
            assertEquals(messageId.toString(), replay.getAsJsonObject("message").get("id").getAsString());
            assertEquals(1, fixture.scalar("SELECT COUNT(*) FROM messages WHERE order_id = ?", orderId));

            byte[] receiptBytes = binaryReceiptFixture();
            JsonObject upload = new JsonObject();
            upload.addProperty("orderId", orderId.toString());
            upload.addProperty("size", receiptBytes.length);
            upload.addProperty("contentType", "image/png");
            upload.addProperty("sha256", sha256(receiptBytes));
            JsonObject uploadResult = runner.successBinaryUpload(UUID.randomUUID(), upload, receiptBytes);
            UUID attachmentId = UUID.fromString(uploadResult.get("attachmentId").getAsString());
            ProtocolEnvelope available = requester.awaitEvent("ATTACHMENT_AVAILABLE");
            assertEquals(attachmentId.toString(), available.payload().get("attachmentId").getAsString());
            assertFalse(available.payload().has("sha256"));
            assertError(outsider.request(P1Actions.ATTACHMENT_DOWNLOAD, null, id(orderId)),
                    ProtocolErrorCode.NOT_FOUND);

            var download = requester.download(id(orderId));
            assertTrue(download.envelope().success());
            assertEquals(FrameType.BINARY, download.frameType());
            assertEquals(attachmentId.toString(), download.envelope().payload().get("attachmentId").getAsString());
            assertArrayEquals(receiptBytes, download.binaryContent());
            assertArrayEquals(receiptBytes, fixture.blob(orderId));

            try (Socket slowReader = authenticatedNonReadingSocket(fixture.server.localPort(), "requester")) {
                awaitSessionCount(fixture, 4, Duration.ofSeconds(2));
                JsonObject slowDownload = id(orderId);
                ProtocolEnvelope request = ProtocolEnvelope.request(UUID.randomUUID().toString(), null,
                        P1Actions.ATTACHMENT_DOWNLOAD, slowDownload);
                FrameCodec.write(new WireFrame(FrameType.JSON, request.toJsonBytes()), slowReader.getOutputStream());
                assertTrue(awaitSessionCount(fixture, 3, Duration.ofSeconds(5)),
                        "a reader that does not consume a multi-megabyte binary frame must be closed at the write deadline");
                requester.success("PING", null, new JsonObject());
            }

            JsonObject notifications = requester.success(P1Actions.NOTIFICATION_LIST, null, page(null, 0, 10));
            Set<String> kinds = notificationKinds(notifications);
            assertTrue(kinds.containsAll(Set.of("MESSAGE", "RECEIPT", "BUDGET", "ORDER_STATUS")));
            assertFalse(notifications.toString().contains(PRIVATE_ADDRESS));
            assertEquals(requesterId, fixture.actorFor("requester"));
            assertEquals(runnerId, fixture.actorFor("runner"));
            assertEquals(15_000, fixture.scalar("SELECT budget_minor FROM orders WHERE id = ?", orderId));

            requester.close();
            assertTrue(requester.awaitStopped());
            try (Peer reconnected = fixture.peer()) {
                reconnected.login("requester");
                JsonObject afterReconnect = reconnected.success(P1Actions.MESSAGE_LIST, null, page(orderId, 0, 4));
                assertEquals(messageId.toString(), afterReconnect.getAsJsonArray("messages").get(0)
                        .getAsJsonObject().get("id").getAsString());
                JsonObject recoveredBudget = reconnected.success(P1Actions.BUDGET_GET, null, id(orderId));
                assertEquals(15_000, recoveredBudget.get("budgetMinor").getAsLong());
                assertEquals("APPROVED", recoveredBudget.getAsJsonObject("request").get("state").getAsString());
                JsonObject recoveredNotifications = reconnected.success(P1Actions.NOTIFICATION_LIST, null,
                        page(null, 0, 10));
                assertTrue(notificationKinds(recoveredNotifications)
                                .containsAll(Set.of("MESSAGE", "RECEIPT", "BUDGET", "ORDER_STATUS")),
                        "persisted notification history must be fetchable after reconnect");
                assertFalse(recoveredNotifications.toString().contains(PRIVATE_ADDRESS));
                assertTrue(fixture.sessionCount() >= 2, "other authenticated sessions remain isolated on reconnect");
            }
            assertEquals(1, fixture.scalar("SELECT COUNT(*) FROM attachments WHERE order_id = ?", orderId));
            assertEquals(1, fixture.scalar("SELECT COUNT(*) FROM messages WHERE order_id = ?", orderId));
            assertEquals(1, fixture.scalar("SELECT COUNT(*) FROM budget_requests WHERE order_id = ?", orderId));
        }
    }

    @Test
    void interruptedBinaryReceiptFrameLeavesNoAttachmentOrIdempotencyRecord() throws Exception {
        try (Fixture fixture = new Fixture(temporaryDirectory.resolve("p1-interrupted-upload.sqlite"));
                Peer requester = fixture.peer(); Peer runner = fixture.peer()) {
            requester.register("interrupt.requester", "Mira Peminta");
            runner.register("interrupt.runner", "Ardi Runner");
            requester.login("interrupt.requester");
            runner.login("interrupt.runner");

            JsonObject draft = new JsonObject();
            draft.addProperty("title", "Sarapan sintetis sebelum kelas");
            draft.addProperty("details", "Roti untuk uji transfer terputus");
            draft.addProperty("purchaseLocation", "Kantin Utara kampus");
            draft.addProperty("privateDeliveryAddress", "Alamat sintetis uji transfer");
            draft.addProperty("notes", "Data lokal otomatis");
            draft.addProperty("budgetMinor", 20_000);
            draft.addProperty("feeMinor", 2_000);
            draft.addProperty("deadlineMs", System.currentTimeMillis() + 60_000);
            JsonObject created = requester.success(OrderActions.ORDER_CREATE, UUID.randomUUID(), draft);
            UUID orderId = UUID.fromString(created.get("orderId").getAsString());
            runner.success(OrderActions.ORDER_ACCEPT, UUID.randomUUID(), idAndVersion(orderId, 1));
            runner.success(OrderActions.ORDER_TRANSITION, UUID.randomUUID(),
                    transition(orderId, 2, "PURCHASING", null));

            byte[] content = smallReceiptFixture();
            UUID operationId = UUID.randomUUID();
            JsonObject metadata = new JsonObject();
            metadata.addProperty("orderId", orderId.toString());
            metadata.addProperty("size", content.length);
            metadata.addProperty("contentType", "image/png");
            metadata.addProperty("sha256", sha256(content));
            runner.sendInterruptedBinaryUpload(operationId, metadata, content, 8);

            assertTrue(awaitSessionCount(fixture, 1, Duration.ofSeconds(5)),
                    "the TCP server must clean up the session after receiving an incomplete binary frame");
            assertTrue(runner.awaitStopped(), "the client reader must stop after the disconnected upload");
            assertEquals(0, fixture.scalar("SELECT COUNT(*) FROM attachments WHERE order_id = ?", orderId));
            assertEquals(0, fixture.scalar(
                    "SELECT COUNT(*) FROM processed_operations WHERE action = 'ATTACHMENT_UPLOAD' AND operation_id = ?",
                    operationId));
        }
    }

    private static JsonObject id(UUID id) {
        JsonObject result = new JsonObject();
        if (id != null) result.addProperty("orderId", id.toString());
        return result;
    }

    private static JsonObject idAndVersion(UUID id, long version) {
        JsonObject result = id(id);
        result.addProperty("expectedVersion", version);
        return result;
    }

    private static JsonObject transition(UUID id, long version, String target, Long actualCost) {
        JsonObject result = idAndVersion(id, version);
        result.addProperty("targetStatus", target);
        if (actualCost != null) result.addProperty("actualCostMinor", actualCost);
        return result;
    }

    private static JsonObject page(UUID orderId, int page, int pageSize) {
        JsonObject result = new JsonObject();
        if (orderId != null) result.addProperty("orderId", orderId.toString());
        result.addProperty("page", page);
        result.addProperty("pageSize", pageSize);
        return result;
    }

    private static byte[] binaryReceiptFixture() throws Exception {
        BufferedImage image = new BufferedImage(1024, 1024, BufferedImage.TYPE_INT_RGB);
        Random random = new Random(42);
        for (int y = 0; y < image.getHeight(); y++) {
            for (int x = 0; x < image.getWidth(); x++) {
                image.setRGB(x, y, random.nextInt(1 << 24));
            }
        }
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", bytes));
        assertTrue(bytes.size() > 1_000_000, "fixture must create TCP back-pressure for a stopped reader");
        return bytes.toByteArray();
    }

    private static byte[] smallReceiptFixture() throws IOException {
        BufferedImage image = new BufferedImage(8, 8, BufferedImage.TYPE_INT_RGB);
        image.setRGB(4, 4, java.awt.Color.MAGENTA.getRGB());
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        assertTrue(ImageIO.write(image, "png", bytes));
        return bytes.toByteArray();
    }

    private static Socket authenticatedNonReadingSocket(int port, String username) throws Exception {
        Socket socket = new Socket();
        socket.setReceiveBufferSize(1024);
        try {
            socket.connect(new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), port), 2_000);
            socket.setSoTimeout(5_000);
            JsonObject hello = new JsonObject();
            hello.addProperty("protocolVersion", 1);
            ProtocolEnvelope helloRequest = ProtocolEnvelope.request(UUID.randomUUID().toString(), null, "HELLO", hello);
            FrameCodec.write(new WireFrame(FrameType.JSON, helloRequest.toJsonBytes()), socket.getOutputStream());
            assertTrue(readRawResponse(socket).success());
            JsonObject credentials = new JsonObject();
            credentials.addProperty("username", username);
            credentials.addProperty("password", PASSWORD);
            ProtocolEnvelope login = ProtocolEnvelope.request(UUID.randomUUID().toString(), null,
                    AuthActions.LOGIN, credentials);
            FrameCodec.write(new WireFrame(FrameType.JSON, login.toJsonBytes()), socket.getOutputStream());
            assertTrue(readRawResponse(socket).success());
            return socket;
        } catch (Exception failure) {
            socket.close();
            throw failure;
        }
    }

    private static ProtocolEnvelope readRawResponse(Socket socket) throws Exception {
        var frame = FrameCodec.read(socket.getInputStream());
        assertTrue(frame != null && frame.type() == FrameType.JSON);
        return ProtocolEnvelope.fromJsonBytes(frame.payload());
    }

    private static boolean awaitSessionCount(Fixture fixture, int expected, Duration timeout) throws InterruptedException {
        long end = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < end) {
            if (fixture.activeSessionCount() == expected) return true;
            Thread.sleep(10);
        }
        return fixture.activeSessionCount() == expected;
    }

    private static String sha256(byte[] bytes) throws Exception {
        return java.util.HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
    }

    private static void assertError(ProtocolEnvelope response, ProtocolErrorCode code) {
        assertFalse(response.success());
        assertEquals(code, response.error().code());
    }

    private static Set<String> notificationKinds(JsonObject notifications) {
        return Set.copyOf(Arrays.stream(notifications.getAsJsonArray("notifications").asList()
                .toArray(com.google.gson.JsonElement[]::new))
                .map(item -> item.getAsJsonObject().get("kind").getAsString()).toList());
    }

    private static final class Fixture implements AutoCloseable {
        private final SqliteDatabase database;
        private final SessionRegistry sessions;
        private final TcpServer server;
        private final List<UUID> actors = new java.util.concurrent.CopyOnWriteArrayList<>();

        private Fixture(Path databasePath) throws Exception {
            database = new SqliteDatabase(databasePath);
            WriteCoordinator writes = new WriteCoordinator(database);
            IdempotencyStore operations = new IdempotencyStore(writes);
            UserAccountRepository accounts = new UserAccountRepository(database, writes);
            TcpServerConfig defaults = TcpServerConfig.defaults();
            TcpServerConfig config = new TcpServerConfig(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), 0,
                    8, defaults.idleReadTimeout(), defaults.maxFrameDuration(), Duration.ofSeconds(1),
                    defaults.maxOutboundMessages(), defaults.maxOutboundBytes());
            sessions = new SessionRegistry(Duration.ofHours(12), config.maxSessions(), java.time.Clock.systemUTC());
            AuthenticationRequestHandler authentication = new AuthenticationRequestHandler(
                    accounts, new PasswordHasher(), sessions);
            SessionEventPublisher eventPublisher = new SessionEventPublisher(database, sessions);
            OrderService orders = new OrderService(database, writes, operations);
            BudgetRequestHandler budgets = new BudgetRequestHandler(
                    new BudgetService(database, writes, operations), sessions, eventPublisher::publishBudgetChanged);
            P1RequestHandler p1 = new P1RequestHandler(new MessagingService(database, writes, operations),
                    new AttachmentService(database, writes, operations), budgets, sessions, eventPublisher);
            ApplicationRequestHandler router = new ApplicationRequestHandler(authentication,
                    new OrderRequestHandler(orders, sessions, eventPublisher::publishOrderChanged), p1);
            server = new TcpServer(config, ApplicationRequestHandler.ALL_ACTIONS, router);
            server.start();
            eventPublisher.attach(server);
        }

        private Peer peer() throws Exception {
            return new Peer(this, server.localPort());
        }

        private UUID actorFor(String username) throws Exception {
            for (UUID actor : actors) {
                try (var connection = database.openConnection(); var statement = connection.prepareStatement(
                        "SELECT id FROM users WHERE username_norm = ?")) {
                    statement.setString(1, username);
                    try (var result = statement.executeQuery()) {
                        if (result.next()) return UUID.fromString(result.getString(1));
                    }
                }
            }
            return null;
        }

        private long scalar(String sql, UUID id) throws Exception {
            try (var connection = database.openConnection(); var statement = connection.prepareStatement(sql)) {
                statement.setString(1, id.toString());
                try (var result = statement.executeQuery()) {
                    assertTrue(result.next());
                    return result.getLong(1);
                }
            }
        }

        private byte[] blob(UUID orderId) throws Exception {
            try (var connection = database.openConnection(); var statement = connection.prepareStatement(
                    "SELECT content FROM attachments WHERE order_id = ?")) {
                statement.setString(1, orderId.toString());
                try (var result = statement.executeQuery()) {
                    assertTrue(result.next());
                    return result.getBytes(1);
                }
            }
        }

        private int sessionCount() { return sessions.size(); }
        private int activeSessionCount() { return server.activeSessionCount(); }

        @Override
        public void close() {
            server.close();
        }
    }

    private static final class Peer implements AutoCloseable {
        private final Fixture fixture;
        private final BlockingQueue<ProtocolEnvelope> events = new LinkedBlockingQueue<>();
        private final Socket socket = new Socket();
        private final InputStream input;
        private final OutputStream output;
        private final Object writeLock = new Object();
        private final ConcurrentHashMap<String, CompletableFuture<ResponseFrame>> pending = new ConcurrentHashMap<>();
        private final Thread reader;

        private Peer(Fixture fixture, int port) throws Exception {
            this.fixture = fixture;
            socket.connect(new InetSocketAddress(InetAddress.getByAddress(new byte[] {127, 0, 0, 1}), port), 2_000);
            socket.setTcpNoDelay(true);
            socket.setSoTimeout(60_000);
            input = socket.getInputStream();
            output = socket.getOutputStream();
            JsonObject hello = new JsonObject();
            hello.addProperty("protocolVersion", 1);
            sendRaw(ProtocolEnvelope.request(UUID.randomUUID().toString(), null, "HELLO", hello),
                    FrameType.JSON, null);
            var helloFrame = FrameCodec.read(input);
            if (helloFrame == null || helloFrame.type() != FrameType.JSON) {
                throw new IOException("Missing V1 TCP hello response");
            }
            ProtocolEnvelope helloResponse = ProtocolEnvelope.fromJsonBytes(helloFrame.payload());
            if (!Boolean.TRUE.equals(helloResponse.success())) {
                throw new IOException("V1 TCP hello was rejected");
            }
            reader = new Thread(this::readResponses, "m4-p1-test-reader");
            reader.setDaemon(true);
            reader.start();
        }

        private UUID register(String username, String displayName) throws Exception {
            JsonObject payload = new JsonObject();
            payload.addProperty("username", username);
            payload.addProperty("displayName", displayName);
            payload.addProperty("password", PASSWORD);
            JsonObject profile = success(AuthActions.REGISTER, null, payload).getAsJsonObject("profile");
            UUID actor = UUID.fromString(profile.get("id").getAsString());
            fixture.actors.add(actor);
            return actor;
        }

        private void login(String username) throws Exception {
            JsonObject payload = new JsonObject();
            payload.addProperty("username", username);
            payload.addProperty("password", PASSWORD);
            success(AuthActions.LOGIN, null, payload);
        }

        private JsonObject success(String action, UUID operationId, JsonObject payload) throws Exception {
            ProtocolEnvelope response = request(action, operationId, payload);
            if (!Boolean.TRUE.equals(response.success())) {
                throw new AssertionError(action + " rejected: " + response.error().code());
            }
            return response.payload();
        }

        private ProtocolEnvelope request(String action, UUID operationId, JsonObject payload) throws Exception {
            return requestFrame(action, operationId, payload, FrameType.JSON, null)
                    .get(10, TimeUnit.SECONDS).envelope();
        }

        private JsonObject successBinaryUpload(UUID operationId, JsonObject payload, byte[] content) throws Exception {
            ProtocolEnvelope response = requestFrame(P1Actions.ATTACHMENT_UPLOAD,
                    operationId, payload, FrameType.BINARY, content).get(20, TimeUnit.SECONDS).envelope();
            if (!Boolean.TRUE.equals(response.success())) {
                throw new AssertionError("ATTACHMENT_UPLOAD rejected: " + response.error().code());
            }
            return response.payload();
        }

        private void sendInterruptedBinaryUpload(
                UUID operationId, JsonObject payload, byte[] content, int partialContentLength) throws IOException {
            ProtocolEnvelope request = ProtocolEnvelope.request(UUID.randomUUID().toString(),
                    operationId.toString(), P1Actions.ATTACHMENT_UPLOAD, payload);
            byte[] metadata = request.toJsonBytes();
            byte[] binaryPayload = FrameCodec.encodeBinaryPayload(metadata, content);
            ByteArrayOutputStream encoded = new ByteArrayOutputStream();
            FrameCodec.write(new WireFrame(FrameType.BINARY, binaryPayload), encoded);
            byte[] completeFrame = encoded.toByteArray();
            int partialLength = 5 + Integer.BYTES + metadata.length + Math.min(partialContentLength, content.length - 1);
            if (partialLength >= completeFrame.length) {
                throw new IllegalArgumentException("Interrupted frame prefix must omit receipt bytes");
            }
            synchronized (writeLock) {
                output.write(completeFrame, 0, partialLength);
                output.flush();
            }
            socket.close();
        }

        private BinaryResult download(JsonObject payload) throws Exception {
            ResponseFrame response = requestFrame(P1Actions.ATTACHMENT_DOWNLOAD, null, payload,
                    FrameType.JSON, null).get(20, TimeUnit.SECONDS);
            return new BinaryResult(response.envelope(), response.frameType(), response.binaryContent());
        }

        private CompletableFuture<ResponseFrame> requestFrame(
                String action, UUID operationId, JsonObject payload, FrameType type, byte[] content) throws Exception {
            ProtocolEnvelope request = ProtocolEnvelope.request(UUID.randomUUID().toString(),
                    operationId == null ? null : operationId.toString(), action, payload);
            CompletableFuture<ResponseFrame> result = new CompletableFuture<>();
            pending.put(request.requestId(), result);
            try {
                sendRaw(request, type, content);
            } catch (Exception failure) {
                pending.remove(request.requestId(), result);
                throw failure;
            }
            return result;
        }

        private void sendRaw(ProtocolEnvelope request, FrameType type, byte[] content) throws IOException {
            byte[] metadata = request.toJsonBytes();
            byte[] payload = type == FrameType.JSON ? metadata
                    : FrameCodec.encodeBinaryPayload(metadata, content == null ? new byte[0] : content);
            synchronized (writeLock) {
                FrameCodec.write(new WireFrame(type, payload), output);
            }
        }

        private void readResponses() {
            try {
                while (!socket.isClosed()) {
                    var frame = FrameCodec.read(input);
                    if (frame == null) break;
                    ProtocolEnvelope envelope;
                    byte[] content = null;
                    if (frame.type() == FrameType.BINARY) {
                        var binary = FrameCodec.decodeBinaryPayload(frame);
                        envelope = ProtocolEnvelope.fromJsonBytes(binary.metadata());
                        content = binary.content();
                    } else {
                        envelope = ProtocolEnvelope.fromJsonBytes(frame.payload());
                    }
                    if (envelope.type() == MessageType.EVENT) {
                        events.offer(envelope);
                    } else if (envelope.type() == MessageType.RESPONSE) {
                        CompletableFuture<ResponseFrame> response = pending.remove(envelope.requestId());
                        if (response == null) throw new IOException("Response has no outstanding request");
                        response.complete(new ResponseFrame(envelope, frame.type(), content));
                    } else {
                        throw new IOException("Unexpected server request frame");
                    }
                }
            } catch (IOException | RuntimeException failure) {
                pending.values().forEach(future -> future.completeExceptionally(failure));
                pending.clear();
            }
        }

        private ProtocolEnvelope awaitEvent(String type) throws Exception {
            long end = System.nanoTime() + TimeUnit.SECONDS.toNanos(5);
            while (System.nanoTime() < end) {
                ProtocolEnvelope event = events.poll(200, TimeUnit.MILLISECONDS);
                if (event != null && type.equals(event.event())) return event;
            }
            throw new AssertionError("Did not receive the expected " + type + " event");
        }

        private ProtocolEnvelope pollEvent(Duration timeout) throws Exception {
            long end = System.nanoTime() + timeout.toNanos();
            while (System.nanoTime() < end) {
                ProtocolEnvelope event = events.poll(Math.min(50, Math.max(1,
                        TimeUnit.NANOSECONDS.toMillis(end - System.nanoTime()))), TimeUnit.MILLISECONDS);
                if (event == null) return null;
                if ("MESSAGE_CREATED".equals(event.event())) return event;
            }
            return null;
        }

        private boolean awaitStopped() throws Exception {
            reader.join(Duration.ofSeconds(2).toMillis());
            return !reader.isAlive();
        }

        @Override
        public void close() throws Exception {
            socket.close();
            reader.join(Duration.ofSeconds(2).toMillis());
            assertFalse(reader.isAlive());
        }
    }

    private record ResponseFrame(ProtocolEnvelope envelope, FrameType frameType, byte[] binaryContent) { }
    private record BinaryResult(ProtocolEnvelope envelope, FrameType frameType, byte[] binaryContent) { }
}
