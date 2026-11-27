package id.nitipyuk.client.network;

import com.google.gson.JsonObject;
import id.nitipyuk.shared.protocol.FrameCodec;
import id.nitipyuk.shared.protocol.FrameType;
import id.nitipyuk.shared.protocol.ProtocolEnvelope;
import id.nitipyuk.shared.protocol.WireFrame;
import java.io.IOException;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
import java.util.List;
import java.util.Set;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Executor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicReference;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Handler;
import java.util.logging.Level;
import java.util.logging.LogRecord;
import java.util.logging.Logger;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class TcpClientTest {
    private static final InetAddress LOOPBACK = InetAddress.getLoopbackAddress();

    @Test
    void asynchronousConnectAndConcurrentRequestsStayCorrelated() throws Exception {
        try (TestServer server = server(Set.of("ECHO"), request -> request.payload());
                ExecutorService connectExecutor = Executors.newSingleThreadExecutor(task -> new Thread(task, "client-connect-worker"))) {
            server.start();
            AtomicBoolean connectRanOnWorker = new AtomicBoolean();
            Executor trackingExecutor = command -> connectExecutor.execute(() -> {
                connectRanOnWorker.set(Thread.currentThread().getName().equals("client-connect-worker"));
                command.run();
            });
            var connected = TcpClient.connectAsync(LOOPBACK, server.localPort(), config(Duration.ofSeconds(2)), trackingExecutor);
            try (TcpClient client = connected.get(3, TimeUnit.SECONDS)) {
                assertTrue(connectRanOnWorker.get());
                List<java.util.concurrent.CompletableFuture<ProtocolEnvelope>> futures = new ArrayList<>();
                for (int index = 0; index < 16; index++) {
                    JsonObject request = new JsonObject();
                    request.addProperty("token", "request-" + index);
                    futures.add(client.request("ECHO", request));
                }
                for (int index = 0; index < futures.size(); index++) {
                    ProtocolEnvelope response = futures.get(index).get(3, TimeUnit.SECONDS);
                    assertTrue(response.success());
                    assertEquals("request-" + index, response.payload().get("token").getAsString());
                    assertFalse(response.requestId().isBlank());
                }
                assertEquals(0, client.outstandingRequestCount());
            }
        }
    }

    @Test
    void timesOutAndCleansPendingRequestThenIgnoresItsLateResponse() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (TestServer server = server(Set.of("SLOW"), request -> {
            if ("SLOW".equals(request.action())) {
                entered.countDown();
                release.await(2, TimeUnit.SECONDS);
            }
            return new JsonObject();
        })) {
            server.start();
            try (TcpClient client = TcpClient.connect(LOOPBACK, server.localPort(), config(Duration.ofMillis(250)))) {
                var future = client.request("SLOW", new JsonObject());
                assertTrue(entered.await(1, TimeUnit.SECONDS));
                ExecutionException error = assertThrows(ExecutionException.class,
                        () -> future.get(2, TimeUnit.SECONDS));
                assertTrue(error.getCause() instanceof TimeoutException);
                assertEquals(0, client.outstandingRequestCount());

                release.countDown();
                ProtocolEnvelope ping = client.request("PING", new JsonObject()).get(2, TimeUnit.SECONDS);
                assertTrue(ping.success());
                assertEquals(0, client.outstandingRequestCount());
            }
        } finally {
            release.countDown();
        }
    }

    @Test
    void connectionTerminationFailsOutstandingRequestsAndReleasesClientResources() throws Exception {
        CountDownLatch entered = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        try (TestServer server = server(Set.of("SLOW"), request -> {
            entered.countDown();
            release.await(2, TimeUnit.SECONDS);
            return new JsonObject();
        })) {
            server.start();
            TcpClient client = TcpClient.connect(LOOPBACK, server.localPort(), config(Duration.ofSeconds(4)));
            var pending = client.request("SLOW", new JsonObject());
            assertTrue(entered.await(1, TimeUnit.SECONDS));
            client.close();
            assertThrows(ExecutionException.class, () -> pending.get(1, TimeUnit.SECONDS));
            assertEquals(0, client.outstandingRequestCount());
            assertTrue(client.termination().isDone());
            assertTrue(client.awaitStopped(Duration.ofSeconds(2)));
            release.countDown();
        }
    }

    @Test
    void rejectsInvalidRequestWithoutLeakingPendingCapacity() throws Exception {
        try (TestServer server = server(Set.of(), request -> new JsonObject())) {
            server.start();
            try (TcpClient client = TcpClient.connect(LOOPBACK, server.localPort(), config(Duration.ofSeconds(2)))) {
                JsonObject payload = new JsonObject();
                assertThrows(ExecutionException.class, () -> client.request("", payload).get(1, TimeUnit.SECONDS));
                assertEquals(0, client.outstandingRequestCount());
                assertTrue(client.request("PING", payload).get(1, TimeUnit.SECONDS).success());
            }
        }
    }

    @Test
    void dispatchesServerEventsOnItsSeparateBoundedWorker() throws Exception {
        CountDownLatch eventReceived = new CountDownLatch(1);
        AtomicReference<String> eventThread = new AtomicReference<>();
        try (TestServer server = server(Set.of("EMIT"), request -> new JsonObject());
                ExecutorService connectExecutor = Executors.newSingleThreadExecutor(task -> new Thread(task, "client-connect-worker"))) {
            server.start();
            try (TcpClient client = TcpClient.connectAsync(LOOPBACK, server.localPort(), config(Duration.ofSeconds(2)),
                    event -> {
                        eventThread.set(Thread.currentThread().getName());
                        eventReceived.countDown();
                    }, connectExecutor).get(3, TimeUnit.SECONDS)) {
                assertTrue(client.request("EMIT", new JsonObject()).get(2, TimeUnit.SECONDS).success());
                assertTrue(eventReceived.await(1, TimeUnit.SECONDS));
                assertTrue(eventThread.get().startsWith("nitipyuk-client-event-"));
            }
        }
    }

    @Test
    void closeRacingWithRequestSubmissionLeavesNoQueuedFramesOrPendingRequests() throws Exception {
        try (TestServer server = server(Set.of("ECHO"), request -> request.payload());
                ExecutorService workers = Executors.newFixedThreadPool(3)) {
            server.start();
            TcpClient client = TcpClient.connect(LOOPBACK, server.localPort(), config(Duration.ofSeconds(3)));
            CountDownLatch begin = new CountDownLatch(1);
            ConcurrentLinkedQueue<CompletableFuture<ProtocolEnvelope>> replies = new ConcurrentLinkedQueue<>();
            var senderOne = workers.submit(() -> sendRequests(client, replies, begin, 0));
            var senderTwo = workers.submit(() -> sendRequests(client, replies, begin, 100));
            var closer = workers.submit(() -> {
                begin.await();
                client.close();
                return null;
            });

            begin.countDown();
            senderOne.get(3, TimeUnit.SECONDS);
            senderTwo.get(3, TimeUnit.SECONDS);
            closer.get(3, TimeUnit.SECONDS);

            assertEquals(128, replies.size());
            assertTrue(replies.stream().allMatch(CompletableFuture::isDone));
            assertEquals(0, client.outstandingRequestCount());
            assertEquals(0, client.queuedOutboundMessageCount());
            assertEquals(0, client.queuedOutboundByteCount());
            assertTrue(client.awaitStopped(Duration.ofSeconds(2)));
        }
    }

    @Test
    void connectionFailureLogsOnlyASafeClassification() throws Exception {
        Logger logger = Logger.getLogger(TcpClient.class.getName());
        Level oldLevel = logger.getLevel();
        boolean oldParentHandlers = logger.getUseParentHandlers();
        List<String> records = Collections.synchronizedList(new ArrayList<>());
        Handler capture = new Handler() {
            @Override
            public void publish(LogRecord record) {
                if (record == null) {
                    return;
                }
                String message = record.getMessage();
                Object[] parameters = record.getParameters();
                if (parameters != null) {
                    for (Object parameter : parameters) {
                        message += " " + parameter;
                    }
                }
                records.add(message);
            }

            @Override
            public void flush() {
            }

            @Override
            public void close() {
            }
        };

        int refusedPort;
        try (ServerSocket reservation = new ServerSocket(0, 1, LOOPBACK)) {
            refusedPort = reservation.getLocalPort();
        }
        logger.addHandler(capture);
        logger.setUseParentHandlers(false);
        logger.setLevel(Level.ALL);
        try {
            IOException failure = assertThrows(IOException.class,
                    () -> TcpClient.connect(LOOPBACK, refusedPort, config(Duration.ofSeconds(1))));
            String recorded = String.join(" ", records);
            assertTrue(recorded.contains("CONNECT_FAILED"), recorded);
            assertFalse(recorded.contains("127.0.0.1"), recorded);
            assertFalse(recorded.contains(Integer.toString(refusedPort)), recorded);
            assertFalse(recorded.contains("password"), recorded);
            assertFalse(recorded.contains("secret"), recorded);
            if (failure.getMessage() != null) {
                assertFalse(recorded.contains(failure.getMessage()), recorded);
            }
        } finally {
            logger.removeHandler(capture);
            logger.setUseParentHandlers(oldParentHandlers);
            logger.setLevel(oldLevel);
        }
    }

    @Test
    void periodicHeartbeatsKeepAnIdleSessionAlivePastTheFailureThreshold() throws Exception {
        CountDownLatch pingsObserved = new CountDownLatch(6);
        try (TestServer server = new TestServer(Set.of(), request -> new JsonObject(), true, pingsObserved)) {
            server.start();
            TcpClientConfig heartbeatConfig = config(Duration.ofSeconds(1), Duration.ofMillis(80),
                    Duration.ofMillis(350), Duration.ofSeconds(30));
            try (TcpClient client = TcpClient.connect(LOOPBACK, server.localPort(), heartbeatConfig)) {
                assertTrue(pingsObserved.await(2, TimeUnit.SECONDS));
                assertTrue(client.isConnected());
                assertFalse(client.termination().isDone());
            }
        }
    }

    @Test
    void closesAnIdleSessionWhenHeartbeatResponsesStopBeforeSocketIdleTimeout() throws Exception {
        CountDownLatch pingObserved = new CountDownLatch(1);
        try (TestServer server = new TestServer(Set.of(), request -> new JsonObject(), false, pingObserved)) {
            server.start();
            TcpClientConfig heartbeatConfig = config(Duration.ofSeconds(1), Duration.ofMillis(80),
                    Duration.ofMillis(350), Duration.ofSeconds(30));
            TcpClient client = TcpClient.connect(LOOPBACK, server.localPort(), heartbeatConfig);
            assertTrue(pingObserved.await(1, TimeUnit.SECONDS));
            ExecutionException ended = assertThrows(ExecutionException.class,
                    () -> client.termination().get(2, TimeUnit.SECONDS));
            assertTrue(ended.getCause() instanceof IOException);
            assertFalse(client.isConnected());
            assertTrue(client.awaitStopped(Duration.ofSeconds(2)));
            client.close();
        }
    }

    private static void sendRequests(TcpClient client,
            ConcurrentLinkedQueue<CompletableFuture<ProtocolEnvelope>> replies, CountDownLatch begin, int offset) {
        try {
            begin.await();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            return;
        }
        for (int index = 0; index < 64; index++) {
            JsonObject payload = new JsonObject();
            payload.addProperty("token", offset + index);
            replies.add(client.request("ECHO", payload));
        }
    }

    private static TestServer server(Set<String> actions, TestHandler handler) throws IOException {
        return new TestServer(actions, handler);
    }

    private static TcpClientConfig config(Duration requestTimeout) {
        return config(requestTimeout, Duration.ofSeconds(15), Duration.ofSeconds(45), Duration.ofSeconds(60));
    }

    private static TcpClientConfig config(Duration requestTimeout, Duration heartbeatInterval,
            Duration heartbeatFailureThreshold, Duration idleReadTimeout) {
        return new TcpClientConfig(Duration.ofSeconds(1), Duration.ofSeconds(5), requestTimeout,
                heartbeatInterval, heartbeatFailureThreshold, idleReadTimeout,
                Duration.ofSeconds(2), Duration.ofSeconds(1), 32, 32, 1024 * 1024);
    }

    @FunctionalInterface
    private interface TestHandler {
        JsonObject handle(ProtocolEnvelope request) throws Exception;
    }

    private static final class TestServer implements AutoCloseable {
        private final Set<String> actions;
        private final TestHandler handler;
        private final ServerSocket listener = new ServerSocket();
        private final AtomicReference<Socket> connectedSocket = new AtomicReference<>();
        private final boolean respondToPing;
        private final CountDownLatch pingSignal;
        private Thread thread;

        private TestServer(Set<String> actions, TestHandler handler) throws IOException {
            this(actions, handler, true, null);
        }

        private TestServer(Set<String> actions, TestHandler handler, boolean respondToPing,
                CountDownLatch pingSignal) throws IOException {
            this.actions = actions;
            this.handler = handler;
            this.respondToPing = respondToPing;
            this.pingSignal = pingSignal;
            listener.setReuseAddress(true);
            listener.bind(new InetSocketAddress(LOOPBACK, 0));
        }

        private int localPort() {
            return listener.getLocalPort();
        }

        private void start() {
            thread = new Thread(this::serve, "test-tcp-peer");
            thread.setDaemon(true);
            thread.start();
        }

        private void serve() {
            try (Socket socket = listener.accept()) {
                connectedSocket.set(socket);
                socket.setSoTimeout(30_000);
                while (!socket.isClosed()) {
                    WireFrame frame = FrameCodec.read(socket.getInputStream());
                    if (frame == null) {
                        return;
                    }
                    ProtocolEnvelope request = ProtocolEnvelope.fromJsonBytes(frame.payload());
                    if ("HELLO".equals(request.action())) {
                        JsonObject payload = new JsonObject();
                        payload.addProperty("protocolVersion", 1);
                        write(socket, ProtocolEnvelope.success(request.requestId(), "HELLO", payload));
                    } else if ("PING".equals(request.action())) {
                        if (pingSignal != null) {
                            pingSignal.countDown();
                        }
                        if (respondToPing) {
                            JsonObject payload = new JsonObject();
                            payload.addProperty("pong", true);
                            write(socket, ProtocolEnvelope.success(request.requestId(), "PING", payload));
                        }
                    } else if ("EMIT".equals(request.action())) {
                        write(socket, ProtocolEnvelope.event("TEST_NOTICE", new JsonObject()));
                        write(socket, ProtocolEnvelope.success(request.requestId(), "EMIT", new JsonObject()));
                    } else if (!actions.contains(request.action())) {
                        write(socket, ProtocolEnvelope.failure(request.requestId(), request.action(),
                                new id.nitipyuk.shared.protocol.ProtocolError(
                                        id.nitipyuk.shared.protocol.ProtocolErrorCode.INVALID_REQUEST,
                                        "Action is not enabled.")));
                    } else {
                        write(socket, ProtocolEnvelope.success(request.requestId(), request.action(), handler.handle(request)));
                    }
                }
            } catch (IOException ignored) {
                // Test peer closes with the transport.
            } catch (Exception exception) {
                throw new RuntimeException(exception);
            }
        }

        private static void write(Socket socket, ProtocolEnvelope response) throws IOException {
            FrameCodec.write(new WireFrame(FrameType.JSON, response.toJsonBytes()), socket.getOutputStream());
        }

        @Override
        public void close() throws IOException {
            listener.close();
            Socket socket = connectedSocket.get();
            if (socket != null) {
                socket.close();
            }
            if (thread != null) {
                try {
                    thread.join(1000);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                }
            }
        }
    }
}
