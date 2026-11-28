package id.nitipyuk.client.order;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import id.nitipyuk.client.auth.ServerEndpoint;
import id.nitipyuk.shared.order.OrderStatus;
import id.nitipyuk.shared.protocol.ProtocolErrorCode;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;

class OrderClientContractTest {
    @Test
    void pendingMutationKeepsAnImmutableRetryPayloadAndEndpointBinding() {
        UUID actor = UUID.randomUUID();
        ServerEndpoint endpoint = ServerEndpoint.parse("127.0.0.1", "5050");
        JsonObject payload = new JsonObject();
        payload.addProperty("title", "Roti kampus");
        PendingOrderMutation pending = new PendingOrderMutation(
                actor, endpoint, "ORDER_CREATE", UUID.randomUUID(), payload);

        payload.addProperty("title", "Changed after submit");
        pending.payload().addProperty("title", "Changed through accessor");

        assertEquals("Roti kampus", pending.payload().get("title").getAsString());
        assertEquals(endpoint, pending.serverEndpoint());
        assertEquals(actor, pending.actorId());
    }

    @Test
    void clientPageEnforcesTheDocumentedTenItemMaximum() {
        assertEquals(10, new OrderPage<>(List.of(), 0, 10, 0, false).pageSize());
        assertThrows(IllegalArgumentException.class, () -> new OrderPage<>(List.of(), 0, 11, 0, false));
    }

    @Test
    void unresolvedMutationCannotBeReplacedWithinItsAccountAndEndpointScope() {
        PendingMutationRegistry pending = new PendingMutationRegistry();
        UUID firstActor = UUID.randomUUID();
        UUID secondActor = UUID.randomUUID();
        ServerEndpoint endpoint = ServerEndpoint.parse("127.0.0.1", "5050");
        PendingOrderMutation first = mutation(firstActor, endpoint, "ORDER_CREATE");

        assertTrue(pending.remember(first));
        assertFalse(pending.remember(mutation(firstActor, endpoint, "ORDER_CREATE")));
        assertEquals(first, pending.get(firstActor, endpoint));
        assertTrue(pending.remember(mutation(secondActor, endpoint, "ORDER_CREATE")));
        assertTrue(pending.remember(mutation(firstActor, ServerEndpoint.parse("127.0.0.1", "5051"),
                "ORDER_CREATE")));
    }

    @Test
    void resolvingAnOldCallbackCannotClearTheCurrentOperation() {
        PendingMutationRegistry pending = new PendingMutationRegistry();
        UUID actor = UUID.randomUUID();
        ServerEndpoint endpoint = ServerEndpoint.parse("127.0.0.1", "5050");
        PendingOrderMutation operation = mutation(actor, endpoint, "ORDER_CREATE");
        pending.remember(operation);

        assertFalse(pending.resolve(mutation(actor, endpoint, "ORDER_CREATE")));
        assertEquals(operation, pending.get(actor, endpoint));
        assertTrue(pending.resolve(operation));
        assertNull(pending.get(actor, endpoint));
    }

    @Test
    void unresolvedMutationCapacityIsBoundedWithoutEvictingAnOutcome() {
        PendingMutationRegistry pending = new PendingMutationRegistry();
        ServerEndpoint endpoint = ServerEndpoint.parse("127.0.0.1", "5050");
        for (int index = 0; index < PendingMutationRegistry.MAX_PENDING_SCOPES; index++) {
            assertTrue(pending.remember(mutation(UUID.randomUUID(), endpoint, "ORDER_CREATE")));
        }
        assertFalse(pending.remember(mutation(UUID.randomUUID(), endpoint, "ORDER_CREATE")));
        assertEquals(PendingMutationRegistry.MAX_PENDING_SCOPES, pending.size());
    }

    @Test
    void committedReceiptMustMatchTheSubmittedOrderVersionAndResultingStatus() {
        UUID actor = UUID.randomUUID();
        UUID order = UUID.randomUUID();
        ServerEndpoint endpoint = ServerEndpoint.parse("127.0.0.1", "5050");
        JsonObject payload = new JsonObject();
        payload.addProperty("orderId", order.toString());
        payload.addProperty("expectedVersion", 4);
        PendingOrderMutation operation = new PendingOrderMutation(
                actor, endpoint, "ORDER_ACCEPT", UUID.randomUUID(), payload);

        assertTrue(new MutationReceipt(order, null, OrderStatus.ACCEPTED, 5).matches(operation));
        assertFalse(new MutationReceipt(UUID.randomUUID(), null, OrderStatus.ACCEPTED, 5).matches(operation));
        assertFalse(new MutationReceipt(order, null, OrderStatus.OPEN, 5).matches(operation));
        assertFalse(new MutationReceipt(order, null, OrderStatus.ACCEPTED, 6).matches(operation));
    }

