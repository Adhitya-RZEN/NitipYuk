package id.nitipyuk.server.attachment;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;

import id.nitipyuk.shared.protocol.ProtocolErrorCode;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.security.MessageDigest;
import java.util.HexFormat;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.Test;

class ReceiptValidatorTest {
    @Test
    void acceptsCompletePngAndJpegWithMatchingDigests() throws Exception {
        for (String mime : new String[] {"image/png", "image/jpeg"}) {
            byte[] image = image(10, 8, mime);
            ReceiptValidator.Validated validated = ReceiptValidator.validate(mime, sha256(image), image);
            assertArrayEquals(image, validated.bytes());
            assertEquals(sha256(image), validated.sha256());
        }
    }

    @Test
    void rejectsMimeMismatchWrongDigestAndUnsupportedFormat() throws Exception {
        byte[] png = image(4, 4, "image/png");
        assertCode(ProtocolErrorCode.INVALID_REQUEST,
                () -> ReceiptValidator.validate("image/jpeg", sha256(png), png));
        assertCode(ProtocolErrorCode.INVALID_REQUEST,
                () -> ReceiptValidator.validate("image/png", "0".repeat(64), png));
        assertCode(ProtocolErrorCode.INVALID_REQUEST,
                () -> ReceiptValidator.validate("image/gif", sha256(png), png));
    }

    @Test
    void rejectsTruncatedOrCorruptImageEvenWithValidSignatureAndDigest() throws Exception {
        byte[] png = image(20, 20, "image/png");
        byte[] truncated = java.util.Arrays.copyOf(png, png.length - 12);
        assertCode(ProtocolErrorCode.INVALID_REQUEST,
                () -> ReceiptValidator.validate("image/png", sha256(truncated), truncated));

        byte[] corrupt = png.clone();
        corrupt[corrupt.length / 2] ^= 0x7f;
        assertCode(ProtocolErrorCode.INVALID_REQUEST,
                () -> ReceiptValidator.validate("image/png", sha256(corrupt), corrupt));

        byte[] jpeg = image(20, 20, "image/jpeg");
        byte[] truncatedJpeg = java.util.Arrays.copyOf(jpeg, jpeg.length - 2);
        assertCode(ProtocolErrorCode.INVALID_REQUEST,
                () -> ReceiptValidator.validate("image/jpeg", sha256(truncatedJpeg), truncatedJpeg));
    }

    @Test
    void rejectsOversizeAndDimensionsBeforeFullDecode() throws Exception {
        byte[] tooLarge = new byte[ReceiptValidator.MAX_BYTES + 1];
        assertCode(ProtocolErrorCode.INVALID_REQUEST,
                () -> ReceiptValidator.validate("image/png", sha256(tooLarge), tooLarge));

        byte[] tooWide = image(ReceiptValidator.MAX_EDGE + 1, 1, "image/png");
        assertCode(ProtocolErrorCode.INVALID_REQUEST,
                () -> ReceiptValidator.validate("image/png", sha256(tooWide), tooWide));

        byte[] tooManyPixels = image(4_000, 4_000, "image/png");
        assertCode(ProtocolErrorCode.INVALID_REQUEST,
                () -> ReceiptValidator.validate("image/png", sha256(tooManyPixels), tooManyPixels));
    }

    private static byte[] image(int width, int height, String mime) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        image.setRGB(width / 2, height / 2, Color.MAGENTA.getRGB());
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        String format = mime.equals("image/png") ? "png" : "jpeg";
        if (!ImageIO.write(image, format, output)) {
            throw new IllegalStateException("No test image writer for " + format);
        }
        return output.toByteArray();
    }

    private static String sha256(byte[] content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }

    private static void assertCode(ProtocolErrorCode expected, ThrowingRunnable action) {
        AttachmentService.AttachmentFailure failure = assertThrows(
                AttachmentService.AttachmentFailure.class, action::run);
        assertEquals(expected, failure.code());
    }

    @FunctionalInterface
    private interface ThrowingRunnable {
        void run() throws Exception;
    }
}
