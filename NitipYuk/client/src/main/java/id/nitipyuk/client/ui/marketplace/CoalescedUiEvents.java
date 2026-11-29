package id.nitipyuk.client.ui.marketplace;

import java.util.Objects;
import java.util.concurrent.Executor;
import java.util.function.IntConsumer;

/** Keeps push-event work bounded to one queued UI task and coalesces refresh hints. */
final class CoalescedUiEvents {
    private final Object lock = new Object();
    private final Executor uiDispatcher;
    private final IntConsumer handler;
    private long generation;
    private int pendingEffects;
    private boolean drainQueued;

    CoalescedUiEvents(Executor uiDispatcher, IntConsumer handler) {
        this.uiDispatcher = Objects.requireNonNull(uiDispatcher, "uiDispatcher");
        this.handler = Objects.requireNonNull(handler, "handler");
    }

    void activate(long sessionGeneration) {
        synchronized (lock) {
            generation = sessionGeneration;
            pendingEffects = 0;
        }
    }

    void submit(long sessionGeneration, int effect) {
        if (effect == 0) return;
        synchronized (lock) {
            if (generation != sessionGeneration) return;
            pendingEffects |= effect;
            queueDrainLocked(sessionGeneration);
        }
    }

    private void queueDrainLocked(long sessionGeneration) {
        if (!drainQueued) {
            drainQueued = true;
            uiDispatcher.execute(() -> drain(sessionGeneration));
        }
    }

    private void drain(long expectedGeneration) {
        int effects;
        synchronized (lock) {
            if (generation != expectedGeneration) {
                drainQueued = false;
                if (pendingEffects != 0) queueDrainLocked(generation);
                return;
            }
            effects = pendingEffects;
            pendingEffects = 0;
        }
        try {
            if (effects != 0) handler.accept(effects);
        } finally {
            synchronized (lock) {
                drainQueued = false;
                if (pendingEffects != 0) queueDrainLocked(generation);
            }
        }
    }
}
