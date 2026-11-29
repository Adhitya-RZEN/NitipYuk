package id.nitipyuk.shared.protocol;

import java.util.Set;

/** Stable V1 action names for the approved WP-08 and WP-09 feature contracts. */
public final class P1Actions {
    public static final String MESSAGE_SEND = "MESSAGE_SEND";
    public static final String MESSAGE_LIST = "MESSAGE_LIST";
    public static final String NOTIFICATION_LIST = "NOTIFICATION_LIST";
    public static final String NOTIFICATION_MARK_READ = "NOTIFICATION_MARK_READ";
    public static final String ATTACHMENT_UPLOAD = "ATTACHMENT_UPLOAD";
    public static final String ATTACHMENT_DOWNLOAD = "ATTACHMENT_DOWNLOAD";
    public static final String BUDGET_GET = "BUDGET_GET";
    public static final String BUDGET_PROPOSE = "BUDGET_PROPOSE";
    public static final String BUDGET_DECIDE = "BUDGET_DECIDE";

    public static final Set<String> ALL = Set.of(
            MESSAGE_SEND, MESSAGE_LIST, NOTIFICATION_LIST, NOTIFICATION_MARK_READ,
            ATTACHMENT_UPLOAD, ATTACHMENT_DOWNLOAD,
            BUDGET_GET, BUDGET_PROPOSE, BUDGET_DECIDE);

    private P1Actions() { }
}
