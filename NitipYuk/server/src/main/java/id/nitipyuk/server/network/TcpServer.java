package id.nitipyuk.server.network;

import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import id.nitipyuk.shared.protocol.FrameCodec;
import id.nitipyuk.shared.protocol.FrameType;
import id.nitipyuk.shared.protocol.MessageType;
import id.nitipyuk.shared.protocol.ProtocolEnvelope;
import id.nitipyuk.shared.protocol.ProtocolError;
import id.nitipyuk.shared.protocol.ProtocolErrorCode;
import id.nitipyuk.shared.protocol.WireFrame;
import id.nitipyuk.shared.protocol.P1Actions;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.time.Duration;
import java.util.ArrayList;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ScheduledFuture;
import java.util.concurrent.ScheduledThreadPoolExecutor;
import java.util.concurrent.Semaphore;
import java.util.concurrent.ThreadFactory;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiPredicate;
import java.util.logging.Level;
import java.util.logging.Logger;

/** A bounded direct-Java TCP listener with one reader and one writer per session. */
public final class TcpServer implements AutoCloseable {
    private static final Logger LOGGER = Logger.getLogger(TcpServer.class.getName());

    private final TcpServerConfig config;
    private final Set<String> allowedActions;
    private final TcpRequestHandler requestHandler;
    private final Semaphore permits;
    private final Set<Session> sessions = ConcurrentHashMap.newKeySet();
    private final ThreadPoolExecutor readers;
    private final ThreadPoolExecutor writers;
    private final ScheduledThreadPoolExecutor deadlines;
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final Object lifecycleLock = new Object();
    private volatile ServerSocket listener;
    private volatile Thread acceptThread;
    private volatile BiPredicate<UUID, UUID> eventSessionValidator = (connectionId, generation) -> false;

    public TcpServer(TcpServerConfig config, Set<String> allowedActions, TcpRequestHandler requestHandler) {
        this.config = Objects.requireNonNull(config, "config");
        this.allowedActions = Set.copyOf(Objects.requireNonNull(allowedActions, "allowedActions"));
        if (this.allowedActions.stream().anyMatch(action -> action == null || action.isBlank()
                || action.length() > 64 || action.equals("HELLO") || action.equals("PING"))) {
            throw new IllegalArgumentException("Action allowlist contains a reserved or invalid action");
        }
        this.requestHandler = Objects.requireNonNull(requestHandler, "requestHandler");
        this.permits = new Semaphore(config.maxSessions());
        this.readers = fixedBoundedPool(config.maxSessions(), "nitipyuk-tcp-reader-");
        this.writers = fixedBoundedPool(config.maxSessions(), "nitipyuk-tcp-writer-");
        this.deadlines = new ScheduledThreadPoolExecutor(1, namedThreadFactory("nitipyuk-tcp-deadline-"));
        this.deadlines.setRemoveOnCancelPolicy(true);
    }

    public void start() throws IOException {
        synchronized (lifecycleLock) {
            if (closed.get()) {
                throw new IllegalStateException("TCP server is closed");
            }
            if (!started.compareAndSet(false, true)) {
                throw new IllegalStateException("TCP server can only be started once");
            }

            ServerSocket socket = new ServerSocket();
            try {
                socket.setReuseAddress(true);
                socket.bind(new InetSocketAddress(config.bindAddress(), config.port()), config.maxSessions() * 2);
                listener = socket;
                Thread thread = namedThreadFactory("nitipyuk-tcp-acceptor-").newThread(this::acceptLoop);
                acceptThread = thread;
                thread.start();
            } catch (IOException | RuntimeException exception) {
                closeQuietly(socket);
                if (listener == socket) {
                    listener = null;
                }
                close();
                throw exception;
            }
        }
    }

    public int localPort() {
        ServerSocket socket = listener;
        if (!started.get() || socket == null || socket.isClosed()) {
            throw new IllegalStateException("TCP server is not listening");
        }
        return socket.getLocalPort();
    }

    public int activeSessionCount() {
        return sessions.size();
    }

    /** Installs the authentication-generation check used when a queued private event reaches the writer. */
    public void setEventSessionValidator(BiPredicate<UUID, UUID> validator) {
        eventSessionValidator = Objects.requireNonNull(validator, "validator");
    }

    /** Enqueues an event for a specific authentication generation, rejecting stale login generations. */
    public boolean publishEvent(UUID connectionId, UUID generation, ProtocolEnvelope event) {
        Objects.requireNonNull(connectionId, "connectionId");
        Objects.requireNonNull(generation, "generation");
        Objects.requireNonNull(event, "event");
        if (event.type() != MessageType.EVENT || !eventSessionValidator.test(connectionId, generation)) {
            return false;
        }
        String targetId = connectionId.toString();
        for (Session session : sessions) {
            if (session.id.equals(targetId)) {
                return session.enqueue(event, generation);
            }
        }
        return false;
    }

