package id.nitipyuk.client.ui.marketplace;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import id.nitipyuk.shared.order.OrderHistoryEntry;
import id.nitipyuk.shared.order.OrderStatus;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class MarketplaceHistoryPresentationTest {
    @Test
    void internalHistoryReasonsAreLocalizedAndUserCancellationReasonsRemainVerbatim() {
        assertEquals("Titipan dipublikasikan.", MarketplaceController.displayHistoryReason(
                entry(null, OrderStatus.OPEN, "")));
        assertEquals("Runner menerima titipan.", MarketplaceController.displayHistoryReason(
                entry(OrderStatus.OPEN, OrderStatus.ACCEPTED, "")));
        assertEquals("Detail titipan diperbarui.", MarketplaceController.displayHistoryReason(
                entry(OrderStatus.OPEN, OrderStatus.OPEN, "ORDER_UPDATED")));
        assertEquals("Runner memulai pembelian.",
                MarketplaceController.displayHistoryReason(entry(
                        OrderStatus.ACCEPTED, OrderStatus.PURCHASING, "RUNNER_STARTED_PURCHASE")));
        assertEquals("Biaya pembelian aktual dicatat.",
                MarketplaceController.displayHistoryReason(entry(
                        OrderStatus.PURCHASING, OrderStatus.DELIVERING, "RUNNER_RECORDED_PURCHASE_COST")));
        assertEquals("Runner menandai titipan sudah diserahkan.",
                MarketplaceController.displayHistoryReason(entry(
                        OrderStatus.DELIVERING, OrderStatus.DELIVERED, "RUNNER_REPORTED_DELIVERY")));
        assertEquals("Peminta mengonfirmasi penerimaan titipan.",
                MarketplaceController.displayHistoryReason(entry(
                        OrderStatus.DELIVERED, OrderStatus.COMPLETED, "REQUESTER_CONFIRMED_DELIVERY")));
        assertEquals("Barang tidak tersedia", MarketplaceController.displayHistoryReason(
                entry(OrderStatus.ACCEPTED, OrderStatus.CANCELLED, "Barang tidak tersedia")));
        assertEquals("ORDER_UPDATED", MarketplaceController.displayHistoryReason(
                entry(OrderStatus.PURCHASING, OrderStatus.CANCELLED, "ORDER_UPDATED")));
        assertEquals("RUNNER_STARTED_PURCHASE", MarketplaceController.displayHistoryReason(
                entry(OrderStatus.PURCHASING, OrderStatus.CANCELLED, "RUNNER_STARTED_PURCHASE")));
        assertEquals("Titipan dibatalkan.", MarketplaceController.displayHistoryReason(
                entry(OrderStatus.OPEN, OrderStatus.CANCELLED, "")));
    }

    @Test
    void finalTotalUsesCheckedNonnegativeRupiahAddition() {
        assertEquals(24_500L, MarketplaceController.finalTotal(19_500L, 5_000L));
        assertThrows(ArithmeticException.class,
                () -> MarketplaceController.finalTotal(Long.MAX_VALUE, 1));
        assertThrows(IllegalArgumentException.class,
                () -> MarketplaceController.finalTotal(-1, 0));
        assertThrows(IllegalArgumentException.class,
                () -> MarketplaceController.finalTotal(0, -1));
    }

    private static OrderHistoryEntry entry(OrderStatus from, OrderStatus to, String reason) {
        return new OrderHistoryEntry(UUID.randomUUID(), UUID.randomUUID(), "Raka", from, to, reason, 0, 1);
    }
}
