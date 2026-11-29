package id.nitipyuk.client.order;

import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import id.nitipyuk.client.auth.AuthenticationService;
import id.nitipyuk.client.auth.ServerEndpoint;
import id.nitipyuk.shared.order.OrderActions;
import id.nitipyuk.shared.order.DashboardSummary;
import id.nitipyuk.shared.order.OrderHistoryEntry;
import id.nitipyuk.shared.order.OrderListItem;
import id.nitipyuk.shared.order.OrderStatus;
import id.nitipyuk.shared.order.OrderSummary;
import id.nitipyuk.shared.protocol.ProtocolErrorCode;
import java.util.ArrayList;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

/** Typed P0 order calls over the authenticated connection; the server remains authoritative. */
public final class OrderClientService {
    private static final Set<String> ORDER_LIST_KEYS = Set.of("id", "publicCode", "requesterId",
            "requesterDisplayName", "runnerId", "runnerDisplayName", "title", "purchaseLocation",
            "budgetMinor", "feeMinor", "actualCostMinor", "status", "deadlineMs", "version",
            "createdAtMs", "updatedAtMs", "acceptedAtMs");
    private static final Set<String> ORDER_KEYS = Set.of("id", "publicCode", "requesterId",
            "requesterDisplayName", "runnerId", "runnerDisplayName", "title", "details",
            "purchaseLocation", "privateDeliveryAddress", "notes", "budgetMinor", "feeMinor",
            "actualCostMinor", "status", "deadlineMs", "version", "createdAtMs", "updatedAtMs", "acceptedAtMs");
    private static final Set<String> HISTORY_KEYS = Set.of("id", "actorId", "actorDisplayName",
            "fromStatus", "toStatus", "reason", "occurredAtMs", "resultingVersion");

    private final AuthenticationService.Connection connection;
    private final UUID actorId;
    private final ServerEndpoint serverEndpoint;

    public OrderClientService(
            AuthenticationService.Connection connection, UUID actorId, ServerEndpoint serverEndpoint) {
        this.connection = Objects.requireNonNull(connection, "connection");
        this.actorId = Objects.requireNonNull(actorId, "actorId");
        this.serverEndpoint = Objects.requireNonNull(serverEndpoint, "serverEndpoint");
    }

    public CompletableFuture<OrderPage<OrderListItem>> browse(int page, int pageSize) {
        return browse(page, pageSize, "");
    }

    public CompletableFuture<OrderPage<OrderListItem>> browse(int page, int pageSize, String query) {
        JsonObject payload = paging(page, pageSize);
        if (!query.isBlank()) payload.addProperty("query", query);
        return read(OrderActions.ORDER_LIST, payload, "orders", OrderClientService::listItem);
    }

    public CompletableFuture<OrderPage<OrderListItem>> myOrders(
            int page, int pageSize, Scope scope, StatusGroup statusGroup) {
        JsonObject payload = paging(page, pageSize);
        payload.addProperty("scope", Objects.requireNonNull(scope, "scope").name());
        payload.addProperty("statusGroup", Objects.requireNonNull(statusGroup, "statusGroup").name());
        return read(OrderActions.MY_ORDERS, payload, "orders", OrderClientService::listItem);
    }

    public CompletableFuture<DashboardSummary> dashboardSummary() {
        return connection.requestJson(OrderActions.DASHBOARD_SUMMARY, new JsonObject()).thenApply(response -> {
            requireKeys(response, Set.of("requestedActive", "helpedActive", "available"),
                    Set.of("requestedActive", "helpedActive", "available"));
            return new DashboardSummary(longValue(response.get("requestedActive")),
                    longValue(response.get("helpedActive")), longValue(response.get("available")));
        });
    }

    public CompletableFuture<OrderSummary> detail(UUID orderId) {
        JsonObject payload = new JsonObject();
        payload.addProperty("orderId", Objects.requireNonNull(orderId, "orderId").toString());
        return connection.requestJson(OrderActions.ORDER_GET, payload).thenApply(wrapper -> {
            requireKeys(wrapper, Set.of("order"), Set.of("order"));
            return order(object(wrapper.get("order")));
        });
    }

    public CompletableFuture<OrderPage<OrderHistoryEntry>> history(UUID orderId, int page, int pageSize) {
        JsonObject payload = paging(page, pageSize);
        payload.addProperty("orderId", Objects.requireNonNull(orderId, "orderId").toString());
        return read(OrderActions.ORDER_HISTORY, payload, "entries", OrderClientService::historyEntry);
    }

