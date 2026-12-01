package id.nitipyuk.server.network;

import com.google.gson.JsonObject;
import id.nitipyuk.shared.protocol.FrameCodec;
import id.nitipyuk.shared.protocol.FrameType;
import id.nitipyuk.shared.protocol.ProtocolEnvelope;
import id.nitipyuk.shared.protocol.ProtocolErrorCode;
import id.nitipyuk.shared.protocol.WireFrame;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.BooleanSupplier;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TcpServerTest {
    private static final InetAddress LOOPBACK = InetAddress.getLoopbackAddress();

    @Test
    void performsHelloPingAndAllowlistedDispatchOverRealTcp() throws Exception {
        try (TcpServer server = startServer(4, Duration.ofSeconds(1), Set.of("ECHO"), (session, request) -> {
            JsonObject result = request.payload();
            result.addProperty("sessionId", session);
            return result;
        })) {
            try (var client = TcpClientForTest.connect(server.localPort())) {
                JsonObject empty = new JsonObject();
                assertTrue(client.request("PING", empty).success());
                JsonObject body = new JsonObject();
                body.addProperty("message", "synthetic");
                ProtocolEnvelope response = client.request("ECHO", body);
                assertTrue(response.success());
                assertEquals("synthetic", response.payload().get("message").getAsString());
                assertNotNull(response.payload().get("sessionId"));
            }
        }
    }

    @Test
    void readsSplitFramesAndCoalescedRequestsOnTheSocketStream() throws Exception {
        try (TcpServer server = startServer(2, Duration.ofSeconds(1), Set.of(), (session, request) -> new JsonObject());
                Socket socket = new Socket(LOOPBACK, server.localPort())) {
            socket.setSoTimeout(2000);
            ProtocolEnvelope hello = TcpServerTest.request("HELLO", json("protocolVersion", 1));
            ProtocolEnvelope ping = request("PING", new JsonObject());
            byte[] helloFrame = encode(hello);
            byte[] pingFrame = encode(ping);
            ByteArrayOutputStream together = new ByteArrayOutputStream();
            together.write(helloFrame, 2, helloFrame.length - 2);
            together.write(pingFrame);

            socket.getOutputStream().write(helloFrame, 0, 2);
            socket.getOutputStream().flush();
            socket.getOutputStream().write(together.toByteArray());
            socket.getOutputStream().flush();

            ProtocolEnvelope helloResponse = readEnvelope(socket);
            ProtocolEnvelope pingResponse = readEnvelope(socket);
            assertEquals("HELLO", helloResponse.action());
            assertEquals("PING", pingResponse.action());
            assertEquals(ping.requestId(), pingResponse.requestId());
        }
    }

    @Test
    void malformedFramesCloseOnlyTheirSessionAndListenerStillServesClients() throws Exception {
        List<byte[]> malformed = List.of(
                ByteBuffer.allocate(4).putInt(-1).array(),
                ByteBuffer.allocate(5).putInt(1).put((byte) 0x7f).array(),
                ByteBuffer.allocate(5).putInt(FrameCodec.MAX_JSON_PAYLOAD_BYTES + 2).put(FrameType.JSON.code()).array(),
                new byte[] {0, 0},
                ByteBuffer.allocate(6).putInt(4).put(FrameType.JSON.code()).put((byte) '{').array(),
                encodeRaw(new byte[] {(byte) 0xff}),
                encodeRaw("{".getBytes(StandardCharsets.UTF_8)));

        try (TcpServer server = startServer(4, Duration.ofSeconds(1), Set.of(), (session, request) -> new JsonObject())) {
            for (byte[] bytes : malformed) {
                try (Socket socket = new Socket(LOOPBACK, server.localPort())) {
                    socket.setSoTimeout(1500);
                    socket.getOutputStream().write(bytes);
                    socket.getOutputStream().flush();
                    socket.shutdownOutput();
                    assertEquals(-1, socket.getInputStream().read());
                }
                await(() -> server.activeSessionCount() == 0, Duration.ofSeconds(1));
            }

            try (var client = TcpClientForTest.connect(server.localPort())) {
                assertTrue(client.request("PING", new JsonObject()).success());
            }
        }
    }

    @Test
    void reportsUnsupportedHelloVersionThenClosesThatSocket() throws Exception {
        try (TcpServer server = startServer(2, Duration.ofSeconds(1), Set.of(), (session, request) -> new JsonObject());
                Socket socket = new Socket(LOOPBACK, server.localPort())) {
            socket.setSoTimeout(2000);
            send(socket, request("HELLO", json("protocolVersion", 2)));
            ProtocolEnvelope response = readEnvelope(socket);
            assertFalse(response.success());
            assertEquals(ProtocolErrorCode.UNSUPPORTED_VERSION, response.error().code());
            assertEquals(-1, socket.getInputStream().read());
        }
    }

    @Test
    void servesTwelveConcurrentSessionsWithoutUnboundedWorkers() throws Exception {
        int clients = 12;
        CyclicBarrier allHandlersEntered = new CyclicBarrier(clients);
        try (TcpServer server = startServer(clients, Duration.ofSeconds(2), Set.of("BARRIER"), (session, request) -> {
            allHandlersEntered.await(2, TimeUnit.SECONDS);
            return json("ok", true);
        })) {
            List<TcpClientForTest> active = new ArrayList<>();
            try {
                for (int index = 0; index < clients; index++) {
                    active.add(TcpClientForTest.connect(server.localPort()));
                }
                await(() -> server.activeSessionCount() == clients, Duration.ofSeconds(2));
                // Every blocking caller must run so all twelve requests can reach the server barrier.
                try (var callers = Executors.newFixedThreadPool(clients)) {
                    List<java.util.concurrent.CompletableFuture<ProtocolEnvelope>> replies = active.stream()
                            .map(client -> client.requestAsync("BARRIER", new JsonObject(), callers))
                            .toList();
                    for (var reply : replies) {
                        assertTrue(reply.get(3, TimeUnit.SECONDS).success());
                    }
                }
            } finally {
                active.forEach(TcpClientForTest::close);
            }
            await(() -> server.activeSessionCount() == 0, Duration.ofSeconds(2));
        }
    }

    @Test
    void closesPartialFrameAtItsAbsoluteDeadlineAndReclaimsCapacity() throws Exception {
        try (TcpServer server = startServer(1, Duration.ofMillis(350), Set.of(), (session, request) -> new JsonObject());
                Socket slow = new Socket(LOOPBACK, server.localPort())) {
            slow.setSoTimeout(1500);
            await(() -> server.activeSessionCount() == 1, Duration.ofSeconds(1));
            slow.getOutputStream().write(new byte[] {0, 0});
            slow.getOutputStream().flush();
            assertEquals(-1, slow.getInputStream().read());
            await(() -> server.activeSessionCount() == 0, Duration.ofSeconds(1));

            try (var recovered = TcpClientForTest.connect(server.localPort())) {
                assertTrue(recovered.request("PING", new JsonObject()).success());
            }
        }
    }

    @Test
    void boundsAndClosesASlowReaderWithoutBlockingTheListener() throws Exception {
        String largeValue = "x".repeat(59_000);
        try (TcpServer server = startServer(2, Duration.ofSeconds(2), Set.of("LARGE"), (session, request) -> {
            JsonObject response = new JsonObject();
            response.addProperty("value", largeValue);
            return response;
        }); Socket slowReader = new Socket(LOOPBACK, server.localPort())) {
            slowReader.setSoTimeout(2500);
            send(slowReader, request("HELLO", json("protocolVersion", 1)));
            assertEquals("HELLO", readEnvelope(slowReader).action());

            ByteArrayOutputStream batch = new ByteArrayOutputStream();
            for (int index = 0; index < 256; index++) {
                batch.write(encode(request("LARGE", new JsonObject())));
            }
            slowReader.getOutputStream().write(batch.toByteArray());
            slowReader.getOutputStream().flush();

            await(() -> server.activeSessionCount() == 0, Duration.ofSeconds(3));
            try (var healthy = TcpClientForTest.connect(server.localPort())) {
                assertTrue(healthy.request("PING", new JsonObject()).success());
            }
        }
    }

    @Test
    void enforcesSessionCapacityAndReclaimsSlotAfterDisconnect() throws Exception {
        try (TcpServer server = startServer(1, Duration.ofSeconds(2), Set.of(), (session, request) -> new JsonObject());
                TcpClientForTest first = TcpClientForTest.connect(server.localPort());
                Socket excess = new Socket(LOOPBACK, server.localPort())) {
            excess.setSoTimeout(1500);
            assertEquals(-1, excess.getInputStream().read());
            assertEquals(1, server.activeSessionCount());
            first.close();
            await(() -> server.activeSessionCount() == 0, Duration.ofSeconds(1));
            try (TcpClientForTest replacement = TcpClientForTest.connect(server.localPort())) {
                assertTrue(replacement.request("PING", new JsonObject()).success());
            }
        }
    }

    @Test
    void serverShutdownClosesActiveSocketsAndRejectsNewConnections() throws Exception {
        TcpServer server = startServer(2, Duration.ofSeconds(2), Set.of(), (session, request) -> new JsonObject());
        TcpClientForTest client = TcpClientForTest.connect(server.localPort());
        assertTrue(client.isConnected());
        int port = server.localPort();
        server.close();
        await(() -> server.activeSessionCount() == 0, Duration.ofSeconds(2));
        assertFalse(client.isConnected());
        assertThrows(IOException.class, () -> new Socket(LOOPBACK, port));
        client.close();
    }

    @Test
    void concurrentStartAndCloseNeverLeavesTheListenerBound() throws Exception {
        int port;
        try (ServerSocket reservation = new ServerSocket(0, 1, LOOPBACK)) {
            port = reservation.getLocalPort();
        }

        for (int iteration = 0; iteration < 32; iteration++) {
            TcpServer server = new TcpServer(new TcpServerConfig(LOOPBACK, port, 2,
                    Duration.ofSeconds(2), Duration.ofSeconds(1), Duration.ofSeconds(1), 8, 128 * 1024),
                    Set.of(), (session, request) -> new JsonObject());
            CountDownLatch startTogether = new CountDownLatch(1);
            AtomicReference<Throwable> unexpectedFailure = new AtomicReference<>();
            Thread starter = new Thread(() -> {
                try {
                    startTogether.await();
                    server.start();
                } catch (IllegalStateException expectedWhenCloseWins) {
                    // Close may acquire the lifecycle lock first; start then correctly refuses.
                } catch (Throwable failure) {
                    unexpectedFailure.set(failure);
                }
            });
            Thread closer = new Thread(() -> {
                try {
                    startTogether.await();
                    server.close();
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    unexpectedFailure.set(exception);
                }
            });
            starter.start();
            closer.start();
            startTogether.countDown();
            starter.join(3000);
            closer.join(3000);

            assertFalse(starter.isAlive(), "Concurrent start did not return");
            assertFalse(closer.isAlive(), "Concurrent close did not return");
            assertTrue(unexpectedFailure.get() == null, "Unexpected failure: " + unexpectedFailure.get());
            server.close();
            assertEquals(0, server.activeSessionCount());
            assertThrows(IllegalStateException.class, server::localPort);

            try (Socket probe = new Socket()) {
                assertThrows(IOException.class,
                        () -> probe.connect(new InetSocketAddress(LOOPBACK, port), 300),
                        "Listener port remained reachable after close");
            }
        }
    }

    @Test
    void concurrentAdmissionAndShutdownCloseEveryConnectedSocket() throws Exception {
        for (int iteration = 0; iteration < 4; iteration++) {
            TcpServer server = startServer(8, Duration.ofSeconds(1), Set.of(), (session, request) -> new JsonObject());
            var connected = Collections.synchronizedList(new ArrayList<Socket>());
            var connectors = Executors.newFixedThreadPool(24);
            var attempts = new ArrayList<java.util.concurrent.Future<?>>(24);
            var launch = new CountDownLatch(1);
            Socket anchor = new Socket();
            try {
                int port = server.localPort();
                anchor.setSoTimeout(1000);
                anchor.connect(new InetSocketAddress(LOOPBACK, port), 1000);
                await(() -> server.activeSessionCount() == 1, Duration.ofSeconds(2));

                CountDownLatch ready = new CountDownLatch(24);
                for (int index = 0; index < 24; index++) {
                    attempts.add(connectors.submit(() -> {
                        Socket socket = new Socket();
                        try {
                            socket.setSoTimeout(1000);
                            ready.countDown();
                            assertTrue(launch.await(2, TimeUnit.SECONDS));
                            socket.connect(new InetSocketAddress(LOOPBACK, port), 1000);
                            connected.add(socket);
                        } catch (IOException expectedWhenShutdownWins) {
                            closeQuietly(socket);
                        } catch (InterruptedException exception) {
                            Thread.currentThread().interrupt();
                            closeQuietly(socket);
                        }
                    }));
                }
                assertTrue(ready.await(2, TimeUnit.SECONDS));
                launch.countDown();
                await(() -> server.activeSessionCount() >= 2, Duration.ofSeconds(2));
                server.close();
                for (var attempt : attempts) {
                    attempt.get(3, TimeUnit.SECONDS);
                }
                for (Socket socket : List.copyOf(connected)) {
                    assertClosedByShutdown(socket);
                }
                assertClosedByShutdown(anchor);
                assertEquals(0, server.activeSessionCount());
            } finally {
                launch.countDown();
                server.close();
                connectors.shutdownNow();
                connectors.awaitTermination(3, TimeUnit.SECONDS);
                closeQuietly(anchor);
                for (Socket socket : List.copyOf(connected)) {
                    closeQuietly(socket);
                }
            }
        }
    }

    private static void assertClosedByShutdown(Socket socket) throws IOException {
        try {
            assertEquals(-1, socket.getInputStream().read(), "accepted client remained open after shutdown");
        } catch (SocketException resetByListenerShutdown) {
            // The kernel may reset a connection that was queued but never admitted.
        }
    }

    @Test
    void rejectsNonPrivateListenerBinding() {
        assertThrows(IllegalArgumentException.class, () -> new TcpServerConfig(
                InetAddress.getByAddress(new byte[] {8, 8, 8, 8}), 5050, 1,
                Duration.ofSeconds(1), Duration.ofSeconds(1), Duration.ofSeconds(1), 2, 4096));
    }

    private static TcpServer startServer(int sessions, Duration frameDeadline, Set<String> actions,
            TcpRequestHandler handler) throws IOException {
        TcpServer server = new TcpServer(new TcpServerConfig(LOOPBACK, 0, sessions,
                Duration.ofSeconds(3), frameDeadline, Duration.ofMillis(700), 64, 2L * 1024 * 1024),
                actions, handler);
        server.start();
        return server;
    }

    private static void closeQuietly(Socket socket) {
        try {
            socket.close();
        } catch (IOException ignored) {
            // The test is already closing this socket after an expected connection race.
        }
    }

    private static ProtocolEnvelope request(String action, JsonObject payload) {
        return ProtocolEnvelope.request(UUID.randomUUID().toString(), null, action, payload);
    }

    private static JsonObject json(String name, Object value) {
        JsonObject object = new JsonObject();
        if (value instanceof Number number) {
            object.addProperty(name, number);
        } else if (value instanceof Boolean bool) {
            object.addProperty(name, bool);
        } else {
            object.addProperty(name, String.valueOf(value));
        }
        return object;
    }

    private static byte[] encode(ProtocolEnvelope envelope) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        FrameCodec.write(new WireFrame(FrameType.JSON, envelope.toJsonBytes()), output);
        return output.toByteArray();
    }

    private static byte[] encodeRaw(byte[] json) throws IOException {
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        FrameCodec.write(new WireFrame(FrameType.JSON, json), output);
        return output.toByteArray();
    }

    private static ProtocolEnvelope readEnvelope(Socket socket) throws IOException {
        WireFrame frame = FrameCodec.read(socket.getInputStream());
        if (frame == null) {
            throw new EOFException("Expected a server response");
        }
        return ProtocolEnvelope.fromJsonBytes(frame.payload());
    }

    private static void send(Socket socket, ProtocolEnvelope envelope) throws IOException {
        FrameCodec.write(new WireFrame(FrameType.JSON, envelope.toJsonBytes()), socket.getOutputStream());
    }

    private static void await(BooleanSupplier condition, Duration timeout) throws Exception {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (System.nanoTime() < deadline) {
            if (condition.getAsBoolean()) {
                return;
            }
            Thread.sleep(10);
        }
        assertTrue(condition.getAsBoolean(), "Condition did not become true before timeout");
    }

    private static final class TcpClientForTest implements AutoCloseable {
        private final Socket socket;
        private TcpClientForTest(Socket socket) {
            this.socket = socket;
        }

        private static TcpClientForTest connect(int port) throws IOException {
            Socket socket = new Socket(LOOPBACK, port);
            socket.setSoTimeout(2000);
            TcpClientForTest client = new TcpClientForTest(socket);
            ProtocolEnvelope hello = TcpServerTest.request("HELLO", json("protocolVersion", 1));
            client.write(hello);
            ProtocolEnvelope response = client.read();
            assertEquals("HELLO", response.action());
            return client;
        }

        private ProtocolEnvelope request(String action, JsonObject payload) throws IOException {
            ProtocolEnvelope request = TcpServerTest.request(action, payload);
            write(request);
            return read();
        }

        private boolean isConnected() {
            try {
                return request("PING", new JsonObject()).success();
            } catch (IOException exception) {
                return false;
            }
        }

        private java.util.concurrent.CompletableFuture<ProtocolEnvelope> requestAsync(
                String action, JsonObject payload, Executor executor) {
            return java.util.concurrent.CompletableFuture.supplyAsync(() -> {
                try {
                    return request(action, payload);
                } catch (IOException exception) {
                    throw new java.util.concurrent.CompletionException(exception);
                }
            }, executor);
        }

        private void write(ProtocolEnvelope envelope) throws IOException {
            FrameCodec.write(new WireFrame(FrameType.JSON, envelope.toJsonBytes()), socket.getOutputStream());
        }

        private ProtocolEnvelope read() throws IOException {
            WireFrame frame = FrameCodec.read(socket.getInputStream());
            if (frame == null) {
                throw new EOFException("Server closed before responding");
            }
            return ProtocolEnvelope.fromJsonBytes(frame.payload());
        }

        @Override
        public void close() {
            try {
                socket.close();
            } catch (IOException ignored) {
                // Best-effort integration fixture cleanup.
            }
        }
    }
}
