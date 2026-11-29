package id.nitipyuk.server.discovery;

import id.nitipyuk.shared.discovery.DiscoveryProtocol;
import java.io.IOException;
import java.net.DatagramPacket;
import java.net.DatagramSocket;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.time.Duration;
import java.util.Iterator;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;

/** Bounded UDP discovery responder bound to one explicit loopback or private interface. */
public final class UdpDiscoveryServer implements AutoCloseable {
    private static final int MAX_TRACKED_SOURCES = 512;
    private static final long SOURCE_TTL_NANOS = Duration.ofMinutes(1).toNanos();
    private static final long MIN_REPLY_INTERVAL_NANOS = Duration.ofMillis(250).toNanos();

    private final InetAddress bindAddress;
    private final int tcpPort;
    private final int udpPort;
    private final Object lifecycleLock = new Object();
    private final AtomicBoolean started = new AtomicBoolean();
    private final AtomicBoolean closed = new AtomicBoolean();
    private final CountDownLatch stopped = new CountDownLatch(1);
    private final Map<String, Long> lastReplies = new LinkedHashMap<>();
    private volatile DatagramSocket socket;
    private volatile Thread worker;

    public UdpDiscoveryServer(InetAddress bindAddress, int tcpPort) {
        this(bindAddress, tcpPort, DiscoveryProtocol.DEFAULT_PORT);
    }

    /** Port zero is allowed for local tests; production should use the documented discovery port. */
    public UdpDiscoveryServer(InetAddress bindAddress, int tcpPort, int udpPort) {
        this.bindAddress = Objects.requireNonNull(bindAddress, "bindAddress");
        if (!DiscoveryProtocol.isAllowedPrivateAddress(bindAddress)) {
            throw new IllegalArgumentException("Discovery bind address must be loopback or private");
        }
        if (tcpPort < 1 || tcpPort > 65535) {
            throw new IllegalArgumentException("TCP port must be 1..65535");
        }
        if (udpPort < 0 || udpPort > 65535) {
            throw new IllegalArgumentException("UDP port must be 0..65535");
        }
        this.tcpPort = tcpPort;
        this.udpPort = udpPort;
    }

    public void start() throws IOException {
        synchronized (lifecycleLock) {
            if (closed.get()) {
                throw new IllegalStateException("Discovery server is closed");
            }
            if (!started.compareAndSet(false, true)) {
                throw new IllegalStateException("Discovery server can only be started once");
            }
            DatagramSocket candidate = new DatagramSocket(null);
            try {
                candidate.setReuseAddress(false);
                candidate.bind(new InetSocketAddress(bindAddress, udpPort));
                socket = candidate;
                Thread thread = new Thread(this::receiveLoop, "nitipyuk-udp-discovery");
                thread.setDaemon(true);
                worker = thread;
                thread.start();
            } catch (IOException | RuntimeException exception) {
                candidate.close();
                closed.set(true);
                stopped.countDown();
                throw exception;
            }
        }
    }

    public int localPort() {
        DatagramSocket current = socket;
        if (!started.get() || current == null) {
            throw new IllegalStateException("Discovery server has not started");
        }
        return current.getLocalPort();
    }

    public boolean awaitStopped(Duration timeout) throws InterruptedException {
        Objects.requireNonNull(timeout, "timeout");
        if (timeout.isNegative()) {
            throw new IllegalArgumentException("Timeout must not be negative");
        }
        return stopped.await(timeout.toMillis(), TimeUnit.MILLISECONDS);
    }

    @Override
    public void close() {
        DatagramSocket current;
        Thread thread;
        synchronized (lifecycleLock) {
            if (!closed.compareAndSet(false, true)) {
                return;
            }
            current = socket;
            thread = worker;
            if (!started.get()) {
                stopped.countDown();
            }
        }
        if (current != null) {
            current.close();
        }
        if (thread != null && thread != Thread.currentThread()) {
            try {
                thread.join(1_000);
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }
    }

    private void receiveLoop() {
        try {
            byte[] buffer = new byte[DiscoveryProtocol.MAX_DATAGRAM_BYTES + 1];
            while (!closed.get()) {
                DatagramPacket packet = new DatagramPacket(buffer, buffer.length);
                try {
                    socket.receive(packet);
                } catch (IOException exception) {
                    if (!closed.get()) {
                        close();
                    }
                    break;
                }
                if (packet.getLength() < 2 || packet.getLength() > DiscoveryProtocol.MAX_DATAGRAM_BYTES
                        || !DiscoveryProtocol.isAllowedPrivateAddress(packet.getAddress())) {
                    continue;
                }
                byte[] requestBytes = new byte[packet.getLength()];
                System.arraycopy(packet.getData(), packet.getOffset(), requestBytes, 0, packet.getLength());
                final DiscoveryProtocol.Request request;
                try {
                    request = DiscoveryProtocol.decodeRequest(requestBytes);
                } catch (IOException ignored) {
                    continue;
                }
                long now = System.nanoTime();
                if (!allowReply(packet.getAddress(), now)) {
                    continue;
                }
                byte[] response = DiscoveryProtocol.encodeResponse(request.nonce(), tcpPort);
                if (response.length > requestBytes.length * 2) {
                    continue;
                }
                DatagramPacket reply = new DatagramPacket(response, response.length,
                        packet.getAddress(), packet.getPort());
                try {
                    socket.send(reply);
                } catch (IOException exception) {
                    if (!closed.get()) {
                        close();
                    }
                    break;
                }
            }
        } catch (RuntimeException exception) {
            close();
        } finally {
            stopped.countDown();
        }
    }

    private synchronized boolean allowReply(InetAddress address, long now) {
        String key = address.getHostAddress();
        Iterator<Map.Entry<String, Long>> iterator = lastReplies.entrySet().iterator();
        while (iterator.hasNext()) {
            Map.Entry<String, Long> entry = iterator.next();
            if (now - entry.getValue() >= SOURCE_TTL_NANOS) {
                iterator.remove();
            }
        }
        Long previous = lastReplies.get(key);
        if (previous != null && now - previous < MIN_REPLY_INTERVAL_NANOS) {
            return false;
        }
        if (previous == null && lastReplies.size() >= MAX_TRACKED_SOURCES) {
            Iterator<String> oldest = lastReplies.keySet().iterator();
            if (oldest.hasNext()) {
                lastReplies.remove(oldest.next());
            }
        }
        lastReplies.put(key, now);
        return true;
    }
}
