package id.nitipyuk.server.network;

import com.google.gson.JsonObject;
import id.nitipyuk.server.auth.AuthenticationRequestHandler;
import id.nitipyuk.server.order.OrderRequestHandler;
import id.nitipyuk.shared.auth.AuthActions;
import id.nitipyuk.shared.order.OrderActions;
import id.nitipyuk.shared.protocol.P1Actions;
import id.nitipyuk.shared.protocol.ProtocolEnvelope;
import java.util.HashSet;
import java.util.Objects;
import java.util.Set;

/** Routes the approved V1 action groups while preserving one socket-bound auth lifecycle. */
public final class ApplicationRequestHandler implements TcpRequestHandler {
    public static final Set<String> ALL_ACTIONS;

    static {
        Set<String> actions = new HashSet<>(AuthActions.ALL);
        actions.addAll(OrderActions.ALL);
        actions.addAll(P1Actions.ALL);
        ALL_ACTIONS = Set.copyOf(actions);
    }

    private final AuthenticationRequestHandler authentication;
    private final OrderRequestHandler orders;
    private final P1RequestHandler p1;

    public ApplicationRequestHandler(
            AuthenticationRequestHandler authentication, OrderRequestHandler orders) {
        this(authentication, orders, null);
    }

    public ApplicationRequestHandler(
            AuthenticationRequestHandler authentication, OrderRequestHandler orders, P1RequestHandler p1) {
        this.authentication = Objects.requireNonNull(authentication, "authentication");
        this.orders = Objects.requireNonNull(orders, "orders");
        this.p1 = p1;
    }

    @Override
    public JsonObject handle(String sessionId, ProtocolEnvelope request) throws Exception {
        if (AuthActions.ALL.contains(request.action())) {
            return authentication.handle(sessionId, request);
        }
        if (OrderActions.ALL.contains(request.action())) {
            return orders.handle(sessionId, request);
        }
        if (P1Actions.ALL.contains(request.action()) && p1 != null) {
            return p1.handle(sessionId, request);
        }
        throw new IllegalArgumentException("Action is not routed");
    }

    @Override
    public TcpRequestResult handleFrame(String sessionId, ProtocolEnvelope request, byte[] binaryContent)
            throws Exception {
        if (P1Actions.ALL.contains(request.action()) && p1 != null) {
            return p1.handleFrame(sessionId, request, binaryContent);
        }
        return TcpRequestHandler.super.handleFrame(sessionId, request, binaryContent);
    }

    @Override
    public void connectionOpened(String sessionId) {
        authentication.connectionOpened(sessionId);
    }

    @Override
    public void connectionClosed(String sessionId) {
        authentication.connectionClosed(sessionId);
    }
}
