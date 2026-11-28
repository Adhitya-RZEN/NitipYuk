package id.nitipyuk.client.order;

import java.util.List;

/** One stable server page and the total matching row count at query time. */
public record OrderPage<T>(List<T> items, int page, int pageSize, int totalItems, boolean hasMore) {
    public OrderPage {
        items = List.copyOf(items);
        if (page < 0 || pageSize < 1 || pageSize > 10 || totalItems < 0) {
            throw new IllegalArgumentException("Invalid order page metadata");
        }
    }
}
