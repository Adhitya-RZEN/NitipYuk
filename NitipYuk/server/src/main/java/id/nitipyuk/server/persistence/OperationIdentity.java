package id.nitipyuk.server.persistence;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonArray;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.JsonPrimitive;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import java.io.IOException;
import java.io.StringReader;
import java.math.BigDecimal;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.text.Normalizer;
import java.util.HexFormat;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;

/** Idempotency scope plus a canonical, credential-free JSON payload fingerprint. */
public final class OperationIdentity {
    private static final int MAX_CANONICAL_PAYLOAD_BYTES = 64 * 1024;
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final Set<String> CREDENTIAL_FIELDS = Set.of(
            "pwd", "passwd", "passcode", "pin", "otp", "securitycode", "authenticationcode",
            "auth", "bearer", "cookie", "sessionid", "apikey", "privatekey");

    private final UUID actorId;
    private final UUID operationId;
    private final String action;
    private final String payloadSha256;

    private OperationIdentity(UUID actorId, UUID operationId, String action, String payloadSha256) {
        this.actorId = Objects.requireNonNull(actorId, "actorId");
        this.operationId = Objects.requireNonNull(operationId, "operationId");
        this.action = Objects.requireNonNull(action, "action");
        if (!action.matches("[A-Z][A-Z0-9_]{0,63}")) {
            throw new IllegalArgumentException("Action must be a protocol action name");
        }
        if (Set.of("REGISTER", "LOGIN", "LOGOUT", "PASSWORD_CHANGE").contains(action)) {
            throw new IllegalArgumentException("Credential and session actions do not use operation IDs");
        }
        if (!payloadSha256.matches("[0-9a-f]{64}")) {
            throw new IllegalArgumentException("Payload fingerprint must be a lowercase SHA-256 hex value");
        }
        this.payloadSha256 = payloadSha256;
    }

    /**
     * Builds a stable fingerprint from strict JSON object input. Keys are sorted recursively and
     * numbers are normalized before hashing. Callers must omit passwords and credentials.
     */
    public static OperationIdentity forCanonicalPayload(
            UUID actorId, UUID operationId, String action, byte[] payloadJson) {
        Objects.requireNonNull(payloadJson, "payloadJson");
        if (payloadJson.length == 0 || payloadJson.length > MAX_CANONICAL_PAYLOAD_BYTES) {
            throw new IllegalArgumentException("Payload is outside the supported size range");
        }
        String text = decodeStrictUtf8(payloadJson);
        JsonObject object = parseObject(text, "operation payload");
        ensureCredentialFree(object);
        JsonElement canonical = canonicalize(object);
        byte[] canonicalBytes = GSON.toJson(canonical).getBytes(StandardCharsets.UTF_8);
        if (canonicalBytes.length > MAX_CANONICAL_PAYLOAD_BYTES) {
            throw new IllegalArgumentException("Canonical payload exceeds the supported size range");
        }
        return new OperationIdentity(actorId, operationId, action, sha256(canonicalBytes));
    }

    UUID actorId() {
        return actorId;
    }

    UUID operationId() {
        return operationId;
    }

    String action() {
        return action;
    }

    String payloadSha256() {
        return payloadSha256;
    }

    static void ensureCredentialFree(JsonElement element) {
        if (element.isJsonObject()) {
            for (var entry : element.getAsJsonObject().entrySet()) {
                if (isCredentialField(entry.getKey())) {
                    throw new IllegalArgumentException("Credential fields cannot be stored in operation results");
                }
                ensureCredentialFree(entry.getValue());
            }
        } else if (element.isJsonArray()) {
            for (JsonElement child : element.getAsJsonArray()) {
                ensureCredentialFree(child);
            }
        }
    }

    private static JsonElement canonicalize(JsonElement element) {
        if (element.isJsonObject()) {
            JsonObject sorted = new JsonObject();
            JsonObject object = element.getAsJsonObject();
            for (String key : new TreeSet<>(object.keySet())) {
                sorted.add(key, canonicalize(object.get(key)));
            }
            return sorted;
        }
        if (element.isJsonArray()) {
            JsonArray sorted = new JsonArray();
            for (JsonElement child : element.getAsJsonArray()) {
                sorted.add(canonicalize(child));
            }
            return sorted;
        }
        if (element.isJsonPrimitive() && element.getAsJsonPrimitive().isNumber()) {
            BigDecimal number = new BigDecimal(element.getAsString()).stripTrailingZeros();
            return new JsonPrimitive(number.signum() == 0 ? BigDecimal.ZERO : number);
        }
        return element.deepCopy();
    }

    private static JsonObject parseObject(String text, String field) {
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setStrictness(Strictness.STRICT);
            JsonElement parsed = JsonParser.parseReader(reader);
            if (!parsed.isJsonObject() || reader.peek() != com.google.gson.stream.JsonToken.END_DOCUMENT) {
                throw new IllegalArgumentException(field + " must be one JSON object");
            }
            return parsed.getAsJsonObject();
        } catch (IOException | RuntimeException exception) {
            throw new IllegalArgumentException(field + " is invalid", exception);
        }
    }

    private static String decodeStrictUtf8(byte[] value) {
        try {
            return StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(value))
                    .toString();
        } catch (CharacterCodingException exception) {
            throw new IllegalArgumentException("JSON is not valid UTF-8", exception);
        }
    }

    private static String sha256(byte[] value) {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value));
        } catch (NoSuchAlgorithmException exception) {
            throw new IllegalStateException("SHA-256 is unavailable", exception);
        }
    }

    private static boolean isCredentialField(String key) {
        String normalized = Normalizer.normalize(key, Normalizer.Form.NFKC)
                .replaceAll("[^A-Za-z0-9]", "")
                .toLowerCase(Locale.ROOT);
        return CREDENTIAL_FIELDS.contains(normalized)
                || normalized.contains("password")
                || normalized.contains("passphrase")
                || normalized.contains("credential")
                || normalized.contains("secret")
                || normalized.contains("token")
                || normalized.contains("authorization");
    }
}
