package id.nitipyuk.shared.order;

import java.util.Objects;
import java.util.UUID;

/** Participant-only status history row. A null actor identifies a server expiry transition. */
public record OrderHistoryEntry(
        UUID id,
        UUID actorId,
        String actorDisplayName,
        OrderStatus fromStatus,
        OrderStatus toStatus,
        String reason,
        long occurredAtMs) {

    public OrderHistoryEntry {
        Objects.requireNonNull(id, "id");
        if (actorId == null && !"Sistem".equals(actorDisplayName)) {
            throw new IllegalArgumentException("System history entries use the Sistem label");
        }
        if (actorId != null && (actorDisplayName == null || actorDisplayName.isBlank())) {
            throw new IllegalArgumentException("Actor display name is required");
        }
        Objects.requireNonNull(toStatus, "toStatus");
        Objects.requireNonNull(reason, "reason");
        if (occurredAtMs < 0) {
            throw new IllegalArgumentException("History timestamp must not precede the Unix epoch");
        }
    }
}
