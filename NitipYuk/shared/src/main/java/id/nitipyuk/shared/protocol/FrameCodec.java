package id.nitipyuk.shared.protocol;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.Strictness;
import com.google.gson.stream.JsonReader;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.CharacterCodingException;
import java.nio.charset.CodingErrorAction;
import java.nio.charset.StandardCharsets;
import java.util.Objects;
import java.util.Arrays;

public final class FrameCodec {
    public static final int MAX_JSON_PAYLOAD_BYTES = 64 * 1024;
    public static final int MAX_METADATA_BYTES = 16 * 1024;
    public static final int MAX_BINARY_PAYLOAD_BYTES = 5 * 1024 * 1024;
    public static final int MAX_FRAME_BODY_BYTES = 1 + Integer.BYTES + MAX_METADATA_BYTES
            + MAX_BINARY_PAYLOAD_BYTES;

    private FrameCodec() {
    }

    public static WireFrame read(InputStream input) throws IOException {
        Objects.requireNonNull(input, "input");
        int firstHeaderByte = input.read();
        if (firstHeaderByte == -1) {
            return null;
        }

        byte[] header = new byte[Integer.BYTES];
        header[0] = (byte) firstHeaderByte;
        readFully(input, header, 1, Integer.BYTES - 1);
        int frameLength = ByteBuffer.wrap(header).getInt();
        if (frameLength < 1 || frameLength > MAX_FRAME_BODY_BYTES) {
            throw new IOException("Frame length is outside the supported range");
        }

        int typeCode = input.read();
        if (typeCode == -1) {
            throw new EOFException("Truncated frame type");
        }
        FrameType type = FrameType.fromCode(typeCode);
        int payloadLength = frameLength - 1;
        validateLength(type, payloadLength);

        byte[] payload = new byte[payloadLength];
        if (type == FrameType.BINARY) {
            readFully(input, payload, 0, Integer.BYTES);
            int metadataLength = ByteBuffer.wrap(payload, 0, Integer.BYTES).getInt();
            validateMetadataLength(metadataLength, payloadLength);
            readFully(input, payload, Integer.BYTES, payloadLength - Integer.BYTES);
            validateMetadata(payload, metadataLength);
        } else {
            readFully(input, payload, 0, payloadLength);
        }
        return new WireFrame(type, payload);
    }

    public static void write(WireFrame frame, OutputStream output) throws IOException {
        Objects.requireNonNull(frame, "frame");
        Objects.requireNonNull(output, "output");
        byte[] payload = frame.payload();
        validateLength(frame.type(), payload.length);
        if (frame.type() == FrameType.BINARY) {
            int metadataLength = ByteBuffer.wrap(payload, 0, Integer.BYTES).getInt();
            validateMetadataLength(metadataLength, payload.length);
            validateMetadata(payload, metadataLength);
        }

        output.write(ByteBuffer.allocate(Integer.BYTES).putInt(payload.length + 1).array());
        output.write(frame.type().code());
        output.write(payload);
        output.flush();
    }

    /** Builds the bounded binary payload: metadata length, strict JSON metadata, then opaque bytes. */
    public static byte[] encodeBinaryPayload(byte[] metadata, byte[] content) throws IOException {
        Objects.requireNonNull(metadata, "metadata");
        Objects.requireNonNull(content, "content");
        if (content.length > MAX_BINARY_PAYLOAD_BYTES) {
            throw new IOException("Binary content exceeds the supported payload size");
        }
        int payloadLength;
        try {
            payloadLength = Math.addExact(Integer.BYTES, Math.addExact(metadata.length, content.length));
        } catch (ArithmeticException exception) {
            throw new IOException("Binary payload exceeds the supported payload size", exception);
        }
        validateLength(FrameType.BINARY, payloadLength);
        validateMetadataLength(metadata.length, payloadLength);
        byte[] payload = ByteBuffer.allocate(payloadLength)
                .putInt(metadata.length).put(metadata).put(content).array();
        validateMetadata(payload, metadata.length);
        return payload;
    }

