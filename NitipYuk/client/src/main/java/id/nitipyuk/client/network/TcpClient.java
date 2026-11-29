package id.nitipyuk.client.network;

import com.google.gson.JsonObject;
import id.nitipyuk.shared.protocol.FrameCodec;
import id.nitipyuk.shared.protocol.FrameType;
import id.nitipyuk.shared.protocol.MessageType;
import id.nitipyuk.shared.protocol.ProtocolEnvelope;
import id.nitipyuk.shared.protocol.WireFrame;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CompletionException;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ConcurrentLinkedQueue;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/** A single-socket TCP client with asynchronous, bounded request correlation. */
public final class TcpClient implements AutoCloseable {
    private static final int MAX_REMEMBERED_TIMEOUTS = 256;
    private static final Consumer<ProtocolEnvelope> IGNORE_EVENT = ignored -> { };
    private static final Logger LOGGER = Logger.getLogger(TcpClient.class.getName());

    private final Socket socket;
    private final TcpClientConfig config;
    private volatile Consumer<ProtocolEnvelope> eventHandler;
    private final Thread reader;
    private final Thread writer;
    private final Thread eventThread;
    private final ArrayBlockingQueue<OutboundFrame> outbound;
    private final Object outboundLock = new Object();
    private final AtomicLong queuedBytes = new AtomicLong();
    private final Semaphore pendingSlots;
    private final ConcurrentHashMap<String, PendingRequest> pending = new ConcurrentHashMap<>();
    private final ConcurrentHashMap<String, Boolean> expired = new ConcurrentHashMap<>();
    private final ConcurrentLinkedQueue<String> expiredOrder = new ConcurrentLinkedQueue<>();
    private final ArrayBlockingQueue<ProtocolEnvelope> events = new ArrayBlockingQueue<>(64);
    private final ScheduledThreadPoolExecutor deadlines;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean ready = new AtomicBoolean();
    private final AtomicBoolean heartbeatPending = new AtomicBoolean();
    private final AtomicLong lastServerActivityNanos = new AtomicLong(System.nanoTime());
    private final CompletableFuture<Void> termination = new CompletableFuture<>();
    private final CountDownLatch workersStopped = new CountDownLatch(3);
    private volatile ScheduledFuture<?> heartbeatTask;

    private TcpClient(Socket socket, TcpClientConfig config, Consumer<ProtocolEnvelope> eventHandler) throws IOException {
        this.socket = socket;
        this.config = config;
        this.eventHandler = eventHandler == null ? IGNORE_EVENT : eventHandler;
        socket.setTcpNoDelay(true);
        socket.setKeepAlive(true);
        socket.setSoTimeout(TcpClientConfig.millis(config.idleReadTimeout(), "idleReadTimeout"));
        outbound = new ArrayBlockingQueue<>(config.maxOutboundMessages());
        pendingSlots = new Semaphore(config.maxPendingRequests());
        deadlines = new ScheduledThreadPoolExecutor(1, namedThreadFactory("nitipyuk-client-deadline-"));
        deadlines.setRemoveOnCancelPolicy(true);
        reader = namedThreadFactory("nitipyuk-client-reader-").newThread(this::readLoop);
        writer = namedThreadFactory("nitipyuk-client-writer-").newThread(this::writeLoop);
        eventThread = namedThreadFactory("nitipyuk-client-event-").newThread(this::eventLoop);
    }

    /** Blocking connect and HELLO; call on a background executor when used by JavaFX. */
    public static TcpClient connect(TcpClientConfig config) throws IOException {
        return connect(defaultTarget(), 5050, config);
    }

    /** Blocking connect to the configured endpoint; call on a background executor when used by JavaFX. */
    public static TcpClient connect(InetAddress address, int port, TcpClientConfig config) throws IOException {
        return connect(address, port, config, null);
    }

