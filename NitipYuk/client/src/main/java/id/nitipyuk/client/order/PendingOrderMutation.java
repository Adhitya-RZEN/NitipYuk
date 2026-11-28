package id.nitipyuk.client.order;

import com.google.gson.JsonObject;
import id.nitipyuk.client.auth.ServerEndpoint;
import java.util.Objects;
import java.util.UUID;

/** In-memory exact retry tuple. Keep its operation ID and payload until outcome is known. */
public record PendingOrderMutation(
        UUID actorId, ServerEndpoint serverEndpoint, String action, UUID operationId, JsonObject payload,
        UUID draftId, long draftRevision) {
    public PendingOrderMutation(
            UUID actorId, ServerEndpoint serverEndpoint, String action, UUID operationId, JsonObject payload) {
        this(actorId, serverEndpoint, action, operationId, payload, null, -1);
    }

    public PendingOrderMutation {
        Objects.requireNonNull(actorId, "actorId");
        Objects.requireNonNull(serverEndpoint, "serverEndpoint");
        Objects.requireNonNull(action, "action");
        Objects.requireNonNull(operationId, "operationId");
        Objects.requireNonNull(payload, "payload");
        if (draftId == null && draftRevision != -1 || draftId != null && draftRevision < 0) {
            throw new IllegalArgumentException("Invalid associated draft version");
        }
        payload = payload.deepCopy();
    }

    public PendingOrderMutation withDraftSnapshot(UUID draftId, long revision) {
        return new PendingOrderMutation(actorId, serverEndpoint, action, operationId, payload, draftId, revision);
    }

    @Override
    public JsonObject payload() {
        return payload.deepCopy();
    }
}