    @Test
    void createReceiptAcceptsTheDocumentedOpaqueOrderCode() {
        UUID actor = UUID.randomUUID();
        ServerEndpoint endpoint = ServerEndpoint.parse("127.0.0.1", "5050");
        PendingOrderMutation operation = mutation(actor, endpoint, "ORDER_CREATE");
        UUID orderId = UUID.randomUUID();

        assertTrue(new MutationReceipt(orderId, "Opaque-17", OrderStatus.OPEN, 1).matches(operation));
        assertFalse(new MutationReceipt(orderId, "Opaque-17", OrderStatus.ACCEPTED, 1).matches(operation));
    }

    @Test
    void precheckBudgetRejectionDoesNotResolveAnUnknownMutation() {
        assertFalse(OrderClientService.isPersistedLogicalOutcome(ProtocolErrorCode.BUDGET_EXCEEDED));
        assertFalse(OrderClientService.isPersistedLogicalOutcome(ProtocolErrorCode.INVALID_REQUEST));
        assertTrue(OrderClientService.isPersistedLogicalOutcome(ProtocolErrorCode.ORDER_NOT_AVAILABLE));
        assertTrue(OrderClientService.isPersistedLogicalOutcome(ProtocolErrorCode.VERSION_CONFLICT));
        assertTrue(OrderClientService.isStoredOrderRejection(ProtocolErrorCode.BUDGET_EXCEEDED));
        assertFalse(OrderClientService.isStoredOrderRejection(ProtocolErrorCode.AUTH_REQUIRED));
        assertFalse(OrderClientService.isStoredOrderRejection(ProtocolErrorCode.SERVER_BUSY));
        assertFalse(OrderClientService.isStoredOrderRejection(ProtocolErrorCode.INTERNAL_ERROR));
        assertFalse(OrderClientService.isStoredOrderRejection(ProtocolErrorCode.OPERATION_ID_CONFLICT));
    }

    @Test
    void runnerTransitionPayloadsMatchTheDocumentedActionForms() {
        UUID orderId = UUID.randomUUID();
        JsonObject start = OrderClientService.transitionPayload(orderId, 4, OrderStatus.PURCHASING, null);
        assertEquals(Set.of("orderId", "expectedVersion", "targetStatus"), start.keySet());
        assertEquals("PURCHASING", start.get("targetStatus").getAsString());

        JsonObject purchase = OrderClientService.transitionPayload(orderId, 5, OrderStatus.DELIVERING, 0L);
        assertEquals(Set.of("orderId", "expectedVersion", "targetStatus", "actualCostMinor"), purchase.keySet());
        assertEquals(0L, purchase.get("actualCostMinor").getAsLong());

        JsonObject handoff = OrderClientService.transitionPayload(orderId, 6, OrderStatus.DELIVERED, null);
        assertEquals(Set.of("orderId", "expectedVersion", "targetStatus"), handoff.keySet());
        assertEquals(Set.of("orderId", "expectedVersion"),
                OrderClientService.confirmationPayload(orderId, 7).keySet());
    }

    @Test
    void actualCostIsRequiredOnlyForThePurchaseToDeliveryTransition() {
        UUID orderId = UUID.randomUUID();
        assertThrows(IllegalArgumentException.class,
                () -> OrderClientService.transitionPayload(orderId, 1, OrderStatus.DELIVERING, null));
        assertThrows(IllegalArgumentException.class,
                () -> OrderClientService.transitionPayload(orderId, 1, OrderStatus.PURCHASING, 0L));
        assertThrows(IllegalArgumentException.class,
                () -> OrderClientService.transitionPayload(orderId, 1, OrderStatus.DELIVERING, -1L));
        assertThrows(IllegalArgumentException.class,
                () -> OrderClientService.transitionPayload(orderId, 0, OrderStatus.PURCHASING, null));
        assertThrows(IllegalArgumentException.class,
                () -> OrderClientService.transitionPayload(orderId, 1, OrderStatus.COMPLETED, null));
    }

    private static PendingOrderMutation mutation(UUID actor, ServerEndpoint endpoint, String action) {
        return new PendingOrderMutation(actor, endpoint, action, UUID.randomUUID(), new JsonObject());
    }
}
