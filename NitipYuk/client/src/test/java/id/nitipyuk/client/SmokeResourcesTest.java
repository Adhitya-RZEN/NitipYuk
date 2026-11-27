package id.nitipyuk.client;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertNotNull;

class SmokeResourcesTest {
    @Test
    void putsFxmlAndCssBesideTheApplicationOnTheClasspath() {
        assertNotNull(getClass().getResource("smoke.fxml"));
        assertNotNull(getClass().getResource("smoke.css"));
    }
}
