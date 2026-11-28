package id.nitipyuk.shared.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OrderContractTest {
    @Test
    void exposesOnlyTheDocumentedP0Actions() {
        assertEquals(Set.of("ORDER_LIST", "ORDER_GET", "MY_ORDERS", "ORDER_HISTORY", "OPERATION_STATUS",
                "ORDER_CREATE", "ORDER_UPDATE", "ORDER_ACCEPT", "ORDER_CANCEL", "ORDER_TRANSITION",
                "ORDER_CONFIRM"), OrderActions.ALL);
    }

    @Test
    void orderSummaryRejectsOverBudgetActualCost() {
        assertThrows(IllegalArgumentException.class, () -> new OrderSummary(
                UUID.randomUUID(), "NY-123456789012", UUID.randomUUID(), "Requester",
                UUID.randomUUID(), "Runner", "Susu", "", "Kantin Utama", null, "",
                20_000, 2_000, 20_001L, OrderStatus.DELIVERING,
                2_000_000_000_000L, 2, 1_800_000_000_000L, 1_800_000_000_100L, 1_800_000_000_000L));
    }

    @Test
    void systemHistoryMustBeClearlyIdentified() {
        assertThrows(IllegalArgumentException.class, () -> new OrderHistoryEntry(
                UUID.randomUUID(), null, "Requester", null, OrderStatus.EXPIRED,
                "Deadline passed", 1_800_000_000_000L));
    }
}
