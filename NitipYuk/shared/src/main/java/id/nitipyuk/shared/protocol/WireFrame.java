package id.nitipyuk.shared.protocol;

import java.util.Objects;

public record WireFrame(FrameType type, byte[] payload) {
    public WireFrame {
        Objects.requireNonNull(type, "type");
        Objects.requireNonNull(payload, "payload");
        payload = payload.clone();
    }

    @Override
    public byte[] payload() {
        return payload.clone();
    }

    @Override
    public boolean equals(Object other) {
        return other instanceof WireFrame frame
                && type == frame.type
                && java.util.Arrays.equals(payload, frame.payload);
    }

    @Override
    public int hashCode() {
        return 31 * type.hashCode() + java.util.Arrays.hashCode(payload);
    }
}
