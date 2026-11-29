package id.nitipyuk.shared.protocol;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonObject;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.UUID;

public record ProtocolEnvelope(
        int version,
        MessageType type,
        String requestId,
        String operationId,
        String action,
        String event,
        JsonObject payload,
        Boolean success,
        ProtocolError error) {

    private static final Gson GSON = new GsonBuilder().create();
    private static final Gson SERIALIZER = new GsonBuilder().serializeNulls().create();

    public ProtocolEnvelope {
        if (version != 1) {
            throw new IllegalArgumentException("Unsupported protocol version");
        }
        Objects.requireNonNull(type, "type");
        payload = payload == null ? null : payload.deepCopy();
        validateIdentifier(requestId, "requestId");
        validateIdentifier(operationId, "operationId");
        validateAction(action);
        switch (type) {
            case REQUEST -> {
                requireUuid(requestId, "requestId");
                requireOptionalUuid(operationId, "operationId");
                requireText(action, "action");
                Objects.requireNonNull(payload, "payload");
                if (event != null || success != null || error != null) {
                    throw new IllegalArgumentException("Invalid request envelope fields");
                }
            }
            case RESPONSE -> {
                requireUuid(requestId, "requestId");
                requireText(action, "action");
                if (event != null || operationId != null || success == null) {
                    throw new IllegalArgumentException("Invalid response envelope fields");
                }
                if (success && (error != null || payload == null)
                        || !success && (error == null || payload != null)) {
                    throw new IllegalArgumentException("Response success and error fields disagree");
                }
            }
            case EVENT -> {
                if (requestId != null || operationId != null || action != null || success != null || error != null) {
                    throw new IllegalArgumentException("Invalid event envelope fields");
                }
                requireText(event, "event");
                if (event.length() > 64) {
                    throw new IllegalArgumentException("Event exceeds the supported length");
                }
                Objects.requireNonNull(payload, "payload");
            }
        }
    }

    public static ProtocolEnvelope request(String requestId, String operationId, String action, JsonObject payload) {
        return new ProtocolEnvelope(1, MessageType.REQUEST, requestId, operationId, action, null, payload, null, null);
    }

    public static ProtocolEnvelope success(String requestId, String action, JsonObject payload) {
        return new ProtocolEnvelope(1, MessageType.RESPONSE, requestId, null, action, null,
                payload == null ? new JsonObject() : payload, true, null);
    }

    public static ProtocolEnvelope failure(String requestId, String action, ProtocolError error) {
        return new ProtocolEnvelope(1, MessageType.RESPONSE, requestId, null, action, null,
                null, false, error);
    }

    public static ProtocolEnvelope event(String event, JsonObject payload) {
        return new ProtocolEnvelope(1, MessageType.EVENT, null, null, null, event, payload, null, null);
    }

    @Override
    public JsonObject payload() {
        return payload == null ? null : payload.deepCopy();
    }

    public byte[] toJsonBytes() throws IOException {
        JsonObject envelope = new JsonObject();
        envelope.addProperty("version", version);
        envelope.addProperty("type", type.name());
        if (requestId != null) envelope.addProperty("requestId", requestId);
        if (operationId != null) envelope.addProperty("operationId", operationId);
        if (action != null) envelope.addProperty("action", action);
        if (event != null) envelope.addProperty("event", event);
        if (payload != null) envelope.add("payload", payload.deepCopy());
        if (success != null) envelope.addProperty("success", success);
        if (error != null) envelope.add("error", SERIALIZER.toJsonTree(error));

        byte[] json = SERIALIZER.toJson(envelope).getBytes(StandardCharsets.UTF_8);
        if (json.length > FrameCodec.MAX_JSON_PAYLOAD_BYTES) {
            throw new IOException("JSON envelope exceeds the supported payload size");
        }
        return json;
    }

    public static ProtocolEnvelope fromJsonBytes(byte[] json) throws IOException {
        Objects.requireNonNull(json, "json");
        if (json.length > FrameCodec.MAX_JSON_PAYLOAD_BYTES) {
            throw new IOException("JSON envelope exceeds the supported payload size");
        }

        final String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(json))
                    .toString();
        } catch (CharacterCodingException exception) {
            throw new IOException("JSON envelope is not valid UTF-8", exception);
        }

        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setStrictness(Strictness.STRICT);
            ProtocolEnvelope envelope = GSON.fromJson(reader, ProtocolEnvelope.class);
            if (envelope == null || reader.peek() != com.google.gson.stream.JsonToken.END_DOCUMENT) {
                throw new IOException("JSON envelope contains trailing data");
            }
            return envelope;
        } catch (RuntimeException exception) {
            throw new IOException("JSON envelope is invalid", exception);
        }
    }

    private static void validateIdentifier(String identifier, String field) {
        if (identifier != null && identifier.length() > 36) {
            throw new IllegalArgumentException(field + " exceeds the supported length");
        }
    }

    private static void validateAction(String value) {
        if (value != null && value.length() > 64) {
            throw new IllegalArgumentException("Action exceeds the supported length");
        }
    }

    private static void requireUuid(String value, String field) {
        requireText(value, field);
        try {
            if (!UUID.fromString(value).toString().equals(value)) {
                throw new IllegalArgumentException(field + " must be a canonical UUID");
            }
        } catch (IllegalArgumentException exception) {
            throw new IllegalArgumentException(field + " must be a canonical UUID", exception);
        }
    }

    private static void requireOptionalUuid(String value, String field) {
        if (value != null) {
            requireUuid(value, field);
        }
    }

    private static void requireText(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new IllegalArgumentException(field + " is required");
        }
    }
}