    /** Splits a validated binary frame without interpreting its application-level request schema. */
    public static BinaryPayload decodeBinaryPayload(WireFrame frame) throws IOException {
        Objects.requireNonNull(frame, "frame");
        if (frame.type() != FrameType.BINARY) {
            throw new IOException("Expected a binary frame");
        }
        byte[] payload = frame.payload();
        validateLength(FrameType.BINARY, payload.length);
        if (payload.length < Integer.BYTES) {
            throw new IOException("Binary metadata length is missing");
        }
        int metadataLength = ByteBuffer.wrap(payload, 0, Integer.BYTES).getInt();
        validateMetadataLength(metadataLength, payload.length);
        validateMetadata(payload, metadataLength);
        return new BinaryPayload(
                Arrays.copyOfRange(payload, Integer.BYTES, Integer.BYTES + metadataLength),
                Arrays.copyOfRange(payload, Integer.BYTES + metadataLength, payload.length));
    }

    private static void validateLength(FrameType type, int payloadLength) throws IOException {
        if (type == FrameType.JSON && payloadLength > MAX_JSON_PAYLOAD_BYTES) {
            throw new IOException("JSON frame exceeds the supported payload size");
        }
        if (type == FrameType.BINARY
                && (payloadLength < Integer.BYTES
                        || payloadLength > Integer.BYTES + MAX_METADATA_BYTES + MAX_BINARY_PAYLOAD_BYTES)) {
            throw new IOException("Binary frame exceeds the supported payload size");
        }
    }

    private static void validateMetadataLength(int metadataLength, int payloadLength) throws IOException {
        if (metadataLength < 2 || metadataLength > MAX_METADATA_BYTES
                || metadataLength > payloadLength - Integer.BYTES
                || payloadLength - Integer.BYTES - metadataLength > MAX_BINARY_PAYLOAD_BYTES) {
            throw new IOException("Binary metadata length is outside the supported range");
        }
    }

    private static void validateMetadata(byte[] payload, int metadataLength) throws IOException {
        final String text;
        try {
            text = StandardCharsets.UTF_8.newDecoder()
                    .onMalformedInput(CodingErrorAction.REPORT)
                    .onUnmappableCharacter(CodingErrorAction.REPORT)
                    .decode(ByteBuffer.wrap(payload, Integer.BYTES, metadataLength))
                    .toString();
        } catch (CharacterCodingException exception) {
            throw new IOException("Binary metadata is not valid UTF-8", exception);
        }

        try (JsonReader reader = new JsonReader(new StringReader(text))) {
            reader.setStrictness(Strictness.STRICT);
            JsonElement metadata = JsonParser.parseReader(reader);
            if (!(metadata instanceof JsonObject) || reader.peek() != com.google.gson.stream.JsonToken.END_DOCUMENT) {
                throw new IOException("Binary metadata must be one JSON object");
            }
        } catch (RuntimeException exception) {
            throw new IOException("Binary metadata is invalid", exception);
        }
    }

    private static void readFully(InputStream input, byte[] target, int offset, int length) throws IOException {
        int position = offset;
        int end = offset + length;
        while (position < end) {
            int count = input.read(target, position, end - position);
            if (count == -1) {
                throw new EOFException("Truncated frame");
            }
            if (count == 0) {
                int nextByte = input.read();
                if (nextByte == -1) {
                    throw new EOFException("Truncated frame");
                }
                target[position++] = (byte) nextByte;
            } else {
                position += count;
            }
        }
    }

    public record BinaryPayload(byte[] metadata, byte[] content) {
        public BinaryPayload {
            Objects.requireNonNull(metadata, "metadata");
            Objects.requireNonNull(content, "content");
            metadata = metadata.clone();
            content = content.clone();
        }

        @Override
        public byte[] metadata() {
            return metadata.clone();
        }

        @Override
        public byte[] content() {
            return content.clone();
        }
    }
}
