package id.nitipyuk.shared.protocol;

import java.io.IOException;

public enum FrameType {
    JSON(0x01),
    BINARY(0x02);

    private final int code;

    FrameType(int code) {
        this.code = code;
    }

    public byte code() {
        return (byte) code;
    }

    static FrameType fromCode(int code) throws IOException {
        for (FrameType type : values()) {
            if (type.code == code) {
                return type;
            }
        }
        throw new IOException("Unsupported frame type");
    }
}
