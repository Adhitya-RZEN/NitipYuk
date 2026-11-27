package id.nitipyuk.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;

class SmokeResourcesTest {
    @Test
    void putsFxmlAndCssBesideTheApplicationOnTheClasspath() {
        assertNotNull(getClass().getResource("smoke.fxml"));
        assertNotNull(getClass().getResource("smoke.css"));
        assertNotNull(getClass().getResource("/id/nitipyuk/client/ui/design-preview.fxml"));
        assertNotNull(getClass().getResource("/id/nitipyuk/client/ui/design-preview.css"));
        assertNotNull(getClass().getResource("/image/brand/nitipyuk-primary.svg"));
        assertNotNull(getClass().getResource("/image/brand/nitipyuk-monochrome.svg"));
        assertNotNull(getClass().getResource("/image/brand/nitipyuk-app-icon.svg"));
        assertNotNull(getClass().getResource("/fonts/plus-jakarta-sans/OFL.txt"));
        assertNotNull(getClass().getResource("/fonts/plus-jakarta-sans/PlusJakartaSans-Regular.ttf"));
        assertNotNull(getClass().getResource("/fonts/plus-jakarta-sans/PlusJakartaSans-Medium.ttf"));
        assertNotNull(getClass().getResource("/fonts/plus-jakarta-sans/PlusJakartaSans-SemiBold.ttf"));
        assertNotNull(getClass().getResource("/fonts/plus-jakarta-sans/PlusJakartaSans-Bold.ttf"));
    }
}
