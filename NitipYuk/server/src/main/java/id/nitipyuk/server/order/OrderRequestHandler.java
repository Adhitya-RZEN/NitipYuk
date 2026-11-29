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
import id.nitipyuk.shared.order.OrderActions;
import id.nitipyuk.shared.order.DashboardSummary;
import id.nitipyuk.shared.order.OrderHistoryEntry;
import id.nitipyuk.shared.order.OrderListItem;
import id.nitipyuk.shared.order.OrderStatus;
import id.nitipyuk.shared.order.OrderSummary;
import id.nitipyuk.shared.protocol.ProtocolEnvelope;
import id.nitipyuk.shared.protocol.ProtocolErrorCode;
import java.nio.charset.StandardCharsets;
import java.sql.SQLException;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.function.BiConsumer;

/** V1 TCP endpoint for the WP-05 order-management surface. */
public final class OrderRequestHandler implements TcpRequestHandler {
    private static final Gson GSON = new GsonBuilder().disableHtmlEscaping().create();
    private static final int MAX_PAGE = 20_000;
    private static final int MAX_PAGE_SIZE = 10;
    private static final Set<String> RUNNER_TARGETS = Set.of("PURCHASING", "DELIVERING", "DELIVERED");
    private static final Set<String> DRAFT_FIELDS = Set.of(
            "title", "details", "purchaseLocation", "privateDeliveryAddress", "notes",
            "budgetMinor", "feeMinor", "deadlineMs");
    private static final Set<String> UPDATE_FIELDS;

    static {
        Set<String> fields = new HashSet<>(DRAFT_FIELDS);
        fields.add("orderId");
        fields.add("expectedVersion");
        UPDATE_FIELDS = Set.copyOf(fields);
    }

    private final OrderService orders;
    private final SessionRegistry sessions;
    private final BiConsumer<UUID, JsonObject> committedMutation;

    public OrderRequestHandler(OrderService orders, SessionRegistry sessions) {
        this(orders, sessions, (actorId, result) -> { });
    }

    public OrderRequestHandler(
            OrderService orders, SessionRegistry sessions, BiConsumer<UUID, JsonObject> committedMutation) {
        this.orders = Objects.requireNonNull(orders, "orders");
        this.sessions = Objects.requireNonNull(sessions, "sessions");
        this.committedMutation = Objects.requireNonNull(committedMutation, "committedMutation");
    }

