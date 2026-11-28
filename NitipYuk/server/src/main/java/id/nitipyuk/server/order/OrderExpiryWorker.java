package id.nitipyuk.server.order;

import java.sql.SQLException;
import java.util.Objects;
import java.util.concurrent.Executors;
import java.util.concurrent.ScheduledExecutorService;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Single bounded daemon worker for eventual expiry sweep; public queries also enforce the deadline predicate. */
public final class OrderExpiryWorker implements AutoCloseable {
    private static final Logger LOGGER = Logger.getLogger(OrderExpiryWorker.class.getName());
    private final OrderService orders;
    private final ScheduledExecutorService worker;
    private final AtomicBoolean closed = new AtomicBoolean();
    private final AtomicBoolean started = new AtomicBoolean();

    public OrderExpiryWorker(OrderService orders) {
        this.orders = Objects.requireNonNull(orders, "orders");
        worker = Executors.newSingleThreadScheduledExecutor(task -> {
            Thread thread = new Thread(task, "nitipyuk-order-expiry");
            thread.setDaemon(true);
            return thread;
        });
    }

    public void start() {
        if (closed.get() || !started.compareAndSet(false, true)) {
            throw new IllegalStateException("Expiry worker is closed");
        }
        worker.scheduleWithFixedDelay(this::sweep, 0, 1, TimeUnit.SECONDS);
    }

    private void sweep() {
        if (closed.get()) {
            return;
        }
        try {
            // Drain full batches so no expired OPEN record is left behind by a single pass.
            while (orders.expireDueInterruptibly() == 200 && !closed.get()) {
                // Continue on this one bounded worker; each batch releases the SQLite write lock.
            }
        } catch (InterruptedException exception) {
            if (!closed.get()) {
                Thread.currentThread().interrupt();
                LOGGER.log(Level.FINE, "Order expiry sweep was interrupted before acquiring the write lock.");
            }
        } catch (SQLException exception) {
            LOGGER.log(Level.WARNING, "Order expiry sweep failed; the next scheduled pass will retry.", exception);
        } catch (RuntimeException exception) {
            LOGGER.log(Level.WARNING, "Order expiry sweep failed; the next scheduled pass will retry.", exception);
        }
    }

    @Override
    public void close() {
        if (closed.compareAndSet(false, true)) {
            worker.shutdownNow();
            try {
                if (!worker.awaitTermination(2, TimeUnit.SECONDS)) {
                    LOGGER.log(Level.WARNING,
                            "Order expiry worker remains in an active SQLite operation after the shutdown wait; "
                                    + "queued lock acquisition is interruptible, but an active JDBC call cannot be forcibly cancelled; "
                                    + "SQLite busy_timeout bounds database lock waits.");
                }
            } catch (InterruptedException exception) {
                Thread.currentThread().interrupt();
            }
        }
    }
}
