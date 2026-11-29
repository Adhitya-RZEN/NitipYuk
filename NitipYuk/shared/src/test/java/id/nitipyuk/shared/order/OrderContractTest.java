package id.nitipyuk.shared.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.Gson;
import com.google.gson.JsonArray;
import com.google.gson.JsonObject;
import id.nitipyuk.shared.protocol.FrameCodec;
import id.nitipyuk.shared.protocol.ProtocolEnvelope;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OrderContractTest {
    @Test
    void exposesOnlyTheDocumentedP0Actions() {
        assertEquals(Set.of("ORDER_LIST", "ORDER_GET", "MY_ORDERS", "ORDER_HISTORY", "OPERATION_STATUS",
                "DASHBOARD_SUMMARY", "ORDER_CREATE", "ORDER_UPDATE", "ORDER_ACCEPT", "ORDER_CANCEL", "ORDER_TRANSITION",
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
    void orderSummaryRejectsOverflowAndSelfAssignmentAndMissingDeliveryCost() {
        UUID requester = UUID.randomUUID();
        assertThrows(IllegalArgumentException.class, () -> summary(requester, null,
                OrderStatus.OPEN, Long.MAX_VALUE, 1, null));
        assertThrows(IllegalArgumentException.class, () -> summary(requester, requester,
                OrderStatus.ACCEPTED, 10, 0, null));
        assertThrows(IllegalArgumentException.class, () -> summary(UUID.randomUUID(), UUID.randomUUID(),
                OrderStatus.DELIVERING, 10, 0, null));
    }

    @Test
    void maximumDocumentedOrderListPageFitsTheV1JsonFrame() throws Exception {
        var gson = new Gson();
        JsonArray orders = new JsonArray();
        for (int index = 0; index < 10; index++) {
            UUID runner = UUID.randomUUID();
            OrderListItem item = new OrderListItem(
                    UUID.randomUUID(), "<".repeat(32), UUID.randomUUID(), "<".repeat(80),
                    runner, "<".repeat(80), "<".repeat(120), "<".repeat(160),
                    Long.MAX_VALUE - 1, 1, null, OrderStatus.ACCEPTED,
                    Long.MAX_VALUE, 2, 0, 0, 0L);
            orders.add(gson.toJsonTree(item));
        }
        JsonObject page = new JsonObject();
        page.add("orders", orders);
        page.addProperty("page", 0);
        page.addProperty("pageSize", 10);
        page.addProperty("totalItems", 10);
        page.addProperty("hasMore", false);

        byte[] response = ProtocolEnvelope.success(UUID.randomUUID().toString(), "ORDER_LIST", page).toJsonBytes();
        assertTrue(response.length < FrameCodec.MAX_JSON_PAYLOAD_BYTES,
                "maximum legal listing page must fit a single V1 JSON frame");
    }

    @Test
    void systemHistoryMustBeClearlyIdentified() {
        assertThrows(IllegalArgumentException.class, () -> new OrderHistoryEntry(
                UUID.randomUUID(), null, "Requester", null, OrderStatus.EXPIRED,
                "Deadline passed", 1_800_000_000_000L, 2));
    }

    private static OrderSummary summary(UUID requester, UUID runner, OrderStatus status,
            long budget, long fee, Long actualCost) {
        return new OrderSummary(UUID.randomUUID(), "NY-123456789012", requester, "Requester",
                runner, runner == null ? null : "Runner", "Titipan", "", "Kantin Utama", null, "",
                budget, fee, actualCost, status, 2_000_000_000_000L, 2,
                1_800_000_000_000L, 1_800_000_000_100L,
                runner == null ? null : 1_800_000_000_000L);
    }
}
