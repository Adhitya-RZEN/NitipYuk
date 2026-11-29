package id.nitipyuk.server;

import id.nitipyuk.server.auth.AuthenticationRequestHandler;
import id.nitipyuk.server.attachment.AttachmentService;
import id.nitipyuk.server.discovery.UdpDiscoveryServer;
import id.nitipyuk.server.messaging.MessagingService;
import id.nitipyuk.server.network.ApplicationRequestHandler;
import id.nitipyuk.server.network.P1RequestHandler;
import id.nitipyuk.server.network.SessionEventPublisher;
import id.nitipyuk.server.network.TcpServer;
import id.nitipyuk.server.network.TcpServerConfig;
import id.nitipyuk.server.order.BudgetRequestHandler;
import id.nitipyuk.server.order.BudgetService;
import id.nitipyuk.server.order.OrderExpiryWorker;
import id.nitipyuk.server.order.OrderRequestHandler;
import id.nitipyuk.server.order.OrderService;
import id.nitipyuk.server.persistence.SqliteDatabase;
import id.nitipyuk.server.persistence.IdempotencyStore;
import id.nitipyuk.server.persistence.UserAccountRepository;
import id.nitipyuk.server.persistence.WriteCoordinator;
import id.nitipyuk.server.security.PasswordHasher;
import id.nitipyuk.server.security.SessionRegistry;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Clock;
import java.time.Duration;
import java.util.concurrent.CountDownLatch;

/** Local/private TCP authentication server composition root. Defaults to IPv4 loopback only. */
public final class AuthenticationServerApplication {
    private AuthenticationServerApplication() { }

    public static void main(String[] args) throws Exception {
        Options options = parse(args);
        if (options.help()) {
            System.out.println("Usage: AuthenticationServerApplication [--bind 127.0.0.1] [--port 5050] "
                    + "[--udp-port 5051] [--db data/nitipyuk.sqlite]");
            return;
        }

        Path databasePath = options.databasePath().toAbsolutePath().normalize();
        Path parent = databasePath.getParent();
        if (parent != null) {
            Files.createDirectories(parent);
        }

        SqliteDatabase database = new SqliteDatabase(databasePath);
        WriteCoordinator writes = new WriteCoordinator(database);
        UserAccountRepository accounts = new UserAccountRepository(database, writes);
        TcpServerConfig defaults = TcpServerConfig.defaults();
        TcpServerConfig config = new TcpServerConfig(options.bindAddress(), options.port(),
                defaults.maxSessions(), defaults.idleReadTimeout(), defaults.maxFrameDuration(),
                defaults.maxWriteDuration(), defaults.maxOutboundMessages(), defaults.maxOutboundBytes());
        SessionRegistry sessions = new SessionRegistry(
                Duration.ofHours(12), config.maxSessions(), Clock.systemUTC());
        AuthenticationRequestHandler handler = new AuthenticationRequestHandler(
                accounts, new PasswordHasher(), sessions);
        IdempotencyStore operations = new IdempotencyStore(writes);
        SessionEventPublisher events = new SessionEventPublisher(database, sessions);
        OrderService orders = new OrderService(database, writes, operations);
        OrderExpiryWorker expiryWorker = new OrderExpiryWorker(orders);
        BudgetRequestHandler budgets = new BudgetRequestHandler(
                new BudgetService(database, writes, operations), sessions, events::publishBudgetChanged);
        P1RequestHandler p1 = new P1RequestHandler(
                new MessagingService(database, writes, operations), new AttachmentService(database, writes, operations),
                budgets, sessions, events);
        ApplicationRequestHandler applicationHandler = new ApplicationRequestHandler(
                handler, new OrderRequestHandler(orders, sessions, events::publishOrderChanged), p1);
        TcpServer server = new TcpServer(config, ApplicationRequestHandler.ALL_ACTIONS, applicationHandler);
        server.start();
        events.attach(server);
        UdpDiscoveryServer discovery = new UdpDiscoveryServer(
                options.bindAddress(), server.localPort(), options.udpPort());
        try {
            discovery.start();
        } catch (Exception failure) {
            server.close();
            throw failure;
        }
        expiryWorker.start();

        CountDownLatch shutdown = new CountDownLatch(1);
        Thread shutdownHook = new Thread(() -> {
            expiryWorker.close();
            discovery.close();
            server.close();
            shutdown.countDown();
        }, "nitipyuk-auth-shutdown");
        Runtime.getRuntime().addShutdownHook(shutdownHook);
        System.out.printf("NitipYuk server listening on %s:%d (discovery UDP %d; SQLite: %s)%n",
                options.bindAddress().getHostAddress(), server.localPort(), discovery.localPort(), databasePath);
        try {
            shutdown.await();
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
            expiryWorker.close();
            discovery.close();
            server.close();
        }
    }

    private static Options parse(String[] args) throws UnknownHostException {
        InetAddress bind = InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
        int port = 5050;
        int udpPort = 5051;
        Path databasePath = Path.of("data", "nitipyuk.sqlite");
        boolean help = false;
        for (int index = 0; index < args.length; index++) {
            switch (args[index]) {
                case "--bind" -> bind = parseBind(requireValue(args, ++index, "--bind"));
                case "--port" -> port = Integer.parseInt(requireValue(args, ++index, "--port"));
                case "--udp-port" -> udpPort = Integer.parseInt(requireValue(args, ++index, "--udp-port"));
                case "--db" -> databasePath = Path.of(requireValue(args, ++index, "--db"));
                case "--help", "-h" -> help = true;
                default -> throw new IllegalArgumentException("Unknown server option: " + args[index]);
            }
        }
        if (databasePath.toString().isBlank()) {
            throw new IllegalArgumentException("Database path is required");
        }
        // TcpServerConfig rejects non-local and non-private bind addresses.
        if (udpPort < 0 || udpPort > 65535) {
            throw new IllegalArgumentException("UDP discovery port must be 0..65535");
        }
        return new Options(bind, port, udpPort, databasePath, help);
    }

    private static String requireValue(String[] args, int index, String option) {
        if (index >= args.length || args[index].startsWith("--")) {
            throw new IllegalArgumentException("Missing value for " + option);
        }
        return args[index];
    }

    static InetAddress parseBind(String value) throws UnknownHostException {
        if (value.equalsIgnoreCase("localhost")) {
            return InetAddress.getByAddress(new byte[] {127, 0, 0, 1});
        }
        if (value.matches("[0-9]{1,3}(\\.[0-9]{1,3}){3}")) {
            String[] octets = value.split("\\.");
            byte[] address = new byte[4];
            for (int index = 0; index < octets.length; index++) {
                int octet = Integer.parseInt(octets[index]);
                if (octet > 255) {
                    throw new IllegalArgumentException("IPv4 bind octets must be between 0 and 255");
                }
                address[index] = (byte) octet;
            }
            return InetAddress.getByAddress(address);
        }
        if (value.indexOf(':') >= 0 && value.matches("[0-9a-fA-F:]+")) {
            // The colon and hexadecimal-only grammar make this a numeric IPv6 literal, not a hostname.
            return InetAddress.getByName(value);
        }
        throw new IllegalArgumentException("Bind value must be a numeric IP address or localhost");
    }

    private record Options(InetAddress bindAddress, int port, int udpPort, Path databasePath, boolean help) { }
}
