package id.nitipyuk.server.attachment;

import id.nitipyuk.shared.protocol.ProtocolErrorCode;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HexFormat;
import java.util.Iterator;
import java.util.Locale;
import java.util.concurrent.Semaphore;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.zip.CRC32;
import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.event.IIOReadWarningListener;
import javax.imageio.stream.ImageInputStream;

/** Bounds and validates receipt bytes without touching SQLite. */
final class ReceiptValidator {
    static final int MAX_BYTES = 5 * 1024 * 1024;
    static final int MAX_EDGE = 6_000;
    static final long MAX_PIXELS = 12_000_000L;
    private static final Semaphore DECODE_PERMITS = new Semaphore(2);

    private ReceiptValidator() { }

    static Validated validate(String contentType, String expectedSha256, byte[] supplied)
            throws AttachmentService.AttachmentFailure {
        if (contentType == null || expectedSha256 == null || supplied == null
                || supplied.length < 1 || supplied.length > MAX_BYTES
                || !expectedSha256.matches("[0-9a-f]{64}")) {
            throw invalid();
        }
        byte[] content = supplied.clone();
        String format;
        if ("image/jpeg".equals(contentType)) {
            format = "jpeg";
            if (content.length < 3 || (content[0] & 0xff) != 0xff
                    || (content[1] & 0xff) != 0xd8 || (content[2] & 0xff) != 0xff) {
                throw invalid();
            }
            if (content.length < 4 || (content[content.length - 2] & 0xff) != 0xff
                    || (content[content.length - 1] & 0xff) != 0xd9) {
                throw invalid();
            }
        } else if ("image/png".equals(contentType)) {
            format = "png";
            byte[] signature = {(byte) 0x89, 'P', 'N', 'G', 13, 10, 26, 10};
            if (content.length < signature.length) {
                throw invalid();
            }
            for (int index = 0; index < signature.length; index++) {
                if (content[index] != signature[index]) {
                    throw invalid();
                }
            }
            validatePngContainer(content);
        } else {
            throw invalid();
        }

        String digest = sha256(content);
        if (!MessageDigest.isEqual(expectedSha256.getBytes(java.nio.charset.StandardCharsets.US_ASCII),
                digest.getBytes(java.nio.charset.StandardCharsets.US_ASCII))) {
            throw invalid();
        }
        if (!DECODE_PERMITS.tryAcquire()) {
            throw new AttachmentService.AttachmentFailure(ProtocolErrorCode.SERVER_BUSY);
        }
        try {
            validateImage(content, format);
        } finally {
            DECODE_PERMITS.release();
        }
        return new Validated(content, digest);
    }

    /** ImageIO accepts some truncated PNG streams; verify every bounded chunk and the final IEND. */
    private static void validatePngContainer(byte[] bytes) throws AttachmentService.AttachmentFailure {
        int position = 8;
        boolean first = true;
        boolean sawData = false;
        boolean sawEnd = false;
        while (position < bytes.length) {
            if (bytes.length - position < 12) {
                throw invalid();
            }
            long unsignedLength = ((long) (bytes[position] & 0xff) << 24)
                    | ((long) (bytes[position + 1] & 0xff) << 16)
                    | ((long) (bytes[position + 2] & 0xff) << 8)
                    | (bytes[position + 3] & 0xffL);
            if (unsignedLength > MAX_BYTES || unsignedLength > bytes.length - position - 12L) {
                throw invalid();
            }
            int chunkLength = (int) unsignedLength;
            String type = new String(bytes, position + 4, 4, java.nio.charset.StandardCharsets.US_ASCII);
            if (first && (!"IHDR".equals(type) || chunkLength != 13)) {
                throw invalid();
            }
            first = false;
            if ("IDAT".equals(type)) {
                sawData = true;
            }
            CRC32 crc = new CRC32();
            crc.update(bytes, position + 4, Integer.BYTES + chunkLength);
            int crcOffset = position + 8 + chunkLength;
            long storedCrc = ((long) (bytes[crcOffset] & 0xff) << 24)
                    | ((long) (bytes[crcOffset + 1] & 0xff) << 16)
                    | ((long) (bytes[crcOffset + 2] & 0xff) << 8)
                    | (bytes[crcOffset + 3] & 0xffL);
            if (crc.getValue() != storedCrc) {
                throw invalid();
            }
            position += 12 + chunkLength;
            if ("IEND".equals(type)) {
                if (chunkLength != 0 || !sawData || position != bytes.length) {
                    throw invalid();
                }
                sawEnd = true;
                break;
            }
        }
        if (first || !sawData || !sawEnd) {
            throw invalid();
        }
    }

    private static void validateImage(byte[] bytes, String expectedFormat)
            throws AttachmentService.AttachmentFailure {
        try (ImageInputStream input = ImageIO.createImageInputStream(new ByteArrayInputStream(bytes))) {
            if (input == null) {
                throw invalid();
            }
            Iterator<ImageReader> readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw invalid();
            }
            ImageReader reader = readers.next();
            AtomicBoolean warning = new AtomicBoolean();
            IIOReadWarningListener warningListener = (source, message) -> warning.set(true);
            reader.addIIOReadWarningListener(warningListener);
            try {
                reader.setInput(input, true, true);
                String actualFormat = reader.getFormatName().toLowerCase(Locale.ROOT);
                if (actualFormat.equals("jpg")) {
                    actualFormat = "jpeg";
                }
                if (!expectedFormat.equals(actualFormat)) {
                    throw invalid();
                }
                int width = reader.getWidth(0);
                int height = reader.getHeight(0);
                if (width < 1 || height < 1 || width > MAX_EDGE || height > MAX_EDGE
                        || (long) width * height > MAX_PIXELS) {
                    throw invalid();
                }
                IIOImage decoded = new IIOImage(reader.read(0), null, null);
                BufferedImage image = (BufferedImage) decoded.getRenderedImage();
                if (warning.get() || image == null || image.getWidth() != width || image.getHeight() != height) {
                    throw invalid();
                }
            } finally {
                reader.removeIIOReadWarningListener(warningListener);
                reader.dispose();
            }
        } catch (AttachmentService.AttachmentFailure failure) {
            throw failure;
        } catch (IOException | RuntimeException failure) {
            throw invalid();
        }
    }

    private static String sha256(byte[] bytes) throws AttachmentService.AttachmentFailure {
        try {
            return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(bytes));
        } catch (NoSuchAlgorithmException impossible) {
            throw new IllegalStateException("SHA-256 is unavailable", impossible);
        }
    }

    private static AttachmentService.AttachmentFailure invalid() {
        return new AttachmentService.AttachmentFailure(ProtocolErrorCode.INVALID_REQUEST);
    }

    record Validated(byte[] bytes, String sha256) {
        Validated {
            bytes = bytes.clone();
        }

        @Override
        public byte[] bytes() {
            return bytes.clone();
        }
    }
}