    public PendingOrderMutation newMutation(String action, JsonObject payload) {
        if (!OrderActions.MUTATIONS.contains(action)) {
            throw new IllegalArgumentException("Action is not an order mutation");
        }
        return new PendingOrderMutation(actorId, serverEndpoint, action, UUID.randomUUID(), payload);
    }

    public PendingOrderMutation newTransition(UUID orderId, long expectedVersion,
            OrderStatus targetStatus, Long actualCostMinor) {
        return newMutation(OrderActions.ORDER_TRANSITION,
                transitionPayload(orderId, expectedVersion, targetStatus, actualCostMinor));
    }

    static JsonObject transitionPayload(UUID orderId, long expectedVersion,
            OrderStatus targetStatus, Long actualCostMinor) {
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(targetStatus, "targetStatus");
        if (expectedVersion < 1 || targetStatus != OrderStatus.PURCHASING
                && targetStatus != OrderStatus.DELIVERING && targetStatus != OrderStatus.DELIVERED
                || (targetStatus == OrderStatus.DELIVERING) != (actualCostMinor != null)
                || actualCostMinor != null && actualCostMinor < 0) {
            throw new IllegalArgumentException("Fulfillment transition payload is invalid");
        }
        JsonObject payload = new JsonObject();
        payload.addProperty("orderId", orderId.toString());
        payload.addProperty("expectedVersion", expectedVersion);
        payload.addProperty("targetStatus", targetStatus.name());
        if (actualCostMinor != null) {
            payload.addProperty("actualCostMinor", actualCostMinor);
        }
        return payload;
    }

    public PendingOrderMutation newConfirmation(UUID orderId, long expectedVersion) {
        return newMutation(OrderActions.ORDER_CONFIRM, confirmationPayload(orderId, expectedVersion));
    }

    static JsonObject confirmationPayload(UUID orderId, long expectedVersion) {
        Objects.requireNonNull(orderId, "orderId");
        if (expectedVersion < 1) {
            throw new IllegalArgumentException("Confirmation version must be positive");
        }
        JsonObject payload = new JsonObject();
        payload.addProperty("orderId", orderId.toString());
        payload.addProperty("expectedVersion", expectedVersion);
        return payload;
    }

    public CompletableFuture<MutationReceipt> submit(PendingOrderMutation operation) {
        requireActor(operation);
        return connection.requestJson(operation.action(), operation.operationId().toString(), operation.payload())
                .thenApply(OrderClientService::receipt)
                .thenApply(result -> {
                    if (!result.matches(operation)) {
                        throw invalidReply();
                    }
                    return result;
                });
    }

    public CompletableFuture<OperationStatus> operationStatus(PendingOrderMutation operation) {
        requireActor(operation);
        JsonObject payload = new JsonObject();
        payload.addProperty("operationId", operation.operationId().toString());
        return connection.requestJson(OrderActions.OPERATION_STATUS, payload)
                .thenApply(OrderClientService::operationStatus)
                .thenApply(status -> {
                    if (status.state() == OperationStatus.State.COMMITTED && !status.result().matches(operation)) {
                        throw invalidReply();
                    }
                    return status;
                });
    }

    public UUID actorId() {
        return actorId;
    }

    /** Only these domain outcomes are written by the order transaction before the error reply. */
    public static boolean isPersistedLogicalOutcome(ProtocolErrorCode code) {
        return code == ProtocolErrorCode.VERSION_CONFLICT
                || code == ProtocolErrorCode.ORDER_NOT_AVAILABLE
                || code == ProtocolErrorCode.INVALID_TRANSITION;
    }

    public static boolean isStoredOrderRejection(ProtocolErrorCode code) {
        return code == ProtocolErrorCode.INVALID_REQUEST
                || code == ProtocolErrorCode.NOT_FOUND
                || code == ProtocolErrorCode.FORBIDDEN
                || code == ProtocolErrorCode.ORDER_NOT_AVAILABLE
                || code == ProtocolErrorCode.VERSION_CONFLICT
                || code == ProtocolErrorCode.INVALID_TRANSITION
                || code == ProtocolErrorCode.BUDGET_EXCEEDED;
    }

