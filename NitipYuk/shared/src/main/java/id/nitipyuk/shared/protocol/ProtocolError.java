package id.nitipyuk.shared.protocol;

import java.util.Objects;

public record ProtocolError(ProtocolErrorCode code, String message) {
    public ProtocolError {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(message, "message");
        if (message.length() > 512) {
            throw new IllegalArgumentException("Protocol error message is too long");
        }
    }
}
