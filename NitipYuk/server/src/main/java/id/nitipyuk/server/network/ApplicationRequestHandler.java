package id.nitipyuk.server.network;

import com.google.gson.JsonObject;
import id.nitipyuk.server.auth.AuthenticationRequestHandler;
import id.nitipyuk.server.order.OrderRequestHandler;
import id.nitipyuk.shared.auth.AuthActions;
import id.nitipyuk.shared.order.OrderActions;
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
        ALL_ACTIONS = Set.copyOf(actions);
    }

    private final AuthenticationRequestHandler authentication;
    private final OrderRequestHandler orders;

    public ApplicationRequestHandler(
            AuthenticationRequestHandler authentication, OrderRequestHandler orders) {
        this.authentication = Objects.requireNonNull(authentication, "authentication");
        this.orders = Objects.requireNonNull(orders, "orders");
    }

    @Override
    public JsonObject handle(String sessionId, ProtocolEnvelope request) throws Exception {
        if (AuthActions.ALL.contains(request.action())) {
            return authentication.handle(sessionId, request);
        }
        if (OrderActions.ALL.contains(request.action())) {
            return orders.handle(sessionId, request);
        }
        throw new IllegalArgumentException("Action is not routed");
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