    private void requireActor(PendingOrderMutation operation) {
        Objects.requireNonNull(operation, "operation");
        if (!actorId.equals(operation.actorId()) || !serverEndpoint.equals(operation.serverEndpoint())) {
            throw new IllegalStateException("Pending operation belongs to another account or server");
        }
    }

    private <T> CompletableFuture<OrderPage<T>> read(
            String action, JsonObject payload, String arrayName, Decoder<T> decoder) {
        return connection.requestJson(action, payload).thenApply(response -> {
            requireKeys(response, Set.of(arrayName, "page", "pageSize", "totalItems", "hasMore"),
                    Set.of(arrayName, "page", "pageSize", "totalItems", "hasMore"));
            JsonArray array = array(response.get(arrayName));
            ArrayList<T> items = new ArrayList<>(array.size());
            for (JsonElement item : array) {
                items.add(decoder.decode(object(item)));
            }
            return new OrderPage<>(items, integer(response.get("page")), integer(response.get("pageSize")),
                    integer(response.get("totalItems")), bool(response.get("hasMore")));
        });
    }

    private static JsonObject paging(int page, int pageSize) {
        if (page < 0 || page > 20_000 || pageSize < 1 || pageSize > 10) {
            throw new IllegalArgumentException("Pagination is outside the supported range");
        }
        JsonObject payload = new JsonObject();
        payload.addProperty("page", page);
        payload.addProperty("pageSize", pageSize);
        return payload;
    }

    private static OrderSummary order(JsonObject value) {
        requireKeys(value, ORDER_KEYS, Set.of("id", "publicCode", "requesterId", "requesterDisplayName",
                "title", "details", "purchaseLocation", "notes", "budgetMinor", "feeMinor", "status",
                "deadlineMs", "version", "createdAtMs", "updatedAtMs"));
        return new OrderSummary(uuid(value.get("id")), string(value.get("publicCode")),
                uuid(value.get("requesterId")), string(value.get("requesterDisplayName")),
                optionalUuid(value.get("runnerId")), optionalString(value.get("runnerDisplayName")),
                string(value.get("title")), string(value.get("details")), string(value.get("purchaseLocation")),
                optionalString(value.get("privateDeliveryAddress")), string(value.get("notes")),
                longValue(value.get("budgetMinor")), longValue(value.get("feeMinor")),
                optionalLong(value.get("actualCostMinor")), status(value.get("status")),
                longValue(value.get("deadlineMs")), longValue(value.get("version")),
                longValue(value.get("createdAtMs")), longValue(value.get("updatedAtMs")),
                optionalLong(value.get("acceptedAtMs")));
    }

    private static OrderListItem listItem(JsonObject value) {
        requireKeys(value, ORDER_LIST_KEYS, Set.of("id", "publicCode", "requesterId", "requesterDisplayName",
                "title", "purchaseLocation", "budgetMinor", "feeMinor", "status", "deadlineMs", "version",
                "createdAtMs", "updatedAtMs"));
        return new OrderListItem(uuid(value.get("id")), string(value.get("publicCode")),
                uuid(value.get("requesterId")), string(value.get("requesterDisplayName")),
                optionalUuid(value.get("runnerId")), optionalString(value.get("runnerDisplayName")),
                string(value.get("title")), string(value.get("purchaseLocation")),
                longValue(value.get("budgetMinor")), longValue(value.get("feeMinor")),
                optionalLong(value.get("actualCostMinor")), status(value.get("status")),
                longValue(value.get("deadlineMs")), longValue(value.get("version")),
                longValue(value.get("createdAtMs")), longValue(value.get("updatedAtMs")),
                optionalLong(value.get("acceptedAtMs")));
    }

    private static OrderHistoryEntry historyEntry(JsonObject value) {
        requireKeys(value, HISTORY_KEYS,
                Set.of("id", "actorDisplayName", "toStatus", "reason", "occurredAtMs", "resultingVersion"));
        return new OrderHistoryEntry(uuid(value.get("id")), optionalUuid(value.get("actorId")),
                string(value.get("actorDisplayName")), optionalStatus(value.get("fromStatus")),
                status(value.get("toStatus")), string(value.get("reason")), longValue(value.get("occurredAtMs")),
                longValue(value.get("resultingVersion")));
    }