    private void acceptLoop() {
        while (!closed.get()) {
            try {
                Socket socket = listener.accept();
                if (closed.get()) {
                    closeQuietly(socket);
                    return;
                }
                socket.setTcpNoDelay(true);
                socket.setKeepAlive(true);
                socket.setSoTimeout(TcpServerConfig.millis(config.idleReadTimeout(), "idleReadTimeout"));
                Session session = new Session(socket);
                boolean admitted;
                synchronized (lifecycleLock) {
                    admitted = !closed.get() && permits.tryAcquire();
                    if (admitted) {
                        sessions.add(session);
                    }
                }
                if (!admitted) {
                    closeQuietly(socket);
                    if (closed.get()) {
                        return;
                    }
                    continue;
                }
                try {
                    session.start();
                } catch (RuntimeException exception) {
                    session.close();
                    throw exception;
                }
            } catch (SocketException exception) {
                if (!closed.get()) {
                    logDisconnect("listener socket error");
                    close();
                }
                return;
            } catch (IOException | RuntimeException exception) {
                if (!closed.get()) {
                    logDisconnect("connection setup error");
                }
            }
        }
    }

    private void sessionClosed(Session session) {
        if (sessions.remove(session)) {
            permits.release();
        }
    }

    @Override
    public void close() {
        ServerSocket socket;
        synchronized (lifecycleLock) {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            socket = listener;
            listener = null;
        }
        closeQuietly(socket);
        for (Session session : new ArrayList<>(sessions)) {
            session.close();
        }
        readers.shutdownNow();
        writers.shutdownNow();
        deadlines.shutdownNow();
        join(acceptThread, Duration.ofSeconds(2));
        await(readers, Duration.ofSeconds(2));
        await(writers, Duration.ofSeconds(2));
        await(deadlines, Duration.ofSeconds(2));
    }

    private static ThreadPoolExecutor fixedBoundedPool(int size, String name) {
        return new ThreadPoolExecutor(size, size, 0, TimeUnit.MILLISECONDS, new ArrayBlockingQueue<>(size),
                namedThreadFactory(name), new ThreadPoolExecutor.AbortPolicy());
    }

    private static ThreadFactory namedThreadFactory(String prefix) {
        AtomicLong ids = new AtomicLong();
        return task -> {
            Thread thread = new Thread(task, prefix + ids.incrementAndGet());
            thread.setDaemon(false);
            thread.setUncaughtExceptionHandler((ignored, failure) -> logDisconnect("worker terminated"));
            return thread;
        };
    }

    private static void logDisconnect(String classification) {
        LOGGER.log(Level.FINE, "TCP {0}", classification);
    }

    private static void closeQuietly(AutoCloseable closeable) {
        if (closeable != null) {
            try {
                closeable.close();
            } catch (Exception ignored) {
                // Closing is best-effort; the owning session still releases its bounded slot.
            }
        }
    }

