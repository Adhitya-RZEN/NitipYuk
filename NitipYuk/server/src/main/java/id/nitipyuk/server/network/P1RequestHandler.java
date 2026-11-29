package id.nitipyuk.server.network;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import id.nitipyuk.server.attachment.AttachmentService;
import id.nitipyuk.server.messaging.MessagingService;
import id.nitipyuk.server.order.BudgetRequestHandler;
import id.nitipyuk.server.persistence.IdempotencyConflictException;
import id.nitipyuk.server.security.Session;
import id.nitipyuk.server.security.SessionRegistry;
import id.nitipyuk.shared.protocol.P1Actions;
import id.nitipyuk.shared.protocol.ProtocolEnvelope;
import id.nitipyuk.shared.protocol.ProtocolErrorCode;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;

/** Authenticated V1 routing for chat, notifications, receipts, and budget handlers. */
public final class P1RequestHandler implements TcpRequestHandler {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final int MAX_PAGE = 20_000;
    private static final int MAX_RECEIPT_BYTES = 5 * 1024 * 1024;

    private final MessagingService messages;
    private final AttachmentService attachments;
    private final BudgetRequestHandler budgets;
    private final SessionRegistry sessions;
    private final SessionEventPublisher events;

    public P1RequestHandler(MessagingService messages, AttachmentService attachments,
            BudgetRequestHandler budgets, SessionRegistry sessions, SessionEventPublisher events) {
        this.messages = Objects.requireNonNull(messages, "messages");
        this.attachments = Objects.requireNonNull(attachments, "attachments");
        this.budgets = Objects.requireNonNull(budgets, "budgets");
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.events = Objects.requireNonNull(events, "events");
    }

    @Override
    public JsonObject handle(String sessionId, ProtocolEnvelope request) throws Exception {
        TcpRequestResult result = handleFrame(sessionId, request, null);
        if (result.binaryContent() != null) {
            throw invalidRequest();
        }
        return result.payload();
    }

    @Override
    public TcpRequestResult handleFrame(String sessionId, ProtocolEnvelope request, byte[] binaryContent)
            throws Exception {
        UUID connectionId = uuid(sessionId);
        UUID actorId = sessions.find(connectionId).map(Session::actorId).orElseThrow(P1RequestHandler::authRequired);
        try {
            return switch (request.action()) {
                case P1Actions.MESSAGE_SEND -> json(sendMessage(connectionId, actorId, request));
                case P1Actions.MESSAGE_LIST -> json(listMessages(actorId, request));
                case P1Actions.NOTIFICATION_LIST -> json(listNotifications(actorId, request));
                case P1Actions.NOTIFICATION_MARK_READ -> json(markNotificationRead(actorId, request, binaryContent));
                case P1Actions.ATTACHMENT_UPLOAD -> upload(connectionId, actorId, request, binaryContent);
                case P1Actions.ATTACHMENT_DOWNLOAD -> download(actorId, request);
                case P1Actions.BUDGET_GET, P1Actions.BUDGET_PROPOSE, P1Actions.BUDGET_DECIDE -> {
                    if (binaryContent != null) {
                        throw invalidRequest();
                    }
                    yield json(budgets.handle(sessionId, request));
                }
                default -> throw invalidRequest();
            };
        } catch (MessagingService.MessagingException exception) {
            throw error(exception.code());
        } catch (AttachmentService.AttachmentFailure exception) {
            throw error(exception.code());
        } catch (IdempotencyConflictException exception) {
            throw new TcpRequestException(ProtocolErrorCode.OPERATION_ID_CONFLICT,
                    "ID operasi sudah digunakan untuk permintaan lain.");
        } catch (IllegalArgumentException exception) {
            throw invalidRequest();
        } catch (SQLException exception) {
            if (isDatabaseBusy(exception)) {
                throw new TcpRequestException(ProtocolErrorCode.SERVER_BUSY,
                        "Server sedang sibuk. Coba lagi dengan ID operasi yang sama.");
            }
            throw exception;
        }
    }

