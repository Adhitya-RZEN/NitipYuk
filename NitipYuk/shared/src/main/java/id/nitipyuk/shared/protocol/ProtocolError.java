package id.nitipyuk.shared.protocol;

import java.util.Objects;

public record ProtocolError(ProtocolErrorCode code, String message) {
    public ProtocolError {
        Objects.requireNonNull(code, "code");
        Objects.requireNonNull(message, "message");
        if (message.isBlank() || message.length() > 512) {
            throw new IllegalArgumentException("Protocol error message must contain 1 to 512 characters");
        }
    }
}