    private static MutationReceipt receipt(JsonObject value) {
        requireKeys(value, Set.of("orderId", "publicCode", "status", "version"),
                Set.of("orderId", "status", "version"));
        return new MutationReceipt(uuid(value.get("orderId")), optionalString(value.get("publicCode")),
                status(value.get("status")), longValue(value.get("version")));
    }

    private static OperationStatus operationStatus(JsonObject value) {
        String state = string(value.get("state"));
        return switch (state) {
            case "COMMITTED" -> {
                requireKeys(value, Set.of("state", "result"), Set.of("state", "result"));
                yield new OperationStatus(OperationStatus.State.COMMITTED, receipt(object(value.get("result"))), null);
            }
            case "REJECTED" -> {
                requireKeys(value, Set.of("state", "errorCode"), Set.of("state", "errorCode"));
                ProtocolErrorCode code = ProtocolErrorCode.valueOf(string(value.get("errorCode")));
                if (!isStoredOrderRejection(code)) {
                    throw invalidReply();
                }
                yield new OperationStatus(OperationStatus.State.REJECTED, null, code);
            }
            case "NOT_FOUND" -> {
                requireKeys(value, Set.of("state", "conclusive"), Set.of("state", "conclusive"));
                if (bool(value.get("conclusive"))) {
                    throw invalidReply();
                }
                yield new OperationStatus(OperationStatus.State.NOT_FOUND, null, null);
            }
            default -> throw invalidReply();
        };
    }

    private static void requireKeys(JsonObject object, Set<String> allowed, Set<String> required) {
        if (!allowed.containsAll(object.keySet()) || !object.keySet().containsAll(required)) {
            throw invalidReply();
        }
    }

    private static JsonObject object(JsonElement value) {
        if (value == null || !value.isJsonObject()) {
            throw invalidReply();
        }
        return value.getAsJsonObject();
    }

    private static JsonArray array(JsonElement value) {
        if (value == null || !value.isJsonArray()) {
            throw invalidReply();
        }
        return value.getAsJsonArray();
    }

    private static String string(JsonElement value) {
        if (!(value instanceof JsonPrimitive primitive) || !primitive.isString()) {
            throw invalidReply();
        }
        return primitive.getAsString();
    }

    private static String optionalString(JsonElement value) {
        return value == null || value.isJsonNull() ? null : string(value);
    }

    private static long longValue(JsonElement value) {
        if (!(value instanceof JsonPrimitive primitive) || !primitive.isNumber()
                || !primitive.getAsString().matches("-?(0|[1-9][0-9]*)")) {
            throw invalidReply();
        }
        try {
            return Long.parseLong(primitive.getAsString());
        } catch (NumberFormatException ignored) {
            throw invalidReply();
        }
    }

    private static Long optionalLong(JsonElement value) {
        return value == null || value.isJsonNull() ? null : longValue(value);
    }

    private static int integer(JsonElement value) {
        long number = longValue(value);
        if (number < Integer.MIN_VALUE || number > Integer.MAX_VALUE) {
            throw invalidReply();
        }
        return (int) number;
    }

    private static boolean bool(JsonElement value) {
        if (!(value instanceof JsonPrimitive primitive) || !primitive.isBoolean()) {
            throw invalidReply();
        }
        return primitive.getAsBoolean();
    }

    private static UUID uuid(JsonElement value) {
        String text = string(value);
        try {
            UUID id = UUID.fromString(text);
            if (!id.toString().equals(text)) {
                throw invalidReply();
            }
            return id;
        } catch (IllegalArgumentException ignored) {
            throw invalidReply();
        }
    }

    private static UUID optionalUuid(JsonElement value) {
        return value == null || value.isJsonNull() ? null : uuid(value);
    }

    private static OrderStatus status(JsonElement value) {
        try {
            return OrderStatus.valueOf(string(value));
        } catch (IllegalArgumentException ignored) {
            throw invalidReply();
        }
    }

    private static OrderStatus optionalStatus(JsonElement value) {
        return value == null || value.isJsonNull() ? null : status(value);
    }

    private static IllegalStateException invalidReply() {
        return new IllegalStateException("Server returned an invalid order response");
    }

    public enum Scope { ALL, REQUESTED, HELPED }

    public enum StatusGroup { ALL, ACTIVE, HISTORY }

    @FunctionalInterface
    private interface Decoder<T> {
        T decode(JsonObject json);
    }
}