    private JsonObject sendMessage(UUID connectionId, UUID actorId, ProtocolEnvelope request) throws Exception {
        requireMutation(request);
        JsonObject payload = request.payload();
        requireFields(payload, Set.of("orderId", "text"));
        UUID orderId = uuid(payload, "orderId");
        String text = string(payload, "text", 2_000);
        MessagingService.SendOutcome outcome = messages.send(
                actorId, uuid(request.operationId()), canonical(payload), orderId, text);
        if (outcome.errorCode() != null) {
            throw error(outcome.errorCode());
        }
        JsonObject message = outcome.message();
        if (outcome.createdNow()) {
            events.publishMessage(message, connectionId);
        }
        JsonObject response = new JsonObject();
        response.add("message", message);
        return response;
    }

    private JsonObject listMessages(UUID actorId, ProtocolEnvelope request) throws Exception {
        requireRead(request);
        JsonObject payload = request.payload();
        requireFields(payload, Set.of("orderId", "page", "pageSize"));
        return messages.listMessages(actorId, uuid(payload, "orderId"), page(payload),
                pageSize(payload, 4)).payload();
    }

    private JsonObject listNotifications(UUID actorId, ProtocolEnvelope request) throws Exception {
        requireRead(request);
        JsonObject payload = request.payload();
        requireFields(payload, Set.of("page", "pageSize"));
        return messages.listNotifications(actorId, page(payload), pageSize(payload, 10)).payload();
    }

    private JsonObject markNotificationRead(UUID actorId, ProtocolEnvelope request, byte[] binaryContent)
            throws Exception {
        if (request.operationId() != null || binaryContent != null) {
            throw invalidRequest();
        }
        JsonObject payload = request.payload();
        requireFields(payload, Set.of("notificationId"));
        messages.markNotificationRead(actorId, string(payload, "notificationId", 45));
        JsonObject result = new JsonObject();
        result.addProperty("read", true);
        return result;
    }

    private TcpRequestResult upload(UUID connectionId, UUID actorId, ProtocolEnvelope request, byte[] content)
            throws Exception {
        requireMutation(request);
        if (content == null) {
            throw invalidRequest();
        }
        JsonObject payload = request.payload();
        requireFields(payload, Set.of("orderId", "size", "contentType", "sha256"));
        long declaredSize = integer(payload, "size");
        if (declaredSize < 1 || declaredSize > MAX_RECEIPT_BYTES || declaredSize != content.length) {
            throw invalidRequest();
        }
        String contentType = string(payload, "contentType", 16);
        String sha256 = string(payload, "sha256", 64);
        UUID orderId = uuid(payload, "orderId");
        AttachmentService.UploadOutcome outcome = attachments.upload(actorId, uuid(request.operationId()),
                canonical(payload), orderId, contentType, sha256, content);
        if (!outcome.committed()) {
            throw error(outcome.errorCode());
        }
        AttachmentService.Metadata metadata = outcome.result();
        JsonObject response = attachmentMetadata(metadata);
        if (!outcome.replayed()) {
            events.publishAttachment(response, connectionId);
        }
        return TcpRequestResult.json(response);
    }

    private TcpRequestResult download(UUID actorId, ProtocolEnvelope request) throws Exception {
        requireRead(request);
        JsonObject payload = request.payload();
        requireFields(payload, Set.of("orderId"));
        UUID orderId = uuid(payload, "orderId");
        Optional<AttachmentService.Download> result = attachments.download(actorId, orderId);
        AttachmentService.Download download = result.orElseThrow(P1RequestHandler::notFound);
        JsonObject metadata = new JsonObject();
        metadata.addProperty("attachmentId", download.attachmentId().toString());
        metadata.addProperty("orderId", download.orderId().toString());
        metadata.addProperty("contentType", download.contentType());
        metadata.addProperty("size", download.sizeBytes());
        metadata.addProperty("sha256", download.sha256());
        return TcpRequestResult.binary(metadata, download.content());
    }

    private static JsonObject attachmentMetadata(AttachmentService.Metadata metadata) {
        JsonObject response = new JsonObject();
        response.addProperty("attachmentId", metadata.attachmentId().toString());
        response.addProperty("orderId", metadata.orderId().toString());
        response.addProperty("contentType", metadata.contentType());
        response.addProperty("size", metadata.sizeBytes());
        response.addProperty("sha256", metadata.sha256());
        return response;
    }

    private static byte[] canonical(JsonObject payload) {
        return GSON.toJson(payload.deepCopy()).getBytes(StandardCharsets.UTF_8);
    }

    private static TcpRequestResult json(JsonObject payload) {
        return TcpRequestResult.json(payload);
    }

