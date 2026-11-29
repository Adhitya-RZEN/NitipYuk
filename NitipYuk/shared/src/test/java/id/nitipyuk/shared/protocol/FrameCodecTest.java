package id.nitipyuk.shared.protocol;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.FilterInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;

class FrameCodecTest {
    @Test
    void readsAFrameDeliveredOneByteAtATime() throws IOException {
        WireFrame expected = new WireFrame(FrameType.JSON, "café".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        FrameCodec.write(expected, bytes);
        FilterInputStream fragmented = new FilterInputStream(new ByteArrayInputStream(bytes.toByteArray())) {
            @Override
            public int read(byte[] buffer, int offset, int length) throws IOException {
                return super.read(buffer, offset, Math.min(length, 1));
            }
        };

        assertEquals(expected, FrameCodec.read(fragmented));
    }

    @Test
    void readsMultipleCoalescedFramesAndCleanEof() throws IOException {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        WireFrame first = new WireFrame(FrameType.JSON, "one".getBytes());
        WireFrame second = new WireFrame(FrameType.BINARY, binaryPayload("{\"action\":\"ATTACHMENT_UPLOAD\"}", new byte[] {1, 2, 3}));
        FrameCodec.write(first, bytes);
        FrameCodec.write(second, bytes);

        ByteArrayInputStream input = new ByteArrayInputStream(bytes.toByteArray());

        assertEquals(first, FrameCodec.read(input));
        assertEquals(second, FrameCodec.read(input));
        assertNull(FrameCodec.read(input));
    }

    @Test
    void rejectsInvalidLengthsAndFrameTypesBeforeReadingPayload() {
        assertThrows(IOException.class, () -> FrameCodec.read(header(0)));
        assertThrows(IOException.class, () -> FrameCodec.read(header(-1)));
        assertThrows(IOException.class, () -> FrameCodec.read(header(FrameCodec.MAX_FRAME_BODY_BYTES + 1)));
        byte[] unknownType = ByteBuffer.allocate(5).putInt(1).put((byte) 0x7f).array();
        assertThrows(IOException.class, () -> FrameCodec.read(new ByteArrayInputStream(unknownType)));
    }

    @Test
    void rejectsTruncatedHeaderAndPayload() {
        assertThrows(IOException.class, () -> FrameCodec.read(new ByteArrayInputStream(new byte[] {0, 0})));
        assertThrows(IOException.class, () -> FrameCodec.read(
                new ByteArrayInputStream(new byte[] {0, 0, 0, 3, FrameType.JSON.code(), '{'})));
    }

    @Test
    void rejectsJsonPayloadBeyondTheDocumentedLimit() {
        byte[] oversized = new byte[FrameCodec.MAX_JSON_PAYLOAD_BYTES + 1];
        WireFrame frame = new WireFrame(FrameType.JSON, oversized);

        assertThrows(IOException.class, () -> FrameCodec.write(frame, new ByteArrayOutputStream()));
        byte[] encoded = ByteBuffer.allocate(5).putInt(oversized.length + 1).put(FrameType.JSON.code()).array();
        assertThrows(IOException.class, () -> FrameCodec.read(new ByteArrayInputStream(encoded)));
    }

    @Test
    void rejectsInvalidBinaryMetadataLengthAndMalformedJson() {
        assertThrows(IOException.class, () -> FrameCodec.write(
                new WireFrame(FrameType.BINARY, ByteBuffer.allocate(Integer.BYTES).putInt(-1).array()),
                new ByteArrayOutputStream()));
        assertThrows(IOException.class, () -> FrameCodec.write(
                new WireFrame(FrameType.BINARY,
                        ByteBuffer.allocate(Integer.BYTES).putInt(FrameCodec.MAX_METADATA_BYTES + 1).array()),
                new ByteArrayOutputStream()));
        assertThrows(IOException.class, () -> FrameCodec.write(
                new WireFrame(FrameType.BINARY, binaryPayload("not-json", new byte[0])),
                new ByteArrayOutputStream()));
    }

    @Test
    void keepsFramePayloadImmutableAcrossCalls() {
        byte[] source = {1, 2, 3};
        WireFrame frame = new WireFrame(FrameType.JSON, source);
        source[0] = 9;
        byte[] firstRead = frame.payload();
        firstRead[1] = 9;

        assertArrayEquals(new byte[] {1, 2, 3}, frame.payload());
    }

    @Test
    void encodesAndDecodesBinaryMetadataAndContentWithoutMixingBoundaries() throws Exception {
        byte[] metadata = "{\"version\":1,\"type\":\"REQUEST\"}".getBytes(StandardCharsets.UTF_8);
        byte[] content = {0, 1, 2, (byte) 0xff, 42};
        byte[] payload = FrameCodec.encodeBinaryPayload(metadata, content);
        ByteArrayOutputStream encodedFrame = new ByteArrayOutputStream();
        FrameCodec.write(new WireFrame(FrameType.BINARY, payload), encodedFrame);

        WireFrame decoded = FrameCodec.read(new ByteArrayInputStream(encodedFrame.toByteArray()));
        FrameCodec.BinaryPayload pieces = FrameCodec.decodeBinaryPayload(decoded);
        assertArrayEquals(metadata, pieces.metadata());
        assertArrayEquals(content, pieces.content());
    }

    @Test
    void rejectsBinaryContentOverTheLimitAndInvalidMetadataEncoding() {
        byte[] tooMuch = new byte[FrameCodec.MAX_BINARY_PAYLOAD_BYTES + 1];
        assertThrows(IOException.class, () -> FrameCodec.encodeBinaryPayload(
                "{}".getBytes(StandardCharsets.UTF_8), tooMuch));
        WireFrame invalid = new WireFrame(FrameType.BINARY,
                binaryPayload("{}", new byte[0]));
        assertThrows(IOException.class, () -> FrameCodec.decodeBinaryPayload(
                new WireFrame(FrameType.JSON, invalid.payload())));
    }

    @Test
    void enforcesContentLimitIndependentlyFromMetadataAllowance() {
        byte[] smallMetadata = "{}".getBytes(StandardCharsets.UTF_8);
        byte[] contentOverLimit = new byte[FrameCodec.MAX_BINARY_PAYLOAD_BYTES + 1];
        int payloadLength = Integer.BYTES + smallMetadata.length + contentOverLimit.length;
        byte[] payload = ByteBuffer.allocate(payloadLength)
                .putInt(smallMetadata.length).put(smallMetadata).put(contentOverLimit).array();
        WireFrame frame = new WireFrame(FrameType.BINARY, payload);
        assertThrows(IOException.class, () -> FrameCodec.write(frame, new ByteArrayOutputStream()));
    }

    private static ByteArrayInputStream header(int length) {
        return new ByteArrayInputStream(ByteBuffer.allocate(4).putInt(length).array());
    }

    private static byte[] binaryPayload(String metadata, byte[] content) {
        byte[] encodedMetadata = metadata.getBytes(StandardCharsets.UTF_8);
        ByteBuffer payload = ByteBuffer.allocate(Integer.BYTES + encodedMetadata.length + content.length);
        payload.putInt(encodedMetadata.length);
        payload.put(encodedMetadata);
        payload.put(content);
        return payload.array();
    }
}
