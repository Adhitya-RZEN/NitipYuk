package id.nitipyuk.shared.order;

/** Server-authoritative order lifecycle states. */
public enum OrderStatus {
    OPEN,
    ACCEPTED,
    PURCHASING,
    DELIVERING,
    DELIVERED,
    COMPLETED,
    CANCELLED,
    EXPIRED
}