    private static void requireMutation(ProtocolEnvelope request) throws TcpRequestException {
        if (request.operationId() == null) {
            throw invalidRequest();
        }
    }

    private static void requireRead(ProtocolEnvelope request) throws TcpRequestException {
        if (request.operationId() != null) {
            throw invalidRequest();
        }
    }

    private static void requireFields(JsonObject payload, Set<String> fields) throws TcpRequestException {
        if (!payload.keySet().equals(fields)) {
            throw invalidRequest();
        }
    }

    private static int page(JsonObject payload) throws TcpRequestException {
        long value = integer(payload, "page");
        if (value < 0 || value > MAX_PAGE) {
            throw invalidRequest();
        }
        return Math.toIntExact(value);
    }

    private static int pageSize(JsonObject payload, int max) throws TcpRequestException {
        long value = integer(payload, "pageSize");
        if (value < 1 || value > max) {
            throw invalidRequest();
        }
        return Math.toIntExact(value);
    }

    private static long integer(JsonObject payload, String key) throws TcpRequestException {
        JsonElement element = payload.get(key);
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isNumber()) {
            throw invalidRequest();
        }
        String text = element.getAsString();
        if (!text.matches("0|[1-9][0-9]*")) {
            throw invalidRequest();
        }
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException exception) {
            throw invalidRequest();
        }
    }

    private static String string(JsonObject payload, String key, int maxCodePoints) throws TcpRequestException {
        JsonElement element = payload.get(key);
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            throw invalidRequest();
        }
        String text = element.getAsString();
        if (text.codePoints().anyMatch(point -> point == 0
                || point >= Character.MIN_SURROGATE && point <= Character.MAX_SURROGATE)
                || text.codePointCount(0, text.length()) > maxCodePoints) {
            throw invalidRequest();
        }
        return text;
    }

    private static UUID uuid(JsonObject payload, String key) throws TcpRequestException {
        return uuid(string(payload, key, 36));
    }

    private static UUID uuid(String raw) throws TcpRequestException {
        try {
            UUID value = UUID.fromString(raw);
            if (!value.toString().equals(raw)) {
                throw invalidRequest();
            }
            return value;
        } catch (IllegalArgumentException exception) {
            throw invalidRequest();
        }
    }

    private static boolean isDatabaseBusy(SQLException exception) {
        for (Throwable current = exception; current != null; current = current.getCause()) {
            if (current instanceof SQLException sql
                    && (sql.getErrorCode() == 5 || sql.getErrorCode() == 6
                        || String.valueOf(sql.getMessage()).contains("SQLITE_BUSY")
                        || String.valueOf(sql.getMessage()).contains("SQLITE_LOCKED"))) {
                return true;
            }
        }
        return false;
    }

    private static TcpRequestException authRequired() {
        return new TcpRequestException(ProtocolErrorCode.AUTH_REQUIRED, "Masuk untuk melanjutkan.");
    }

    private static TcpRequestException notFound() {
        return error(ProtocolErrorCode.NOT_FOUND);
    }

    private static TcpRequestException invalidRequest() {
        return error(ProtocolErrorCode.INVALID_REQUEST);
    }

    private static TcpRequestException error(ProtocolErrorCode code) {
        String message = switch (code) {
            case AUTH_REQUIRED -> "Masuk untuk melanjutkan.";
            case FORBIDDEN -> "Anda tidak memiliki akses untuk tindakan ini.";
            case NOT_FOUND -> "Titipan atau bukti belanja tidak ditemukan.";
            case ORDER_NOT_AVAILABLE -> "Titipan tidak tersedia.";
            case VERSION_CONFLICT -> "Titipan berubah. Muat ulang sebelum mencoba lagi.";
            case INVALID_TRANSITION -> "Tindakan ini tidak sesuai dengan status titipan.";
            case BUDGET_EXCEEDED -> "Biaya melebihi batas titipan.";
            case OPERATION_ID_CONFLICT -> "ID operasi sudah digunakan untuk permintaan lain.";
            case SERVER_BUSY -> "Server sedang sibuk. Coba lagi sebentar.";
            case INVALID_REQUEST -> "Periksa kembali informasi permintaan.";
            default -> "Permintaan tidak dapat diproses.";
        };
        return new TcpRequestException(code, message);
    }
}
