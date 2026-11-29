package id.nitipyuk.client.ui.marketplace;

import static org.junit.jupiter.api.Assertions.assertEquals;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;

class CoalescedUiEventsTest {
    @Test
    void eventBurstQueuesOneUiTaskAndCombinesRefreshEffects() {
        ArrayDeque<Runnable> uiTasks = new ArrayDeque<>();
        List<Integer> delivered = new ArrayList<>();
        CoalescedUiEvents events = new CoalescedUiEvents(uiTasks::add, delivered::add);
        events.activate(7);

        for (int index = 0; index < 20_000; index++) {
            events.submit(7, 1 << (index % 3));
        }

        assertEquals(1, uiTasks.size(), "a push burst must not create an unbounded JavaFX callback backlog");
        uiTasks.remove().run();
        assertEquals(List.of(7), delivered);
        assertEquals(0, uiTasks.size());
    }

    @Test
    void discardsOldSessionHintsAndSchedulesCurrentSessionHints() {
        ArrayDeque<Runnable> uiTasks = new ArrayDeque<>();
        List<Integer> delivered = new ArrayList<>();
        CoalescedUiEvents events = new CoalescedUiEvents(uiTasks::add, delivered::add);
        events.activate(10);
        events.submit(10, 1);
        events.activate(11);
        events.submit(11, 4);

        assertEquals(1, uiTasks.size());
        uiTasks.remove().run();
        assertEquals(List.of(), delivered, "the previously queued task must not apply an old session hint");
        assertEquals(1, uiTasks.size(), "new-session hints received during the old task must be retained");
        uiTasks.remove().run();
        assertEquals(List.of(4), delivered);
    }

    @Test
    void eventsArrivingDuringRefreshAreCoalescedIntoOneFollowUpTask() {
        ArrayDeque<Runnable> uiTasks = new ArrayDeque<>();
        List<Integer> delivered = new ArrayList<>();
        CoalescedUiEvents[] holder = new CoalescedUiEvents[1];
        holder[0] = new CoalescedUiEvents(uiTasks::add, effect -> {
            delivered.add(effect);
            if (effect == 1) {
                holder[0].submit(3, 2);
                holder[0].submit(3, 4);
            }
        });
        holder[0].activate(3);
        holder[0].submit(3, 1);

        uiTasks.remove().run();
        assertEquals(1, uiTasks.size());
        uiTasks.remove().run();
        assertEquals(List.of(1, 6), delivered);
    }
}
