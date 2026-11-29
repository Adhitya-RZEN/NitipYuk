package id.nitipyuk.shared.order;

import java.util.Set;

/** Case-sensitive V1 actions for the P0 order lifecycle. */
public final class OrderActions {
    public static final String ORDER_LIST = "ORDER_LIST";
    public static final String ORDER_GET = "ORDER_GET";
    public static final String MY_ORDERS = "MY_ORDERS";
    public static final String DASHBOARD_SUMMARY = "DASHBOARD_SUMMARY";
    public static final String ORDER_HISTORY = "ORDER_HISTORY";
    public static final String ORDER_CREATE = "ORDER_CREATE";
    public static final String ORDER_UPDATE = "ORDER_UPDATE";
    public static final String ORDER_ACCEPT = "ORDER_ACCEPT";
    public static final String ORDER_CANCEL = "ORDER_CANCEL";
    public static final String ORDER_TRANSITION = "ORDER_TRANSITION";
    public static final String ORDER_CONFIRM = "ORDER_CONFIRM";
    public static final String OPERATION_STATUS = "OPERATION_STATUS";

    public static final Set<String> READS = Set.of(
            ORDER_LIST, ORDER_GET, MY_ORDERS, DASHBOARD_SUMMARY, ORDER_HISTORY, OPERATION_STATUS);
    public static final Set<String> MUTATIONS = Set.of(
            ORDER_CREATE, ORDER_UPDATE, ORDER_ACCEPT, ORDER_CANCEL, ORDER_TRANSITION, ORDER_CONFIRM);
    public static final Set<String> ALL;

    static {
        var all = new java.util.HashSet<>(READS);
        all.addAll(MUTATIONS);
        ALL = Set.copyOf(all);
    }

    private OrderActions() { }
}
