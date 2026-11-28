package id.nitipyuk.client.order;

import id.nitipyuk.shared.order.OrderStatus;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonPrimitive;
import java.util.Objects;
import java.util.UUID;

/** Small, privacy-safe result that the server stored atomically for an order mutation. */
public record MutationReceipt(UUID orderId, String publicCode, OrderStatus status, long version) {
    public MutationReceipt {
        Objects.requireNonNull(orderId, "orderId");
        Objects.requireNonNull(status, "status");
        if (publicCode != null && publicCode.isBlank() || version < 1) {
            throw new IllegalArgumentException("Invalid mutation receipt");
        }
    }

    /** Confirms a reply is the logical result of the exact mutation retained for recovery. */
    public boolean matches(PendingOrderMutation operation) {
        Objects.requireNonNull(operation, "operation");
        JsonObject payload = operation.payload();
        if ("ORDER_CREATE".equals(operation.action())) {
            return publicCode != null && status == OrderStatus.OPEN && version == 1;
        }
        UUID expectedOrderId = uuid(payload.get("orderId"));
        Long expectedVersion = integer(payload.get("expectedVersion"));
        OrderStatus expectedStatus = expectedStatus(operation.action(), payload);
        if (expectedOrderId == null || expectedVersion == null || expectedStatus == null) {
            return false;
        }
        long resultingVersion;
        try {
            resultingVersion = Math.addExact(expectedVersion, 1);
        } catch (ArithmeticException ignored) {
            return false;
        }
        return orderId.equals(expectedOrderId) && status == expectedStatus && version == resultingVersion;
    }

    private static OrderStatus expectedStatus(String action, JsonObject payload) {
        return switch (action) {
            case "ORDER_UPDATE" -> OrderStatus.OPEN;
            case "ORDER_ACCEPT" -> OrderStatus.ACCEPTED;
            case "ORDER_CANCEL" -> OrderStatus.CANCELLED;
            case "ORDER_CONFIRM" -> OrderStatus.COMPLETED;
            case "ORDER_TRANSITION" -> {
                String target = text(payload.get("targetStatus"));
                try {
                    yield target == null ? null : OrderStatus.valueOf(target);
                } catch (IllegalArgumentException ignored) {
                    yield null;
                }
            }
            default -> null;
        };
    }

    private static UUID uuid(JsonElement value) {
        String text = text(value);
        try {
            UUID id = text == null ? null : UUID.fromString(text);
            return id != null && id.toString().equals(text) ? id : null;
        } catch (IllegalArgumentException ignored) {
            return null;
        }
    }

    private static Long integer(JsonElement value) {
        if (!(value instanceof JsonPrimitive primitive) || !primitive.isNumber()
                || !primitive.getAsString().matches("-?(0|[1-9][0-9]*)")) {
            return null;
        }
        try {
            return Long.parseLong(primitive.getAsString());
        } catch (NumberFormatException ignored) {
            return null;
        }
    }

    private static String text(JsonElement value) {
        return value instanceof JsonPrimitive primitive && primitive.isString() ? primitive.getAsString() : null;
    }
}
