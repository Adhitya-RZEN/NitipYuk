package id.nitipyuk.shared.order;

import java.util.Objects;
import java.util.UUID;

/** Allowlisted order projection; private delivery address is null unless the caller may see it. */
public record OrderSummary(
        UUID id,
        String publicCode,
        UUID requesterId,
        String requesterDisplayName,
        UUID runnerId,
        String runnerDisplayName,
        String title,
        String details,
        String purchaseLocation,
        String privateDeliveryAddress,
        String notes,
        long budgetMinor,
        long feeMinor,
        Long actualCostMinor,
        OrderStatus status,
        long deadlineMs,
        long version,
        long createdAtMs,
        long updatedAtMs,
        Long acceptedAtMs) {

    public OrderSummary {
        Objects.requireNonNull(id, "id");
        requireText(publicCode, "publicCode");
        Objects.requireNonNull(requesterId, "requesterId");
        requireText(requesterDisplayName, "requesterDisplayName");
        requireText(title, "title");
        requireText(purchaseLocation, "purchaseLocation");
        Objects.requireNonNull(status, "status");
        if (budgetMinor <= 0 || feeMinor < 0 || version < 1 || deadlineMs <= 0
                || createdAtMs < 0 || updatedAtMs < createdAtMs
                || actualCostMinor != null && (actualCostMinor < 0 || actualCostMinor > budgetMinor)
                || acceptedAtMs != null && acceptedAtMs < createdAtMs) {
            throw new IllegalArgumentException("Order summary contains invalid persisted values");
        }
        if ((status == OrderStatus.OPEN || status == OrderStatus.EXPIRED) && runnerId != null
                || (status == OrderStatus.ACCEPTED || status == OrderStatus.PURCHASING
                    || status == OrderStatus.DELIVERING || status == OrderStatus.DELIVERED
                    || status == OrderStatus.COMPLETED) && runnerId == null) {
            throw new IllegalArgumentException("Order summary has an inconsistent runner assignment");
        }
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
    }
}
