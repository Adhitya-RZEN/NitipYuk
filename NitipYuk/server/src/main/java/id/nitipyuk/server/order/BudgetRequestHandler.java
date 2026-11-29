package id.nitipyuk.server.order;

import com.google.gson.Gson;
import com.google.gson.GsonBuilder;
import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import id.nitipyuk.server.network.TcpRequestException;
import id.nitipyuk.server.network.TcpRequestHandler;
import id.nitipyuk.server.persistence.IdempotencyConflictException;
import id.nitipyuk.server.security.Session;
import id.nitipyuk.server.security.SessionRegistry;
import id.nitipyuk.shared.protocol.P1Actions;
import id.nitipyuk.shared.protocol.ProtocolEnvelope;
import id.nitipyuk.shared.protocol.ProtocolErrorCode;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Authenticated V1 endpoints for order-scoped budget proposals and decisions. */
public final class BudgetRequestHandler implements TcpRequestHandler {
    private static final Logger LOGGER = Logger.getLogger(BudgetRequestHandler.class.getName());
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final Set<String> PROPOSE_FIELDS = Set.of("orderId", "expectedVersion", "proposedBudgetMinor");
    private static final Set<String> DECIDE_FIELDS = Set.of(
            "orderId", "expectedVersion", "budgetRequestId", "expectedRequestVersion", "decision");

    private final BudgetService budgets;
    private final SessionRegistry sessions;
    private final BiConsumer<UUID, JsonObject> committedMutation;

    public BudgetRequestHandler(BudgetService budgets, SessionRegistry sessions) {
        this(budgets, sessions, (actor, result) -> { });
    }

    public BudgetRequestHandler(BudgetService budgets, SessionRegistry sessions,
            BiConsumer<UUID, JsonObject> committedMutation) {
        this.budgets = Objects.requireNonNull(budgets, "budgets");
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.committedMutation = Objects.requireNonNull(committedMutation, "committedMutation");
    }