    private static void join(Thread thread, Duration timeout) {
        if (thread == null || thread == Thread.currentThread()) {
            return;
        }
        try {
            thread.join(timeout.toMillis());
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }

    private static void await(ThreadPoolExecutor executor, Duration timeout) {
        try {
            if (!executor.awaitTermination(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException exception) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private static void await(ScheduledThreadPoolExecutor executor, Duration timeout) {
        try {
            if (!executor.awaitTermination(timeout.toMillis(), TimeUnit.MILLISECONDS)) {
                executor.shutdownNow();
            }
        } catch (InterruptedException exception) {
            executor.shutdownNow();
            Thread.currentThread().interrupt();
        }
    }

    private final class Session implements AutoCloseable {
        private final Socket socket;
        private final String id = UUID.randomUUID().toString();
        private final ArrayBlockingQueue<OutboundFrame> outbound = new ArrayBlockingQueue<>(config.maxOutboundMessages());
        private final Object outboundLock = new Object();
        private final Object handlerLifecycleLock = new Object();
        private final AtomicLong queuedBytes = new AtomicLong();
        private final AtomicBoolean sessionClosed = new AtomicBoolean();
        private final AtomicBoolean closeAfterFlush = new AtomicBoolean();
        private volatile Thread readerThread;
        private volatile Thread writerThread;
        private volatile boolean helloComplete;
        private boolean handlerOpened;

        private Session(Socket socket) {
            this.socket = socket;
        }

        private void start() {
            synchronized (handlerLifecycleLock) {
                if (sessionClosed.get()) {
                    return;
                }
                handlerOpened = true;
                requestHandler.connectionOpened(id);
            }
            writers.execute(this::writeLoop);
            readers.execute(this::readLoop);
        }

        private void readLoop() {
            readerThread = Thread.currentThread();
            FrameDeadlineInputStream deadlineInput = null;
            try {
                deadlineInput = new FrameDeadlineInputStream(socket.getInputStream());
                while (!sessionClosed.get() && !closeAfterFlush.get()) {
                    WireFrame frame;
                    try {
                        frame = FrameCodec.read(deadlineInput);
                    } finally {
                        deadlineInput.finishFrame();
                    }
                    if (frame == null) {
                        break;
                    }
                    if (frame.type() == FrameType.JSON) {
                        processRequest(ProtocolEnvelope.fromJsonBytes(frame.payload()), null);
                    } else {
                        FrameCodec.BinaryPayload binary = FrameCodec.decodeBinaryPayload(frame);
                        processRequest(ProtocolEnvelope.fromJsonBytes(binary.metadata()), binary.content());
                    }
                }
            } catch (IOException | RuntimeException exception) {
                if (!sessionClosed.get()) {
                    logDisconnect("session input rejected or disconnected");
                }
            } finally {
                if (deadlineInput != null) {
                    deadlineInput.finishFrame();
                }
                if (!closeAfterFlush.get()) {
                    close();
                }
            }
        }

        private void processRequest(ProtocolEnvelope request) throws IOException {
            processRequest(request, null);
        }

        private void processRequest(ProtocolEnvelope request, byte[] binaryContent) throws IOException {
            if (request.type() != MessageType.REQUEST) {
                throw new IOException("Client messages must be requests");
            }
            String action = request.action();
            if (!helloComplete) {
                if (binaryContent != null || !"HELLO".equals(action)) {
                    respondFailure(request, ProtocolErrorCode.INVALID_REQUEST, "HELLO is required first.", true);
                    return;
                }
                JsonObject payload = request.payload();
                JsonPrimitive version = payload.size() == 1 && payload.has("protocolVersion")
                        ? payload.getAsJsonPrimitive("protocolVersion") : null;
                if (version == null || !version.isNumber() || !"1".equals(version.getAsString())) {
                    respondFailure(request, ProtocolErrorCode.UNSUPPORTED_VERSION,
                            "This client protocol version is not supported.", true);
                    return;
                }
                helloComplete = true;
                JsonObject response = new JsonObject();
                response.addProperty("protocolVersion", 1);
                enqueue(ProtocolEnvelope.success(request.requestId(), "HELLO", response));
                return;
            }

            if (binaryContent != null && !P1Actions.ATTACHMENT_UPLOAD.equals(action)) {
                respondFailure(request, ProtocolErrorCode.INVALID_REQUEST,
                        "Binary frame is not valid for this action.", false);
            } else if (binaryContent == null && P1Actions.ATTACHMENT_UPLOAD.equals(action)) {
                respondFailure(request, ProtocolErrorCode.INVALID_REQUEST,
                        "Receipt upload requires a binary frame.", false);
            } else if ("HELLO".equals(action)) {
                respondFailure(request, ProtocolErrorCode.INVALID_REQUEST, "HELLO has already completed.", false);
            } else if ("PING".equals(action)) {
                if (request.operationId() != null || !request.payload().isEmpty()) {
                    respondFailure(request, ProtocolErrorCode.INVALID_REQUEST, "PING does not accept a payload.", false);
                    return;
                }
                JsonObject payload = new JsonObject();
                payload.addProperty("pong", true);
                enqueue(ProtocolEnvelope.success(request.requestId(), "PING", payload));
            } else if (!allowedActions.contains(action)) {
                respondFailure(request, ProtocolErrorCode.INVALID_REQUEST, "Action is not enabled.", false);
            } else {
                dispatchRequest(request, binaryContent);
            }
        }

        private void dispatchRequest(ProtocolEnvelope request, byte[] binaryContent) {
            if (sessionClosed.get()) {
                return;
            }
            try {
                TcpRequestResult result = Objects.requireNonNull(requestHandler.handleFrame(id, request, binaryContent),
                        "Request handler returned null");
                ProtocolEnvelope response = ProtocolEnvelope.success(
                        request.requestId(), request.action(), result.payload());
                if (result.binaryContent() == null) {
                    enqueue(response);
                } else {
                    enqueueBinary(response, result.binaryContent());
                }
            } catch (TcpRequestException rejection) {
                enqueue(ProtocolEnvelope.failure(request.requestId(), request.action(), rejection.error()));
            } catch (Exception exception) {
                logDisconnect("request handler failed");
                respondFailure(request, ProtocolErrorCode.INTERNAL_ERROR, "The request could not be completed.", false);
            }
        }

        private void respondFailure(ProtocolEnvelope request, ProtocolErrorCode code, String message, boolean closeAfter) {
            if (closeAfter) {
                closeAfterFlush.set(true);
            }
            enqueue(ProtocolEnvelope.failure(request.requestId(), request.action(), new ProtocolError(code, message)));
        }

        private boolean enqueue(ProtocolEnvelope envelope) {
            final byte[] json;
            try {
                json = envelope.toJsonBytes();
            } catch (IOException exception) {
                close();
                return false;
            }
            return enqueue(FrameType.JSON, json, null);
        }

        private boolean enqueue(ProtocolEnvelope event, UUID expectedGeneration) {
            if (event.type() != MessageType.EVENT || expectedGeneration == null) {
                return false;
            }
            final byte[] json;
            try {
                json = event.toJsonBytes();
            } catch (IOException exception) {
                close();
                return false;
            }
            return enqueue(FrameType.JSON, json, expectedGeneration);
        }

        private boolean enqueueBinary(ProtocolEnvelope envelope, byte[] content) {
            final byte[] payload;
            try {
                payload = FrameCodec.encodeBinaryPayload(envelope.toJsonBytes(), content);
            } catch (IOException exception) {
                close();
                return false;
            }
            return enqueue(FrameType.BINARY, payload, null);
        }

        private boolean enqueue(FrameType type, byte[] payload, UUID expectedGeneration) {
            OutboundFrame frame = new OutboundFrame(type, payload, expectedGeneration);
            synchronized (outboundLock) {
                if (sessionClosed.get() || outbound.size() >= config.maxOutboundMessages()
                        || queuedBytes.get() + frame.wireBytes() > config.maxOutboundBytes()) {
                    close();
                    return false;
                }
                queuedBytes.addAndGet(frame.wireBytes());
                if (!outbound.offer(frame)) {
                    queuedBytes.addAndGet(-frame.wireBytes());
                    close();
                    return false;
                }
            }
            return true;
        }

        private void releaseOutboundBytes(long bytes) {
            synchronized (outboundLock) {
                queuedBytes.updateAndGet(value -> Math.max(0, value - bytes));
            }
        }

        private void writeLoop() {
            writerThread = Thread.currentThread();
            try (OutputStream output = socket.getOutputStream()) {
                while (!sessionClosed.get()) {
                    OutboundFrame frame = outbound.take();
                    if (frame.poison()) {
                        break;
                    }
                    if (frame.expectedGeneration() != null
                            && !eventSessionValidator.test(UUID.fromString(id), frame.expectedGeneration())) {
                        releaseOutboundBytes(frame.wireBytes());
                        continue;
                    }
                    ScheduledFuture<?> timeout = null;
                    try {
                        timeout = deadlines.schedule(this::close,
                                config.maxWriteDuration().toMillis(), TimeUnit.MILLISECONDS);
                        FrameCodec.write(new WireFrame(frame.type(), frame.payload()), output);
                    } finally {
                        if (timeout != null) {
                            timeout.cancel(false);
                        }
                        releaseOutboundBytes(frame.wireBytes());
                    }
                    if (closeAfterFlush.get() && outbound.isEmpty()) {
                        break;
                    }
                }
            } catch (IOException | InterruptedException exception) {
                if (exception instanceof InterruptedException) {
                    Thread.currentThread().interrupt();
                }
            } finally {
                close();
            }
        }

        @Override
        public void close() {
            if (!sessionClosed.compareAndSet(false, true)) {
                return;
            }
            synchronized (handlerLifecycleLock) {
                if (handlerOpened) {
                    try {
                        requestHandler.connectionClosed(id);
                    } catch (RuntimeException exception) {
                        logDisconnect("connection cleanup failed");
                    }
                }
            }
            closeQuietly(socket);
            synchronized (outboundLock) {
                outbound.clear();
                queuedBytes.set(0);
            }
            Thread writer = writerThread;
            if (writer != null && writer != Thread.currentThread()) {
                writer.interrupt();
            }
            Thread reader = readerThread;
            if (reader != null && reader != Thread.currentThread()) {
                reader.interrupt();
            }
            sessionClosed(this);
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
                    frameDeadline = deadlines.schedule(Session.this::close,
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
    }

    private record OutboundFrame(FrameType type, byte[] payload, UUID expectedGeneration, boolean poison) {
        private OutboundFrame(FrameType type, byte[] payload, UUID expectedGeneration) {
            this(type, payload.clone(), expectedGeneration, false);
        }

        private static OutboundFrame poisonPill() {
            return new OutboundFrame(FrameType.JSON, new byte[0], null, true);
        }

        private int wireBytes() {
            return poison ? 0 : Integer.BYTES + 1 + payload.length;
        }
    }
}