    /** Blocking connect with an optional event callback, which runs on this client's bounded event thread. */
    public static TcpClient connect(InetAddress address, int port, TcpClientConfig config,
            Consumer<ProtocolEnvelope> eventHandler) throws IOException {
        Objects.requireNonNull(address, "address");
        Objects.requireNonNull(config, "config");
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("Port must be 1..65535");
        }
        Socket socket = new Socket();
        TcpClient client = null;
        boolean helloStarted = false;
        log(NetworkEvent.CONNECTING);
        try {
            socket.connect(new InetSocketAddress(address, port), TcpClientConfig.millis(config.connectTimeout(), "connectTimeout"));
            client = new TcpClient(socket, config, eventHandler);
            client.start();
            JsonObject hello = new JsonObject();
            hello.addProperty("protocolVersion", 1);
            helloStarted = true;
            ProtocolEnvelope response = client.send("HELLO", null, hello, config.handshakeTimeout())
                    .get(config.handshakeTimeout().toMillis(), TimeUnit.MILLISECONDS);
            if (!response.success() || response.payload() == null
                    || !response.payload().has("protocolVersion")
                    || !response.payload().get("protocolVersion").isJsonPrimitive()
                    || response.payload().getAsJsonPrimitive("protocolVersion").getAsInt() != 1) {
                throw new IOException("Server does not support protocol version 1");
            }
            client.ready.set(true);
            client.startHeartbeats();
            log(NetworkEvent.CONNECTED);
            return client;
        } catch (TimeoutException exception) {
            log(NetworkEvent.HANDSHAKE_TIMEOUT);
            if (client != null) {
                client.closeWithFailure(new IOException("TCP HELLO timed out", exception));
            } else {
                closeQuietly(socket);
            }
            throw new IOException("TCP HELLO timed out", exception);
        } catch (InterruptedException exception) {
            log(NetworkEvent.HANDSHAKE_INTERRUPTED);
            Thread.currentThread().interrupt();
            if (client != null) {
                client.closeWithFailure(new IOException("TCP HELLO was interrupted", exception));
            } else {
                closeQuietly(socket);
            }
            throw new IOException("TCP HELLO was interrupted", exception);
        } catch (ExecutionException exception) {
            log(NetworkEvent.HANDSHAKE_FAILED);
            Throwable cause = exception.getCause();
            if (client != null) {
                client.closeWithFailure(cause);
            } else {
                closeQuietly(socket);
            }
            throw asIOException("TCP HELLO failed", cause);
        } catch (IOException | RuntimeException exception) {
            log(helloStarted ? NetworkEvent.HANDSHAKE_FAILED : NetworkEvent.CONNECT_FAILED);
            if (client != null) {
                client.closeWithFailure(exception);
            } else {
                closeQuietly(socket);
            }
            throw exception;
        }
    }

    /** Runs all connect, handshake, and socket I/O on the supplied background executor. */
    public static CompletableFuture<TcpClient> connectAsync(InetAddress address, int port,
            TcpClientConfig config, Executor backgroundExecutor) {
        return connectAsync(address, port, config, null, backgroundExecutor);
    }

    /** Connects to the default loopback endpoint on the supplied background executor. */
    public static CompletableFuture<TcpClient> connectAsync(TcpClientConfig config, Executor backgroundExecutor) {
        return connectAsync(defaultTarget(), 5050, config, backgroundExecutor);
    }

    /** Runs connect/handshake on the supplied executor; events use a separate bounded client thread. */
    public static CompletableFuture<TcpClient> connectAsync(InetAddress address, int port,
            TcpClientConfig config, Consumer<ProtocolEnvelope> eventHandler, Executor backgroundExecutor) {
        Objects.requireNonNull(backgroundExecutor, "backgroundExecutor");
        return CompletableFuture.supplyAsync(() -> {
            try {
                return connect(address, port, config, eventHandler);
            } catch (IOException exception) {
                throw new CompletionException(exception);
            }
        }, backgroundExecutor);
    }

    public CompletableFuture<ProtocolEnvelope> request(String action, JsonObject payload) {
        return request(action, null, payload);
    }

    /** Enqueues a request without performing socket I/O on the caller's thread. */
    public CompletableFuture<ProtocolEnvelope> request(String action, String operationId, JsonObject payload) {
        if (!ready.get() || closed.get()) {
            return CompletableFuture.failedFuture(new IOException("TCP client is not ready"));
        }
        if ("HELLO".equals(action)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("HELLO is transport-managed"));
        }
        return send(action, operationId, payload, config.requestTimeout());
    }

    /** Sends a bounded binary request; the successful response is the ordinary JSON envelope. */
    public CompletableFuture<ProtocolEnvelope> requestBinary(
            String action, String operationId, JsonObject payload, byte[] content) {
        if (!ready.get() || closed.get()) {
            return CompletableFuture.failedFuture(new IOException("TCP client is not ready"));
        }
        if ("HELLO".equals(action)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("HELLO is transport-managed"));
        }
        return send(action, operationId, payload, FrameType.BINARY, content, config.requestTimeout());
    }

    /** Sends a JSON request and preserves the server response frame type for binary downloads. */
    public CompletableFuture<ResponseFrame> requestResponseFrame(String action, JsonObject payload) {
        if (!ready.get() || closed.get()) {
            return CompletableFuture.failedFuture(new IOException("TCP client is not ready"));
        }
        if ("HELLO".equals(action)) {
            return CompletableFuture.failedFuture(new IllegalArgumentException("HELLO is transport-managed"));
        }
        return sendFrame(action, null, payload, FrameType.JSON, null, config.requestTimeout());
    }

    /** Replaces the event callback; it always runs on this client's bounded event thread. */
    public void setEventHandler(Consumer<ProtocolEnvelope> handler) {
        eventHandler = Objects.requireNonNull(handler, "handler");
    }

    public boolean isConnected() {
        return ready.get() && !closed.get() && socket.isConnected() && !socket.isClosed();
    }

    public int outstandingRequestCount() {
        return pending.size();
    }

    int queuedOutboundMessageCount() {
        synchronized (outboundLock) {
            return outbound.size();
        }
    }

    long queuedOutboundByteCount() {
        synchronized (outboundLock) {
            return queuedBytes.get();
        }
    }

    /** Completes when the socket session ends; remote failures complete it exceptionally. */
    public CompletableFuture<Void> termination() {
        return termination;
    }

    /** Waits for the reader, writer, and event worker to terminate after close. */
    public boolean awaitStopped(Duration timeout) throws InterruptedException {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isNegative()) {
            throw new IllegalArgumentException("timeout must not be negative");
        }
        return workersStopped.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    private CompletableFuture<ProtocolEnvelope> send(String action, String operationId, JsonObject payload,
            Duration timeout) {
        return send(action, operationId, payload, FrameType.JSON, null, timeout);
    }

    private CompletableFuture<ProtocolEnvelope> send(String action, String operationId, JsonObject payload,
            FrameType frameType, byte[] binaryContent, Duration timeout) {
        return sendFrame(action, operationId, payload, frameType, binaryContent, timeout)
                .thenApply(response -> {
                    if (response.frameType() != FrameType.JSON) {
                        throw new CompletionException(new IOException("Expected a JSON response frame"));
                    }
                    return response.envelope();
                });
    }

    private CompletableFuture<ResponseFrame> sendFrame(String action, String operationId, JsonObject payload,
            FrameType frameType, byte[] binaryContent, Duration timeout) {
        if (!pendingSlots.tryAcquire()) {
            return CompletableFuture.failedFuture(new RejectedExecutionException("Pending request capacity reached"));
        }
        ProtocolEnvelope request;
        try {
            request = ProtocolEnvelope.request(UUID.randomUUID().toString(), operationId, action, payload);
        } catch (RuntimeException exception) {
            pendingSlots.release();
            return CompletableFuture.failedFuture(exception);
        }
        PendingRequest pendingRequest = new PendingRequest(request.action());
        pending.put(request.requestId(), pendingRequest);
        try {
            pendingRequest.timeout = deadlines.schedule(() -> expire(request.requestId(), pendingRequest),
                    timeout.toMillis(), TimeUnit.MILLISECONDS);
        } catch (RejectedExecutionException exception) {
            removePending(request.requestId(), pendingRequest);
            pendingRequest.future.completeExceptionally(new IOException("TCP client is closed", exception));
            return pendingRequest.future;
        }
        if (pendingRequest.future.isDone()) {
            pendingRequest.timeout.cancel(false);
        }

        final byte[] framePayload;
        try {
            byte[] metadata = request.toJsonBytes();
            framePayload = frameType == FrameType.JSON
                    ? metadata : FrameCodec.encodeBinaryPayload(metadata, Objects.requireNonNull(binaryContent,
                            "binaryContent"));
        } catch (IOException exception) {
            removePending(request.requestId(), pendingRequest);
            pendingRequest.future.completeExceptionally(exception);
            return pendingRequest.future;
        }
        OutboundFrame frame = new OutboundFrame(frameType, framePayload);
        synchronized (outboundLock) {
            if (closed.get() || outbound.size() >= config.maxOutboundMessages()
                    || queuedBytes.get() + frame.wireBytes() > config.maxOutboundBytes()) {
                log(NetworkEvent.OUTBOUND_REJECTED);
                removePending(request.requestId(), pendingRequest);
                pendingRequest.future.completeExceptionally(new RejectedExecutionException("Outbound queue is full"));
                return pendingRequest.future;
            }
            queuedBytes.addAndGet(frame.wireBytes());
            if (!outbound.offer(frame)) {
                queuedBytes.addAndGet(-frame.wireBytes());
                removePending(request.requestId(), pendingRequest);
                pendingRequest.future.completeExceptionally(new RejectedExecutionException("Outbound queue is full"));
            }
        }
        return pendingRequest.future;
    }

    private void start() {
        writer.start();
        reader.start();
        eventThread.start();
    }

    private void startHeartbeats() {
        long intervalMillis = config.heartbeatInterval().toMillis();
        heartbeatTask = deadlines.scheduleAtFixedRate(this::heartbeatTick,
                intervalMillis, intervalMillis, TimeUnit.MILLISECONDS);
    }

    private void heartbeatTick() {
        if (closed.get() || !ready.get()) {
            return;
        }
        long idleNanos = System.nanoTime() - lastServerActivityNanos.get();
        if (idleNanos >= config.heartbeatFailureThreshold().toNanos()) {
            log(NetworkEvent.HEARTBEAT_FAILED);
            closeWithFailure(new IOException("TCP heartbeat failure threshold exceeded"));
            return;
        }
        if (idleNanos < config.heartbeatInterval().toNanos()
                || !heartbeatPending.compareAndSet(false, true)) {
            return;
        }

        request("PING", new JsonObject()).whenComplete((response, failure) -> heartbeatPending.set(false));
    }

    private void expire(String requestId, PendingRequest expected) {
        rememberExpired(requestId);
        if (removePending(requestId, expected)) {
            log(NetworkEvent.REQUEST_TIMEOUT);
            expected.future.completeExceptionally(new TimeoutException("TCP request timed out"));
        } else {
            expired.remove(requestId);
        }
    }

    private boolean removePending(String requestId, PendingRequest expected) {
        if (pending.remove(requestId, expected)) {
            ScheduledFuture<?> timeout = expected.timeout;
            if (timeout != null) {
                timeout.cancel(false);
            }
            pendingSlots.release();
            return true;
        }
        return false;
    }

    private void rememberExpired(String requestId) {
        expired.put(requestId, Boolean.TRUE);
        expiredOrder.add(requestId);
        while (expiredOrder.size() > MAX_REMEMBERED_TIMEOUTS) {
            String oldest = expiredOrder.poll();
            if (oldest == null) {
                return;
            }
            expired.remove(oldest);
        }
    }

    private void readLoop() {
        Throwable failure = null;
        try (InputStream input = new FrameDeadlineInputStream(socket.getInputStream())) {
            FrameDeadlineInputStream deadlineInput = (FrameDeadlineInputStream) input;
            while (!closed.get()) {
                WireFrame frame;
                try {
                    frame = FrameCodec.read(deadlineInput);
                } finally {
                    deadlineInput.finishFrame();
                }
                if (frame == null) {
                    break;
                }
                ProtocolEnvelope envelope;
                byte[] binaryContent = null;
                if (frame.type() == FrameType.JSON) {
                    envelope = ProtocolEnvelope.fromJsonBytes(frame.payload());
                } else {
                    FrameCodec.BinaryPayload binary = FrameCodec.decodeBinaryPayload(frame);
                    envelope = ProtocolEnvelope.fromJsonBytes(binary.metadata());
                    binaryContent = binary.content();
                }
                lastServerActivityNanos.set(System.nanoTime());
                if (envelope.type() == MessageType.EVENT) {
                    if (frame.type() != FrameType.JSON) {
                        throw new IOException("Events must use JSON frames");
                    }
                    if (!events.offer(envelope)) {
                        throw new IOException("Event queue capacity reached");
                    }
                } else if (envelope.type() == MessageType.RESPONSE) {
                    completeResponse(envelope, frame.type(), binaryContent);
                } else {
                    throw new IOException("Server sent a request to the TCP client");
                }
            }
            if (!closed.get()) {
                failure = new IOException("TCP server closed the connection");
                log(NetworkEvent.REMOTE_DISCONNECT);
            }
        } catch (IOException | RuntimeException exception) {
            if (!closed.get()) {
                if (exception instanceof SocketTimeoutException) {
                    log(NetworkEvent.IDLE_TIMEOUT);
                } else if (exception instanceof RuntimeException) {
                    log(NetworkEvent.READ_REJECTED);
                } else {
                    log(NetworkEvent.READ_FAILED);
                }
                failure = exception;
            }
        } finally {
            if (failure == null) {
                close();
            } else {
                closeWithFailure(failure);
            }
            workersStopped.countDown();
        }
    }

    private void completeResponse(ProtocolEnvelope response, FrameType frameType, byte[] binaryContent)
            throws IOException {
        PendingRequest request = pending.get(response.requestId());
        if (request == null) {
            if (expired.remove(response.requestId()) != null) {
                return;
            }
            throw new IOException("Server sent a response without a pending request");
        }
        if (!request.action.equals(response.action())) {
            throw new IOException("Server response action does not match its request");
        }
        if (removePending(response.requestId(), request)) {
            request.future.complete(new ResponseFrame(response, frameType, binaryContent));
        }
    }

    private void writeLoop() {
        try (OutputStream output = socket.getOutputStream()) {
            while (!closed.get()) {
                OutboundFrame frame = outbound.take();
                if (frame.poison()) {
                    break;
                }
                ScheduledFuture<?> timeout;
                try {
                    timeout = deadlines.schedule(() -> {
                                log(NetworkEvent.WRITE_TIMEOUT);
                                closeWithFailure(new IOException("TCP write deadline exceeded"));
                            },
                            config.maxWriteDuration().toMillis(), TimeUnit.MILLISECONDS);
                } catch (RejectedExecutionException exception) {
                    if (!closed.get()) {
                        closeWithFailure(exception);
                    }
                    break;
                }
                try {
                    FrameCodec.write(new WireFrame(frame.type(), frame.payload()), output);
                } finally {
                    timeout.cancel(false);
                    synchronized (outboundLock) {
                        queuedBytes.updateAndGet(value -> Math.max(0, value - frame.wireBytes()));
                    }
                }
            }
        } catch (IOException | InterruptedException exception) {
            if (!closed.get()) {
                log(NetworkEvent.WRITE_FAILED);
                closeWithFailure(exception);
            }
            if (exception instanceof InterruptedException) {
                Thread.currentThread().interrupt();
            }
        } finally {
            if (!closed.get()) {
                closeWithFailure(new IOException("TCP writer stopped"));
            }
            workersStopped.countDown();
        }
    }

    private void eventLoop() {
        try {
            while (!closed.get()) {
                try {
                    ProtocolEnvelope event = events.take();
                    eventHandler.accept(event);
                } catch (InterruptedException exception) {
                    Thread.currentThread().interrupt();
                    return;
                } catch (RuntimeException ignored) {
                    // UI/application event consumers cannot terminate the transport reader.
                    log(NetworkEvent.EVENT_HANDLER_FAILED);
                }
            }
        } finally {
            workersStopped.countDown();
        }
    }

    private void closeWithFailure(Throwable failure) {
        closeInternal(failure);
    }

    private void closeInternal(Throwable failure) {
        if (!closed.compareAndSet(false, true)) {
            return;
        }
        if (failure == null) {
            log(NetworkEvent.SESSION_CLOSED);
        }
        ready.set(false);
        closeQuietly(socket);
        synchronized (outboundLock) {
            outbound.clear();
            queuedBytes.set(0);
        }
        events.clear();
        expired.clear();
        expiredOrder.clear();
        for (var entry : new ArrayList<>(pending.entrySet())) {
            if (removePending(entry.getKey(), entry.getValue())) {
                entry.getValue().future.completeExceptionally(
                        failure == null ? new IOException("TCP client is closed") : failure);
            }
        }
        deadlines.shutdownNow();
        ScheduledFuture<?> heartbeat = heartbeatTask;
        if (heartbeat != null) {
            heartbeat.cancel(false);
        }
        reader.interrupt();
        writer.interrupt();
        eventThread.interrupt();
        if (failure == null) {
            termination.complete(null);
        } else {
            termination.completeExceptionally(failure);
        }
    }

    @Override
    public void close() {
        closeInternal(null);
    }

    private static IOException asIOException(String message, Throwable cause) {
        return cause instanceof IOException io ? io : new IOException(message, cause);
    }

    private static InetAddress defaultTarget() {
        try {
            return InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
        } catch (IOException impossible) {
            throw new IllegalStateException("IPv4 loopback is unavailable", impossible);
        }
    }

    private static ThreadFactory namedThreadFactory(String prefix) {
        AtomicLong counter = new AtomicLong();
        return task -> {
            Thread thread = new Thread(task, prefix + counter.incrementAndGet());
            thread.setDaemon(false);
            thread.setUncaughtExceptionHandler((ignored, failure) -> log(NetworkEvent.WORKER_FAILED));
            return thread;
        };
    }

    private static void closeQuietly(AutoCloseable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (Exception ignored) {
                // Session teardown is best-effort after socket closure.
            }
        }
    }

    private final class FrameDeadlineInputStream extends InputStream {
        private final InputStream delegate;
        private ScheduledFuture<?> frameDeadline;

        private FrameDeadlineInputStream(InputStream delegate) {
            this.delegate = delegate;
        }

        @Override
        public int read() throws IOException {
            int value = delegate.read();
            if (value >= 0) {
                beginFrame();
            }
            return value;
        }

        @Override
        public int read(byte[] bytes, int offset, int length) throws IOException {
            int count = delegate.read(bytes, offset, length);
            if (count > 0) {
                beginFrame();
            }
            return count;
        }

        private void beginFrame() {
            if (frameDeadline == null) {
                frameDeadline = deadlines.schedule(() -> {
                            log(NetworkEvent.FRAME_TIMEOUT);
                            closeWithFailure(new IOException("TCP frame deadline exceeded"));
                        },
                        config.maxFrameDuration().toMillis(), TimeUnit.MILLISECONDS);
            }
        }

        private void finishFrame() {
            if (frameDeadline != null) {
                frameDeadline.cancel(false);
                frameDeadline = null;
            }
        }

        @Override
        public void close() throws IOException {
            finishFrame();
            delegate.close();
        }
    }

    private static final class PendingRequest {
        private final String action;
        private final CompletableFuture<ResponseFrame> future = new CompletableFuture<>();
        private volatile ScheduledFuture<?> timeout;

        private PendingRequest(String action) {
            this.action = action;
        }
    }

    public record ResponseFrame(ProtocolEnvelope envelope, FrameType frameType, byte[] binaryContent) {
        public ResponseFrame {
            Objects.requireNonNull(envelope, "envelope");
            Objects.requireNonNull(frameType, "frameType");
            binaryContent = binaryContent == null ? null : binaryContent.clone();
        }

        @Override
        public byte[] binaryContent() {
            return binaryContent == null ? null : binaryContent.clone();
        }
    }

    private record OutboundFrame(FrameType type, byte[] payload, boolean poison) {
        private OutboundFrame(FrameType type, byte[] payload) {
            this(type, payload.clone(), false);
        }

        private static OutboundFrame poisonPill() {
            return new OutboundFrame(FrameType.JSON, new byte[0], true);
        }

        private int wireBytes() {
            return poison ? 0 : Integer.BYTES + 1 + payload.length;
        }
    }

    private static void log(NetworkEvent event) {
        LOGGER.log(Level.INFO, "TCP client network classification: {0}", event.name());
    }

    private enum NetworkEvent {
        CONNECTING,
        CONNECTED,
        CONNECT_FAILED,
        HANDSHAKE_TIMEOUT,
        HANDSHAKE_INTERRUPTED,
        HANDSHAKE_FAILED,
        REQUEST_TIMEOUT,
        HEARTBEAT_FAILED,
        IDLE_TIMEOUT,
        FRAME_TIMEOUT,
        READ_REJECTED,
        READ_FAILED,
        REMOTE_DISCONNECT,
        WRITE_TIMEOUT,
        WRITE_FAILED,
        OUTBOUND_REJECTED,
        EVENT_HANDLER_FAILED,
        WORKER_FAILED,
        SESSION_CLOSED
    }
}
