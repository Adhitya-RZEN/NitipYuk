package id.nitipyuk.client.order;

import id.nitipyuk.client.auth.ServerEndpoint;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

/** Bounded unresolved-operation slots, one per account and server endpoint. */
public final class PendingMutationRegistry {
    public static final int MAX_PENDING_SCOPES = 32;

    private final Map<Scope, PendingOrderMutation> operations = new LinkedHashMap<>();

    public PendingOrderMutation get(UUID actorId, ServerEndpoint endpoint) {
        return operations.get(new Scope(actorId, endpoint));
    }

    public boolean remember(PendingOrderMutation operation) {
        Objects.requireNonNull(operation, "operation");
        Scope scope = new Scope(operation.actorId(), operation.serverEndpoint());
        if (operations.containsKey(scope) || operations.size() >= MAX_PENDING_SCOPES) {
            return false;
        }
        operations.put(scope, operation);
        return true;
    }

    /** Clears only the exact operation whose committed or rejected outcome was verified. */
    public boolean resolve(PendingOrderMutation operation) {
        Objects.requireNonNull(operation, "operation");
        Scope scope = new Scope(operation.actorId(), operation.serverEndpoint());
        PendingOrderMutation current = operations.get(scope);
        if (current == null || !current.operationId().equals(operation.operationId())) {
            return false;
        }
        operations.remove(scope);
        return true;
    }

    public boolean isCurrent(PendingOrderMutation operation) {
        if (operation == null) {
            return false;
        }
        PendingOrderMutation current = get(operation.actorId(), operation.serverEndpoint());
        return current != null && current.operationId().equals(operation.operationId());
    }

    public int size() {
        return operations.size();
    }

    private record Scope(UUID actorId, ServerEndpoint endpoint) {
        private Scope {
            Objects.requireNonNull(actorId, "actorId");
            Objects.requireNonNull(endpoint, "endpoint");
        }
    }
}
