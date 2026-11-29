package id.nitipyuk.shared.discovery;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import java.io.IOException;
import java.io.StringReader;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.HexFormat;
import java.util.Objects;
import java.util.Set;

/** Strict, non-authoritative UDP discovery datagram contract. */
public final class DiscoveryProtocol {
    public static final int VERSION = 1;
    public static final int MAX_DATAGRAM_BYTES = 256;
    public static final int DEFAULT_PORT = 5051;
    public static final String SERVICE_NAME = "NitipYuk";

    private static final SecureRandom RANDOM = new SecureRandom();
    private static final Set<String> REQUEST_KEYS = Set.of("version", "type", "nonce", "service");
    private static final Set<String> RESPONSE_KEYS = Set.of("version", "type", "nonce", "service", "tcpPort");

    private DiscoveryProtocol() { }

    public static String newNonce() {
        byte[] nonce = new byte[16];
        RANDOM.nextBytes(nonce);
        return HexFormat.of().formatHex(nonce);
    }

    public static byte[] encodeRequest(String nonce) {
        requireNonce(nonce);
        JsonObject json = new JsonObject();
        json.addProperty("version", VERSION);
        json.addProperty("type", "DISCOVER");
        json.addProperty("nonce", nonce);
        json.addProperty("service", SERVICE_NAME);
        return encode(json);
    }

    public static byte[] encodeResponse(String nonce, int tcpPort) {
        requireNonce(nonce);
        requireTcpPort(tcpPort);
        JsonObject json = new JsonObject();
        json.addProperty("version", VERSION);
        json.addProperty("type", "SERVER");
        json.addProperty("nonce", nonce);
        json.addProperty("service", SERVICE_NAME);
        json.addProperty("tcpPort", tcpPort);
        byte[] result = encode(json);
        if (result.length > MAX_DATAGRAM_BYTES) {
            throw new IllegalArgumentException("Discovery response exceeds the supported size");
        }
        return result;
    }

    public static Request decodeRequest(byte[] datagram) throws IOException {
        JsonObject object = decodeObject(datagram);
        if (!object.keySet().equals(REQUEST_KEYS)
                || integer(object, "version") != VERSION
                || !string(object, "type").equals("DISCOVER")
                || !string(object, "service").equals(SERVICE_NAME)) {
            throw new IOException("Invalid discovery request");
        }
        String nonce = string(object, "nonce");
        if (!isNonce(nonce)) {
            throw new IOException("Invalid discovery nonce");
        }
        return new Request(nonce);
    }

    public static Response decodeResponse(byte[] datagram) throws IOException {
        JsonObject object = decodeObject(datagram);
        if (!object.keySet().equals(RESPONSE_KEYS)
                || integer(object, "version") != VERSION
                || !string(object, "type").equals("SERVER")
                || !string(object, "service").equals(SERVICE_NAME)) {
            throw new IOException("Invalid discovery response");
        }
        String nonce = string(object, "nonce");
        if (!isNonce(nonce)) {
            throw new IOException("Invalid discovery nonce");
        }
        int tcpPort = integer(object, "tcpPort");
        if (tcpPort < 1 || tcpPort > 65535) {
            throw new IOException("Invalid discovered TCP port");
        }
        return new Response(nonce, tcpPort);
    }

    public static boolean isAllowedPrivateAddress(InetAddress address) {
        Objects.requireNonNull(address, "address");
        if (address.isAnyLocalAddress() || address.isMulticastAddress()) {
            return false;
        }
        if (address.isLoopbackAddress() || address.isSiteLocalAddress() || address.isLinkLocalAddress()) {
            return true;
        }
        byte[] raw = address.getAddress();
        return raw.length == 16 && (raw[0] & 0xfe) == 0xfc; // IPv6 unique-local fc00::/7
    }

    public static boolean isEligibleBroadcast(InetAddress address) {
        return address instanceof Inet4Address && isAllowedPrivateAddress(address)
                && !address.isLoopbackAddress() && !address.isLinkLocalAddress();
    }

    private static byte[] encode(JsonObject json) {
        byte[] bytes = json.toString().getBytes(StandardCharsets.UTF_8);
        if (bytes.length > MAX_DATAGRAM_BYTES) {
            throw new IllegalArgumentException("Discovery datagram exceeds the supported size");
        }
        return bytes;
    }

    private static JsonObject decodeObject(byte[] datagram) throws IOException {
        Objects.requireNonNull(datagram, "datagram");
        if (datagram.length < 2 || datagram.length > MAX_DATAGRAM_BYTES) {
            throw new IOException("Discovery datagram size is outside the supported range");
        }
        final String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(datagram))
                    .toString();
        } catch (CharacterCodingException exception) {
            throw new IOException("Discovery datagram is not valid UTF-8", exception);
        }
        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setStrictness(Strictness.STRICT);
            JsonElement parsed = JsonParser.parseReader(reader);
            if (!(parsed instanceof JsonObject object)
                    || reader.peek() != com.google.gson.stream.JsonToken.END_DOCUMENT) {
                throw new IOException("Discovery datagram must be one JSON object");
            }
            return object;
        } catch (RuntimeException exception) {
            throw new IOException("Discovery datagram is invalid JSON", exception);
        }
    }

    private static String string(JsonObject object, String key) throws IOException {
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw new IOException("Invalid discovery field: " + key);
        }
        return value.getAsString();
    }

    private static int integer(JsonObject object, String key) throws IOException {
        JsonElement value = object.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw new IOException("Invalid discovery field: " + key);
        }
        String text = value.getAsString();
        if (!text.matches("0|[1-9][0-9]*")) {
            throw new IOException("Invalid discovery field: " + key);
        }
        try {
            return Integer.parseInt(text);
        } catch (NumberFormatException exception) {
            throw new IOException("Invalid discovery field: " + key, exception);
        }
    }

    private static boolean isNonce(String nonce) {
        return nonce.matches("[0-9a-f]{32}");
    }

    private static void requireNonce(String nonce) {
        Objects.requireNonNull(nonce, "nonce");
        if (!isNonce(nonce)) {
            throw new IllegalArgumentException("Nonce must contain 32 lowercase hexadecimal characters");
        }
    }

    private static void requireTcpPort(int port) {
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("TCP port must be 1..65535");
        }
    }

    public record Request(String nonce) {
        public Request { requireNonce(nonce); }
    }

    public record Response(String nonce, int tcpPort) {
        public Response {
            requireNonce(nonce);
            requireTcpPort(tcpPort);
        }
    }
}