    @Override
    public JsonObject handle(String sessionId, ProtocolEnvelope request) throws Exception {
        UUID connectionId = parseUuid(sessionId);
        UUID actorId = sessions.find(connectionId).map(Session::actorId)
                .orElseThrow(() -> new TcpRequestException(ProtocolErrorCode.AUTH_REQUIRED, "Masuk untuk melanjutkan."));
        try {
            return switch (request.action()) {
                case P1Actions.BUDGET_GET -> get(actorId, request);
                case P1Actions.BUDGET_PROPOSE -> propose(actorId, request);
                case P1Actions.BUDGET_DECIDE -> decide(actorId, request);
                default -> throw invalidRequest();
            };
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

    private JsonObject get(UUID actorId, ProtocolEnvelope request) throws Exception {
        requireRead(request);
        requireFields(request.payload(), Set.of("orderId"));
        JsonObject result = budgets.get(actorId, uuid(request.payload(), "orderId"));
        if (result == null) throw new TcpRequestException(ProtocolErrorCode.NOT_FOUND, "Titipan tidak ditemukan.");
        return result;
    }

    private JsonObject propose(UUID actorId, ProtocolEnvelope request) throws Exception {
        requireMutation(request);
        requireFields(request.payload(), PROPOSE_FIELDS);
        JsonObject payload = request.payload();
        BudgetService.MutationOutcome outcome = budgets.propose(actorId, operationId(request), canonical(payload),
                uuid(payload, "orderId"), positiveLong(payload, "expectedVersion"),
                positiveLong(payload, "proposedBudgetMinor"));
        publishCommitted(actorId, outcome);
        return response(outcome);
    }

    private JsonObject decide(UUID actorId, ProtocolEnvelope request) throws Exception {
        requireMutation(request);
        requireFields(request.payload(), DECIDE_FIELDS);
        JsonObject payload = request.payload();
        String rawDecision = text(payload, "decision", 8);
        BudgetService.Decision decision;
        try {
            decision = BudgetService.Decision.valueOf(rawDecision);
        } catch (IllegalArgumentException exception) {
            throw invalidRequest();
        }
        BudgetService.MutationOutcome outcome = budgets.decide(actorId, operationId(request), canonical(payload),
                uuid(payload, "orderId"), positiveLong(payload, "expectedVersion"),
                uuid(payload, "budgetRequestId"), positiveLong(payload, "expectedRequestVersion"), decision);
        publishCommitted(actorId, outcome);
        return response(outcome);
    }

    private void publishCommitted(UUID actorId, BudgetService.MutationOutcome outcome) {
        if (!outcome.committed() || outcome.replayed()) return;
        try {
            committedMutation.accept(actorId, outcome.result());
        } catch (RuntimeException failure) {
            LOGGER.log(Level.FINE, "Committed budget hint could not be published.");
        }
    }

    private static JsonObject response(BudgetService.MutationOutcome outcome) throws TcpRequestException {
        if (outcome.committed()) return outcome.result();
        ProtocolErrorCode code = outcome.errorCode();
        String message = switch (code) {
            case AUTH_REQUIRED -> "Masuk untuk melanjutkan.";
            case FORBIDDEN -> "Anda tidak memiliki akses untuk tindakan ini.";
            case NOT_FOUND -> "Titipan atau usulan anggaran tidak ditemukan.";
            case VERSION_CONFLICT -> "Anggaran berubah. Muat ulang sebelum mencoba lagi.";
            case INVALID_TRANSITION -> "Usulan anggaran tidak dapat diproses pada tahap ini.";
            case BUDGET_EXCEEDED -> "Usulan anggaran melebihi batas nilai yang didukung.";
            case SERVER_BUSY -> "Server sedang sibuk. Coba lagi sebentar.";
            default -> "Periksa kembali informasi anggaran.";
        };
        throw new TcpRequestException(code, message);
    }

    private static void requireRead(ProtocolEnvelope request) throws TcpRequestException {
        if (request.operationId() != null) throw invalidRequest();
    }

    private static void requireMutation(ProtocolEnvelope request) throws TcpRequestException {
        if (request.operationId() == null) throw invalidRequest();
    }

    private static void requireFields(JsonObject payload, Set<String> fields) throws TcpRequestException {
        if (!payload.keySet().equals(fields)) throw invalidRequest();
    }

    private static byte[] canonical(JsonObject payload) {
        return GSON.toJson(payload.deepCopy()).getBytes(StandardCharsets.UTF_8);
    }

    private static UUID operationId(ProtocolEnvelope request) throws TcpRequestException {
        return parseUuid(request.operationId());
    }

    private static UUID uuid(JsonObject payload, String key) throws TcpRequestException {
        return parseUuid(text(payload, key, 36));
    }

    private static UUID parseUuid(String raw) throws TcpRequestException {
        if (raw == null) throw invalidRequest();
        try {
            UUID value = UUID.fromString(raw);
            if (!value.toString().equals(raw)) throw invalidRequest();
            return value;
        } catch (IllegalArgumentException exception) {
            throw invalidRequest();
        }
    }

    private static String text(JsonObject payload, String key, int maximum) throws TcpRequestException {
        JsonElement value = payload.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isString()) {
            throw invalidRequest();
        }
        String text = value.getAsString();
        if (text.isBlank() || text.length() > maximum || text.codePoints().anyMatch(point -> point == 0)) {
            throw invalidRequest();
        }
        return text;
    }

    private static long positiveLong(JsonObject payload, String key) throws TcpRequestException {
        JsonElement value = payload.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw invalidRequest();
        }
        String text = value.getAsString();
        if (!text.matches("[1-9][0-9]*")) throw invalidRequest();
        try {
            return Long.parseLong(text);
        } catch (NumberFormatException exception) {
            throw invalidRequest();
        }
    }

    private static boolean isDatabaseBusy(SQLException exception) {
        for (Throwable current = exception; current != null; current = current.getCause()) {
            if (current instanceof SQLException sql
                    && (sql.getErrorCode() == 5 || sql.getErrorCode() == 6
                        || String.valueOf(sql.getMessage()).contains("SQLITE_BUSY")
                        || String.valueOf(sql.getMessage()).contains("SQLITE_LOCKED"))) return true;
        }
        return false;
    }

    private static TcpRequestException invalidRequest() {
        return new TcpRequestException(ProtocolErrorCode.INVALID_REQUEST, "Periksa kembali informasi anggaran.");
    }
}
