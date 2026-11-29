package id.nitipyuk.shared.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import java.util.Set;
import org.junit.jupiter.api.Test;

class P1ActionsTest {
    @Test
    void actionNamesAreUniqueStableAndIncludeOnlyM4FeatureScope() {
        assertEquals(Set.of(
                "MESSAGE_SEND", "MESSAGE_LIST", "NOTIFICATION_LIST", "NOTIFICATION_MARK_READ",
                "ATTACHMENT_UPLOAD", "ATTACHMENT_DOWNLOAD", "BUDGET_GET", "BUDGET_PROPOSE", "BUDGET_DECIDE"), P1Actions.ALL);
        assertEquals(P1Actions.ALL.size(), Set.of(
                P1Actions.MESSAGE_SEND, P1Actions.MESSAGE_LIST, P1Actions.NOTIFICATION_LIST,
                P1Actions.NOTIFICATION_MARK_READ,
                P1Actions.ATTACHMENT_UPLOAD, P1Actions.ATTACHMENT_DOWNLOAD, P1Actions.BUDGET_GET,
                P1Actions.BUDGET_PROPOSE, P1Actions.BUDGET_DECIDE).size());
        assertThrows(UnsupportedOperationException.class, () -> P1Actions.ALL.add("OTHER"));
    }
}
