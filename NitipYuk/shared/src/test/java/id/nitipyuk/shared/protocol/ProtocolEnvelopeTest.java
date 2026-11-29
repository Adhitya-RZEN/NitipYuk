package id.nitipyuk.shared.protocol;

import com.google.gson.JsonObject;
import com.google.gson.JsonNull;
import com.google.gson.JsonParser;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ProtocolEnvelopeTest {
    @Test
    void roundTripsRequestCorrelationAndUnicodePayload() throws Exception {
        JsonObject payload = new JsonObject();
        payload.addProperty("label", "titipan café");
        ProtocolEnvelope request = ProtocolEnvelope.request(
                "00000000-0000-0000-0000-000000000001",
                "00000000-0000-0000-0000-000000000002",
                "PING",
                payload);

        ProtocolEnvelope decoded = ProtocolEnvelope.fromJsonBytes(request.toJsonBytes());

        assertEquals(request, decoded);
        assertEquals("00000000-0000-0000-0000-000000000001", decoded.requestId());
        assertEquals("titipan café", decoded.payload().get("label").getAsString());
    }

    @Test
    void roundTripsTypedErrorResponse() throws Exception {
        ProtocolEnvelope response = ProtocolEnvelope.failure(
                "00000000-0000-0000-0000-000000000001",
                "PING",
                new ProtocolError(ProtocolErrorCode.INVALID_REQUEST, "Permintaan tidak valid."));

        assertEquals(response, ProtocolEnvelope.fromJsonBytes(response.toJsonBytes()));
    }

    @Test
    void keepsExplicitNullPayloadPropertiesAndOmitsAbsentEnvelopeFields() throws Exception {
        JsonObject payload = new JsonObject();
        payload.add("university", JsonNull.INSTANCE);
        payload.addProperty("displayName", "Nama Uji");
        ProtocolEnvelope response = ProtocolEnvelope.success(
                "00000000-0000-0000-0000-000000000001", "PROFILE_GET", payload);

        JsonObject encoded = JsonParser.parseString(new String(response.toJsonBytes(), StandardCharsets.UTF_8))
                .getAsJsonObject();
        JsonObject encodedPayload = encoded.getAsJsonObject("payload");

        assertTrue(encodedPayload.has("university"));
        assertTrue(encodedPayload.get("university").isJsonNull());
        assertFalse(encoded.has("operationId"));
        assertFalse(encoded.has("event"));
        assertFalse(encoded.has("error"));
        assertEquals(response, ProtocolEnvelope.fromJsonBytes(response.toJsonBytes()));
    }

    @Test
    void rejectsMalformedUtf8JsonAndTrailingDocument() {
        assertThrows(java.io.IOException.class,
                () -> ProtocolEnvelope.fromJsonBytes(new byte[] {(byte) 0xc3, (byte) 0x28}));
        assertThrows(java.io.IOException.class,
                () -> ProtocolEnvelope.fromJsonBytes("{} { }".getBytes(StandardCharsets.UTF_8)));
        assertThrows(java.io.IOException.class,
                () -> ProtocolEnvelope.fromJsonBytes("{'type':'REQUEST'}".getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void rejectsUnsupportedVersionMissingFieldsAndInconsistentResponses() {
        assertThrows(java.io.IOException.class, () -> ProtocolEnvelope.fromJsonBytes(
                "{\"version\":2,\"type\":\"EVENT\",\"event\":\"ORDER_CHANGED\",\"payload\":{}}"
                        .getBytes(StandardCharsets.UTF_8)));
        assertThrows(IllegalArgumentException.class, () -> ProtocolEnvelope.request(
                "not-a-uuid", null, "PING", new JsonObject()));
        String inconsistentResponse = "{\"version\":1,\"type\":\"RESPONSE\","
                + "\"requestId\":\"00000000-0000-0000-0000-000000000001\","
                + "\"action\":\"PING\",\"success\":true,\"error\":{\"code\":\"INVALID_REQUEST\","
                + "\"message\":\"bad\"}}";
        assertThrows(java.io.IOException.class, () -> ProtocolEnvelope.fromJsonBytes(
                inconsistentResponse.getBytes(StandardCharsets.UTF_8)));
        String successWithoutPayload = "{\"version\":1,\"type\":\"RESPONSE\","
                + "\"requestId\":\"00000000-0000-0000-0000-000000000001\","
                + "\"action\":\"PING\",\"success\":true}";
        assertThrows(java.io.IOException.class, () -> ProtocolEnvelope.fromJsonBytes(
                successWithoutPayload.getBytes(StandardCharsets.UTF_8)));
    }

    @Test
    void rejectsMalformedOperationIdsUnexpectedResponseIdsAndLongEventNames() {
        assertThrows(IllegalArgumentException.class, () -> ProtocolEnvelope.request(
                "00000000-0000-0000-0000-000000000001", "not-a-uuid", "PING", new JsonObject()));
        assertThrows(IllegalArgumentException.class, () -> new ProtocolEnvelope(
                1, MessageType.RESPONSE, "00000000-0000-0000-0000-000000000001",
                "00000000-0000-0000-0000-000000000002", "PING", null,
                new JsonObject(), true, null));
        assertThrows(IllegalArgumentException.class, () -> ProtocolEnvelope.event("E".repeat(65), new JsonObject()));
    }

    @Test
    void rejectsBlankProtocolErrorMessages() {
        assertThrows(IllegalArgumentException.class,
                () -> new ProtocolError(ProtocolErrorCode.INVALID_REQUEST, "  "));
    }
}
