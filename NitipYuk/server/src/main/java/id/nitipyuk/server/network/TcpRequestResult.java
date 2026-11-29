package id.nitipyuk.server.network;

import com.google.gson.JsonObject;
import java.util.Objects;

/** Application result for one request: ordinary JSON or a V1 metadata envelope plus binary content. */
public record TcpRequestResult(JsonObject payload, byte[] binaryContent) {
    public TcpRequestResult {
        Objects.requireNonNull(payload, "payload");
        payload = payload.deepCopy();
        binaryContent = binaryContent == null ? null : binaryContent.clone();
    }

    public static TcpRequestResult json(JsonObject payload) {
        return new TcpRequestResult(payload, null);
    }

    public static TcpRequestResult binary(JsonObject payload, byte[] content) {
        return new TcpRequestResult(payload, Objects.requireNonNull(content, "content"));
    }

    @Override
    public JsonObject payload() {
        return payload.deepCopy();
    }

    @Override
    public byte[] binaryContent() {
        return binaryContent == null ? null : binaryContent.clone();
    }
}
