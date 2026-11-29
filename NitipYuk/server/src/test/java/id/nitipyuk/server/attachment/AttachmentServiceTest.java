package id.nitipyuk.server.attachment;

import static org.junit.jupiter.api.Assertions.assertArrayEquals;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.google.gson.JsonObject;
import com.google.gson.Gson;
import id.nitipyuk.server.persistence.IdempotencyConflictException;
import id.nitipyuk.server.persistence.IdempotencyStore;
import id.nitipyuk.server.persistence.SqliteDatabase;
import id.nitipyuk.server.persistence.UserAccountRepository;
import id.nitipyuk.server.persistence.WriteCoordinator;
import id.nitipyuk.server.security.PasswordHash;
import id.nitipyuk.shared.protocol.ProtocolErrorCode;
import java.awt.Color;
import java.awt.image.BufferedImage;
import java.io.ByteArrayOutputStream;
import java.nio.charset.StandardCharsets;
import java.nio.file.Path;
import java.security.MessageDigest;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.time.Instant;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import javax.imageio.ImageIO;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class AttachmentServiceTest {
    private static final Gson GSON = new Gson();
    private static final PasswordHash TEST_HASH = PasswordHash.fromEncoded(
            "pbkdf2-sha256$600000$AAAAAAAAAAAAAAAAAAAAAA$AAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAAA");

    @TempDir
    Path temporaryDirectory;

    private SqliteDatabase database;
    private WriteCoordinator writes;
    private AttachmentService service;
    private UUID requesterId;
    private UUID runnerId;
    private UUID outsiderId;
    private UUID orderId;
    private byte[] imageBytes;
    private String imageSha256;

    @BeforeEach
    void setUp() throws Exception {
        database = new SqliteDatabase(temporaryDirectory.resolve("attachments.sqlite"));
        writes = new WriteCoordinator(database);
        service = new AttachmentService(database, writes, new IdempotencyStore(writes));
        requesterId = UUID.randomUUID();
        runnerId = UUID.randomUUID();
        outsiderId = UUID.randomUUID();
        orderId = UUID.randomUUID();
        UserAccountRepository users = new UserAccountRepository(database, writes);
        users.create(requesterId, "receipt.requester", "Receipt Requester", TEST_HASH, Instant.now());
        users.create(runnerId, "receipt.runner", "Receipt Runner", TEST_HASH, Instant.now());
        users.create(outsiderId, "receipt.outsider", "Receipt Outsider", TEST_HASH, Instant.now());
        insertOrder("PURCHASING");
        imageBytes = png(24, 18);
        imageSha256 = sha256(imageBytes);
    }

    @Test
    void uploadCommitsAndParticipantDownloadReturnsExactDefensiveBytes() throws Exception {
        UUID operationId = UUID.randomUUID();
        AttachmentService.UploadOutcome outcome = upload(runnerId, operationId, orderId, imageBytes, imageSha256);

        assertTrue(outcome.committed());
        assertFalse(outcome.replayed());
        assertEquals(orderId, outcome.result().orderId());
        assertEquals(imageBytes.length, outcome.result().sizeBytes());
        assertEquals(imageSha256, outcome.result().sha256());
        assertEquals(1, count("attachments"));
        assertEquals(1, countOperations());

        AttachmentService.Download downloaded = service.download(requesterId, orderId).orElseThrow();
        assertArrayEquals(imageBytes, downloaded.content());
        byte[] returned = downloaded.content();
        returned[0] = 0;
        assertArrayEquals(imageBytes, downloaded.content());
        assertEquals(imageSha256, downloaded.sha256());
        assertEquals(imageBytes.length, downloaded.sizeBytes());
    }

    @Test
    void exactRetryReplaysSameReceiptAndSecondOperationCannotReplaceIt() throws Exception {
        UUID operationId = UUID.randomUUID();
        AttachmentService.UploadOutcome original = upload(runnerId, operationId, orderId, imageBytes, imageSha256);
        AttachmentService.UploadOutcome replay = upload(runnerId, operationId, orderId, imageBytes, imageSha256);
        assertTrue(replay.committed());
        assertTrue(replay.replayed());
        assertEquals(original.result().attachmentId(), replay.result().attachmentId());
        assertEquals(1, count("attachments"));
        assertEquals(1, countOperations());

        AttachmentService.UploadOutcome anotherOperation = upload(
                runnerId, UUID.randomUUID(), orderId, imageBytes, imageSha256);
        assertFalse(anotherOperation.committed());
        assertEquals(ProtocolErrorCode.VERSION_CONFLICT, anotherOperation.errorCode());
        assertEquals(1, count("attachments"));
    }

    @Test
    void concurrentExactRetriesCreateOnlyOneReceiptAndReturnOneStableIdentity() throws Exception {
        UUID operationId = UUID.randomUUID();
        CountDownLatch ready = new CountDownLatch(2);
        CountDownLatch start = new CountDownLatch(1);
        try (var executor = Executors.newFixedThreadPool(2)) {
            Future<AttachmentService.UploadOutcome> first = executor.submit(() -> {
                ready.countDown();
                if (!start.await(2, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Concurrent upload gate timed out");
                }
                return upload(runnerId, operationId, orderId, imageBytes, imageSha256);
            });
            Future<AttachmentService.UploadOutcome> second = executor.submit(() -> {
                ready.countDown();
                if (!start.await(2, TimeUnit.SECONDS)) {
                    throw new IllegalStateException("Concurrent upload gate timed out");
                }
                return upload(runnerId, operationId, orderId, imageBytes, imageSha256);
            });
            assertTrue(ready.await(2, TimeUnit.SECONDS));
            start.countDown();
            AttachmentService.UploadOutcome a = first.get(5, TimeUnit.SECONDS);
            AttachmentService.UploadOutcome b = second.get(5, TimeUnit.SECONDS);
            assertTrue(a.committed());
            assertTrue(b.committed());
            assertNotEquals(a.replayed(), b.replayed());
            assertEquals(a.result().attachmentId(), b.result().attachmentId());
            assertEquals(1, count("attachments"));
            assertEquals(1, countOperations());
        }
    }

    @Test
    void operationIdCannotBeReplayedWithDifferentReceiptPayload() throws Exception {
        UUID operationId = UUID.randomUUID();
        upload(runnerId, operationId, orderId, imageBytes, imageSha256);
        byte[] other = png(15, 12);
        assertNotEquals(imageSha256, sha256(other));
        assertThrows(IdempotencyConflictException.class,
                () -> upload(runnerId, operationId, orderId, other, sha256(other)));
        assertEquals(1, count("attachments"));
    }

    @Test
    void uploadAuthorizationAndStateAreCheckedInsideTheWriteTransaction() throws Exception {
        AttachmentService.UploadOutcome requester = upload(
                requesterId, UUID.randomUUID(), orderId, imageBytes, imageSha256);
        assertFalse(requester.committed());
        assertEquals(ProtocolErrorCode.FORBIDDEN, requester.errorCode());
        AttachmentService.UploadOutcome outsider = upload(
                outsiderId, UUID.randomUUID(), orderId, imageBytes, imageSha256);
        assertFalse(outsider.committed());
        assertEquals(ProtocolErrorCode.NOT_FOUND, outsider.errorCode());
        assertTrue(service.download(outsiderId, orderId).isEmpty());
        assertEquals(0, count("attachments"));

        updateStatus("ACCEPTED");
        AttachmentService.UploadOutcome wrongState = upload(
                runnerId, UUID.randomUUID(), orderId, imageBytes, imageSha256);
        assertFalse(wrongState.committed());
        assertEquals(ProtocolErrorCode.INVALID_TRANSITION, wrongState.errorCode());
        assertTrue(service.download(requesterId, UUID.randomUUID()).isEmpty());
        assertEquals(0, count("attachments"));
    }

    @Test
    void idempotencyOutcomeFailureRollsBackReceiptInsert() throws Exception {
        try (Connection connection = database.openConnection(); Statement statement = connection.createStatement()) {
            statement.execute("""
                    CREATE TRIGGER fail_receipt_operation BEFORE INSERT ON processed_operations
                    WHEN NEW.action = 'ATTACHMENT_UPLOAD'
                    BEGIN SELECT RAISE(ABORT, 'injected operation failure'); END
                    """);
        }
        assertThrows(SQLException.class,
                () -> upload(runnerId, UUID.randomUUID(), orderId, imageBytes, imageSha256));
        assertEquals(0, count("attachments"));
        assertEquals(0, countOperations());
    }

    @Test
    void uploadRejectsMismatchBetweenActionPayloadAndBinaryFrameMetadata() throws Exception {
        JsonObject payload = payload(orderId, imageBytes.length, "image/png", imageSha256);
        payload.addProperty("size", imageBytes.length + 1L);
        assertThrows(AttachmentService.AttachmentFailure.class,
                () -> service.upload(runnerId, UUID.randomUUID(), GSON.toJson(payload).getBytes(StandardCharsets.UTF_8),
                        orderId, "image/png", imageSha256, imageBytes));
        assertEquals(0, count("attachments"));
    }

    private AttachmentService.UploadOutcome upload(
            UUID actor, UUID operationId, UUID targetOrderId, byte[] bytes, String digest) throws Exception {
        JsonObject payload = payload(targetOrderId, bytes.length, "image/png", digest);
        return service.upload(actor, operationId, GSON.toJson(payload).getBytes(StandardCharsets.UTF_8),
                targetOrderId, "image/png", digest, bytes);
    }

    private static JsonObject payload(UUID order, int size, String mime, String digest) {
        JsonObject payload = new JsonObject();
        payload.addProperty("orderId", order.toString());
        payload.addProperty("size", size);
        payload.addProperty("contentType", mime);
        payload.addProperty("sha256", digest);
        return payload;
    }

    private void insertOrder(String status) throws SQLException {
        long now = System.currentTimeMillis();
        writes.write(connection -> {
            try (PreparedStatement statement = connection.prepareStatement("""
                    INSERT INTO orders(id, public_code, requester_id, runner_id, title, details, purchase_location,
                        private_delivery_address, notes, budget_minor, fee_minor, status, deadline_ms,
                        version, created_at_ms, updated_at_ms, accepted_at_ms)
                    VALUES (?, ?, ?, ?, 'Test titipan', '', 'Kantin', 'Alamat sintetis', '', 100000, 5000,
                        ?, ?, 2, ?, ?, ?)
                    """)) {
                statement.setString(1, orderId.toString());
                statement.setString(2, "NY-" + orderId.toString().replace("-", "").substring(0, 26));
                statement.setString(3, requesterId.toString());
                statement.setString(4, runnerId.toString());
                statement.setString(5, status);
                statement.setLong(6, now + 60_000);
                statement.setLong(7, now - 1_000);
                statement.setLong(8, now - 1_000);
                statement.setLong(9, now - 1_000);
                statement.executeUpdate();
            }
            return null;
        });
    }

    private void updateStatus(String status) throws SQLException {
        writes.write(connection -> {
            try (PreparedStatement statement = connection.prepareStatement(
                    "UPDATE orders SET status = ?, version = version + 1 WHERE id = ?")) {
                statement.setString(1, status);
                statement.setString(2, orderId.toString());
                statement.executeUpdate();
            }
            return null;
        });
    }

    private long count(String table) throws SQLException {
        try (Connection connection = database.openConnection();
                Statement statement = connection.createStatement();
                ResultSet result = statement.executeQuery("SELECT COUNT(*) FROM " + table)) {
            result.next();
            return result.getLong(1);
        }
    }

    private long countOperations() throws SQLException {
        try (Connection connection = database.openConnection();
                PreparedStatement statement = connection.prepareStatement(
                        "SELECT COUNT(*) FROM processed_operations WHERE action = 'ATTACHMENT_UPLOAD'");
                ResultSet result = statement.executeQuery()) {
            result.next();
            return result.getLong(1);
        }
    }

    private static byte[] png(int width, int height) throws Exception {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        image.setRGB(width / 2, height / 2, Color.CYAN.getRGB());
        ByteArrayOutputStream output = new ByteArrayOutputStream();
        ImageIO.write(image, "png", output);
        return output.toByteArray();
    }

    private static String sha256(byte[] content) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(content));
    }
}