    @Override
    public JsonObject handle(String sessionId, ProtocolEnvelope request) throws Exception {
        UUID connectionId = UUID.fromString(sessionId);
        UUID actorId = sessions.find(connectionId).map(Session::actorId).orElseThrow(OrderRequestHandler::authRequired);
        JsonObject payload = request.payload();
        try {
            return switch (request.action()) {
                case OrderActions.ORDER_LIST -> list(request, payload);
                case OrderActions.MY_ORDERS -> myOrders(actorId, request, payload);
                case OrderActions.DASHBOARD_SUMMARY -> dashboardSummary(actorId, request, payload);
                case OrderActions.ORDER_GET -> get(actorId, request, payload);
                case OrderActions.ORDER_HISTORY -> history(actorId, request, payload);
                case OrderActions.OPERATION_STATUS -> operationStatus(actorId, request, payload);
                case OrderActions.ORDER_CREATE -> create(actorId, request, payload);
                case OrderActions.ORDER_UPDATE -> update(actorId, request, payload);
                case OrderActions.ORDER_ACCEPT -> accept(actorId, request, payload);
                case OrderActions.ORDER_CANCEL -> cancel(actorId, request, payload);
                case OrderActions.ORDER_TRANSITION -> transition(actorId, request, payload);
                case OrderActions.ORDER_CONFIRM -> confirm(actorId, request, payload);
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

    private JsonObject list(ProtocolEnvelope request, JsonObject payload) throws Exception {
        requireRead(request);
        requireOptionalFields(payload, Set.of("page", "pageSize"), Set.of("query"));
        String query = payload.has("query") ? text(payload, "query", 120, false) : "";
        OrderService.Page<OrderListItem> page = orders.list(page(payload, "page"), pageSize(payload), query);
        JsonObject response = pageResponse("orders", page);
        return response;
    }

    private JsonObject myOrders(UUID actorId, ProtocolEnvelope request, JsonObject payload) throws Exception {
        requireRead(request);
        requireFields(payload, Set.of("page", "pageSize", "scope", "statusGroup"));
        String scope = text(payload, "scope", 16, true);
        String statusGroup = text(payload, "statusGroup", 16, true);
        OrderService.Page<OrderListItem> page = orders.myOrders(
                actorId, scope, statusGroup, page(payload, "page"), pageSize(payload));
        return pageResponse("orders", page);
    }

    private JsonObject dashboardSummary(UUID actorId, ProtocolEnvelope request, JsonObject payload) throws Exception {
        requireRead(request);
        requireFields(payload, Set.of());
        DashboardSummary summary = orders.dashboardSummary(actorId);
        return GSON.toJsonTree(summary).getAsJsonObject();
    }

    private JsonObject get(UUID actorId, ProtocolEnvelope request, JsonObject payload) throws Exception {
        requireRead(request);
        requireFields(payload, Set.of("orderId"));
        UUID orderId = uuid(payload, "orderId");
        OrderSummary order = orders.get(actorId, orderId).orElseThrow(OrderRequestHandler::notFound);
        JsonObject response = new JsonObject();
        response.add("order", GSON.toJsonTree(order).getAsJsonObject());
        return response;
    }

    private JsonObject history(UUID actorId, ProtocolEnvelope request, JsonObject payload) throws Exception {
        requireRead(request);
        requireFields(payload, Set.of("orderId", "page", "pageSize"));
        UUID orderId = uuid(payload, "orderId");
        OrderService.Page<OrderHistoryEntry> page = orders.history(
                actorId, orderId, page(payload, "page"), pageSize(payload)).orElseThrow(OrderRequestHandler::notFound);
        return pageResponse("entries", page);
    }

    private JsonObject operationStatus(UUID actorId, ProtocolEnvelope request, JsonObject payload) throws Exception {
        requireRead(request);
        requireFields(payload, Set.of("operationId"));
        UUID operationId = uuid(payload, "operationId");
        JsonObject stored = orders.operationStatus(actorId, operationId).orElse(null);
        JsonObject response = new JsonObject();
        if (stored == null) {
            response.addProperty("state", "NOT_FOUND");
            response.addProperty("conclusive", false);
        } else {
            response.addProperty("state", stored.get("state").getAsString());
            if (stored.has("result")) {
                response.add("result", stored.getAsJsonObject("result"));
            }
            if (stored.has("errorCode")) {
                response.add("errorCode", stored.get("errorCode"));
            }
        }
        return response;
    }

    private JsonObject create(UUID actorId, ProtocolEnvelope request, JsonObject payload) throws Exception {
        requireMutation(request);
        requireFields(payload, DRAFT_FIELDS);
        OrderService.Draft draft = draft(payload);
        return response(actorId, orders.create(actorId, operationId(request), bytes(payload), draft));
    }

    private JsonObject update(UUID actorId, ProtocolEnvelope request, JsonObject payload) throws Exception {
        requireMutation(request);
        requireFields(payload, UPDATE_FIELDS);
        UUID orderId = uuid(payload, "orderId");
        long version = version(payload, "expectedVersion");
        return response(actorId,
                orders.update(actorId, operationId(request), bytes(payload), orderId, version, draft(payload)));
    }

    private JsonObject accept(UUID actorId, ProtocolEnvelope request, JsonObject payload) throws Exception {
        requireMutation(request);
        requireFields(payload, Set.of("orderId", "expectedVersion"));
        return response(actorId, orders.accept(actorId, operationId(request), bytes(payload), uuid(payload, "orderId"),
                version(payload, "expectedVersion")));
    }

    private JsonObject cancel(UUID actorId, ProtocolEnvelope request, JsonObject payload) throws Exception {
        requireMutation(request);
        requireOptionalFields(payload, Set.of("orderId", "expectedVersion"), Set.of("reason", "purchaseFailed"));
        String reason = payload.has("reason") ? text(payload, "reason", 512, true) : null;
        Boolean purchaseFailed = null;
        if (payload.has("purchaseFailed")) {
            JsonElement value = payload.get("purchaseFailed");
            if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isBoolean()
                    || !value.getAsBoolean()) {
                throw invalidRequest();
            }
            purchaseFailed = Boolean.TRUE;
        }
        return response(actorId, orders.cancel(actorId, operationId(request), bytes(payload), uuid(payload, "orderId"),
                version(payload, "expectedVersion"), reason, purchaseFailed));
    }

    private JsonObject transition(UUID actorId, ProtocolEnvelope request, JsonObject payload) throws Exception {
        requireMutation(request);
        requireOptionalFields(payload, Set.of("orderId", "expectedVersion", "targetStatus"),
                Set.of("actualCostMinor"));
        String targetText = text(payload, "targetStatus", 16, true);
        if (!RUNNER_TARGETS.contains(targetText)) {
            throw invalidRequest();
        }
        OrderStatus target = OrderStatus.valueOf(targetText);
        Long actualCostMinor = payload.has("actualCostMinor")
                ? integer(payload, "actualCostMinor") : null;
        return response(actorId, orders.transition(actorId, operationId(request), bytes(payload), uuid(payload, "orderId"),
                version(payload, "expectedVersion"), target, actualCostMinor));
    }

    private JsonObject confirm(UUID actorId, ProtocolEnvelope request, JsonObject payload) throws Exception {
        requireMutation(request);
        requireFields(payload, Set.of("orderId", "expectedVersion"));
        return response(actorId, orders.confirm(actorId, operationId(request), bytes(payload), uuid(payload, "orderId"),
                version(payload, "expectedVersion")));
    }

    private JsonObject response(UUID actorId, OrderService.MutationOutcome outcome) throws TcpRequestException {
        if (outcome.committed()) {
            JsonObject result = outcome.result();
            if (!outcome.replayed()) {
                try {
                    committedMutation.accept(actorId, result.deepCopy());
                } catch (RuntimeException ignored) {
                    // A committed operation is not rolled back by best-effort realtime delivery.
                }
            }
            return result;
        }
        throw error(outcome.errorCode());
    }

    private static JsonObject pageResponse(String collection, OrderService.Page<?> page) {
        JsonObject response = new JsonObject();
        response.add(collection, GSON.toJsonTree(page.items()).getAsJsonArray());
        response.addProperty("page", page.page());
        response.addProperty("pageSize", page.pageSize());
        response.addProperty("totalItems", page.totalItems());
        response.addProperty("hasMore", page.hasMore());
        return response;
    }

    private static OrderService.Draft draft(JsonObject payload) throws TcpRequestException {
        long budget = integer(payload, "budgetMinor");
        long fee = integer(payload, "feeMinor");
        if (budget <= 0 || fee < 0) {
            throw invalidRequest();
        }
        try {
            Math.addExact(budget, fee);
        } catch (ArithmeticException exception) {
            throw new TcpRequestException(ProtocolErrorCode.BUDGET_EXCEEDED,
                    "Anggaran dan jasa melebihi batas nilai yang didukung.");
        }
        return new OrderService.Draft(
                text(payload, "title", 120, true),
                text(payload, "details", 2_000, false),
                text(payload, "purchaseLocation", 160, true),
                text(payload, "privateDeliveryAddress", 500, true),
                text(payload, "notes", 1_000, false), budget, fee, integer(payload, "deadlineMs"));
    }

    private static JsonObject bytesPayloadCopy(JsonObject payload) {
        return payload.deepCopy();
    }

    private static byte[] bytes(JsonObject payload) {
        return GSON.toJson(bytesPayloadCopy(payload)).getBytes(StandardCharsets.UTF_8);
    }

    private static void requireRead(ProtocolEnvelope request) throws TcpRequestException {
        if (request.operationId() != null) {
            throw invalidRequest();
        }
    }

    private static void requireMutation(ProtocolEnvelope request) throws TcpRequestException {
        if (request.operationId() == null) {
            throw invalidRequest();
        }
    }

    private static UUID operationId(ProtocolEnvelope request) {
        return UUID.fromString(request.operationId());
    }

    private static void requireFields(JsonObject payload, Set<String> expected) throws TcpRequestException {
        if (!payload.keySet().equals(expected)) {
            throw invalidRequest();
        }
    }

    private static void requireOptionalFields(JsonObject payload, Set<String> required, Set<String> optional)
            throws TcpRequestException {
        if (!payload.keySet().containsAll(required)
                || payload.keySet().stream().anyMatch(key -> !required.contains(key) && !optional.contains(key))) {
            throw invalidRequest();
        }
    }

    private static String text(JsonObject payload, String key, int maxCodePoints, boolean required)
            throws TcpRequestException {
        JsonElement element = payload.get(key);
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            throw invalidRequest();
        }
        String raw = element.getAsString();
        if (raw.codePoints().anyMatch(point -> point == 0 || point >= Character.MIN_SURROGATE
                && point <= Character.MAX_SURROGATE)) {
            throw invalidRequest();
        }
        String value = raw.strip();
        int length = value.codePointCount(0, value.length());
        if (length > maxCodePoints || required && value.isBlank()) {
            throw invalidRequest();
        }
        return value;
    }

    private static UUID uuid(JsonObject payload, String key) throws TcpRequestException {
        JsonElement element = payload.get(key);
        if (element == null || !element.isJsonPrimitive() || !element.getAsJsonPrimitive().isString()) {
            throw invalidRequest();
        }
        String value = element.getAsString();
        try {
            UUID id = UUID.fromString(value);
            if (!id.toString().equals(value)) {
                throw new IllegalArgumentException("UUID must be canonical");
            }
            return id;
        } catch (IllegalArgumentException exception) {
            throw invalidRequest();
        }
    }

    private static int page(JsonObject payload, String key) throws TcpRequestException {
        long value = integer(payload, key);
        if (value < 0 || value > MAX_PAGE) {
            throw invalidRequest();
        }
        return Math.toIntExact(value);
    }

    private static int pageSize(JsonObject payload) throws TcpRequestException {
        long value = integer(payload, "pageSize");
        if (value < 1 || value > MAX_PAGE_SIZE) {
            throw invalidRequest();
        }
        return Math.toIntExact(value);
    }

    private static long version(JsonObject payload, String key) throws TcpRequestException {
        long value = integer(payload, key);
        if (value < 1) {
            throw invalidRequest();
        }
        return value;
    }

    private static long integer(JsonObject payload, String key) throws TcpRequestException {
        JsonElement value = payload.get(key);
        if (value == null || !value.isJsonPrimitive() || !value.getAsJsonPrimitive().isNumber()) {
            throw invalidRequest();
        }
        String raw = value.getAsString();
        if (!raw.matches("-?(0|[1-9][0-9]*)")) {
            throw invalidRequest();
        }
        try {
            return Long.parseLong(raw);
        } catch (NumberFormatException exception) {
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

    private static TcpRequestException invalidRequest() {
        return new TcpRequestException(ProtocolErrorCode.INVALID_REQUEST, "Periksa kembali informasi titipan.");
    }

    private static TcpRequestException notFound() {
        return new TcpRequestException(ProtocolErrorCode.NOT_FOUND, "Titipan tidak ditemukan.");
    }

    private static TcpRequestException error(ProtocolErrorCode code) {
        return switch (code) {
            case AUTH_REQUIRED -> authRequired();
            case INVALID_REQUEST -> invalidRequest();
            case FORBIDDEN -> new TcpRequestException(code, "Anda tidak memiliki akses untuk tindakan ini.");
            case NOT_FOUND -> notFound();
            case ORDER_NOT_AVAILABLE -> new TcpRequestException(code, "Titipan tidak tersedia.");
            case VERSION_CONFLICT -> new TcpRequestException(code, "Titipan berubah. Muat ulang sebelum mencoba lagi.");
            case INVALID_TRANSITION -> new TcpRequestException(code, "Tindakan ini tidak sesuai dengan status titipan.");
            case BUDGET_EXCEEDED -> new TcpRequestException(code, "Biaya melebihi anggaran titipan.");
            case OPERATION_ID_CONFLICT -> new TcpRequestException(code, "ID operasi sudah digunakan untuk permintaan lain.");
            case SERVER_BUSY -> new TcpRequestException(code, "Server sedang sibuk. Coba lagi sebentar.");
            default -> new TcpRequestException(ProtocolErrorCode.INTERNAL_ERROR, "Permintaan tidak dapat diproses.");
        };
    }
}
