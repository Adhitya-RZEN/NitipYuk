package id.nitipyuk.shared.order;

import java.util.Objects;
import java.util.UUID;

/** Compact, address-free listing projection sized for bounded TCP pages. */
public record OrderListItem(
        UUID id,
        String publicCode,
        UUID requesterId,
        String requesterDisplayName,
        UUID runnerId,
        String runnerDisplayName,
        String title,
        String purchaseLocation,
        long budgetMinor,
        long feeMinor,
        Long actualCostMinor,
        OrderStatus status,
        long deadlineMs,
        long version,
        long createdAtMs,
        long updatedAtMs,
        Long acceptedAtMs) {

    public OrderListItem {
        Objects.requireNonNull(id, "id");
        requireText(publicCode, "publicCode");
        Objects.requireNonNull(requesterId, "requesterId");
        requireText(requesterDisplayName, "requesterDisplayName");
        requireText(title, "title");
        requireText(purchaseLocation, "purchaseLocation");
        Objects.requireNonNull(status, "status");
        if (requesterId.equals(runnerId) || budgetMinor <= 0 || feeMinor < 0 || version < 1
                || deadlineMs <= 0 || createdAtMs < 0 || updatedAtMs < createdAtMs) {
            throw new IllegalArgumentException("Order list item contains invalid persisted values");
        }
        try {
            Math.addExact(budgetMinor, feeMinor);
        } catch (ArithmeticException exception) {
            throw new IllegalArgumentException("Order list estimate exceeds the supported integer range", exception);
        }
        boolean runnerAssigned = runnerId != null;
        if (runnerAssigned != (runnerDisplayName != null && !runnerDisplayName.isBlank())
                || ((status == OrderStatus.OPEN || status == OrderStatus.EXPIRED) && runnerAssigned)
                || ((status == OrderStatus.ACCEPTED || status == OrderStatus.PURCHASING
                    || status == OrderStatus.DELIVERING || status == OrderStatus.DELIVERED
                    || status == OrderStatus.COMPLETED) && !runnerAssigned)) {
            throw new IllegalArgumentException("Order list item has an inconsistent runner assignment");
        }
        boolean costRequired = status == OrderStatus.DELIVERING || status == OrderStatus.DELIVERED
                || status == OrderStatus.COMPLETED;
        if (costRequired != (actualCostMinor != null)
                || actualCostMinor != null && (actualCostMinor < 0 || actualCostMinor > budgetMinor)) {
            throw new IllegalArgumentException("Order list item has an inconsistent actual cost");
        }
        if (runnerAssigned != (acceptedAtMs != null)
                || acceptedAtMs != null && acceptedAtMs < createdAtMs) {
            throw new IllegalArgumentException("Order list item has an inconsistent acceptance time");
        }
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
    }
}
