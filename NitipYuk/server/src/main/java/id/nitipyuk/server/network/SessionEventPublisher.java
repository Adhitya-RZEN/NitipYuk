package id.nitipyuk.server.network;

import com.google.gson.JsonObject;
import id.nitipyuk.server.persistence.SqliteDatabase;
import id.nitipyuk.server.security.Session;
import id.nitipyuk.server.security.SessionRegistry;
import id.nitipyuk.shared.protocol.ProtocolEnvelope;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashSet;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import java.util.logging.Level;
import java.util.logging.Logger;

/** Post-commit, bounded event fan-out over the existing single-writer TCP sessions. */
public final class SessionEventPublisher {
    private static final Logger LOGGER = Logger.getLogger(SessionEventPublisher.class.getName());

    private final SqliteDatabase database;
    private final SessionRegistry sessions;
    private volatile TcpServer transport;

    public SessionEventPublisher(SqliteDatabase database, SessionRegistry sessions) {
        this.database = Objects.requireNonNull(database, "database");
        this.sessions = Objects.requireNonNull(sessions, "sessions");
    }

    public void attach(TcpServer server) {
        Objects.requireNonNull(server, "server");
        if (transport != null) {
            throw new IllegalStateException("An event transport is already attached");
        }
        transport = server;
        server.setEventSessionValidator(sessions::isCurrent);
    }

    /** Publishes only a public status hint to the order's participants, then a private-free catalog hint. */
    public void publishOrderChanged(UUID actorId, JsonObject committedResult) {
        publishOrderChanged(actorId, committedResult, true);
    }

    /** Publishes a budget-version hint to the order's participants without invalidating the open marketplace. */
    public void publishBudgetChanged(UUID actorId, JsonObject committedResult) {
        publishOrderChanged(actorId, committedResult, false);
    }

    private void publishOrderChanged(UUID actorId, JsonObject committedResult, boolean marketplaceChanged) {
        Objects.requireNonNull(actorId, "actorId");
        JsonObject result = Objects.requireNonNull(committedResult, "committedResult").deepCopy();
        try {
            UUID orderId = UUID.fromString(result.get("orderId").getAsString());
            Set<UUID> participants = participants(orderId);
            if (participants.isEmpty() || !participants.contains(actorId)) {
                return;
            }
            JsonObject publicState = new JsonObject();
            publicState.addProperty("orderId", orderId.toString());
            publicState.addProperty("occurredAtMs", System.currentTimeMillis());
            if (result.has("status")) {
                publicState.add("status", result.get("status").deepCopy());
            }
            if (result.has("version")) {
                publicState.add("version", result.get("version").deepCopy());
            } else if (result.has("orderVersion")) {
                publicState.add("version", result.get("orderVersion").deepCopy());
            }
            publishForActors("ORDER_CHANGED", publicState, participants, null);
            if (marketplaceChanged) {
                JsonObject catalogHint = new JsonObject();
                catalogHint.addProperty("occurredAtMs", System.currentTimeMillis());
                publishToAuthenticated("MARKETPLACE_CHANGED", catalogHint);
            }
        } catch (SQLException | RuntimeException ignored) {
            logFailure("order change");
        }
    }

    public void publishMessage(JsonObject message, UUID originatingConnection) {
        publishOrderScoped("MESSAGE_CREATED", message, originatingConnection);
    }

    public void publishAttachment(JsonObject attachment, UUID originatingConnection) {
        JsonObject source = Objects.requireNonNull(attachment, "attachment").deepCopy();
        JsonObject hint = new JsonObject();
        hint.add("orderId", source.get("orderId").deepCopy());
        hint.add("attachmentId", source.get("attachmentId").deepCopy());
        hint.addProperty("occurredAtMs", System.currentTimeMillis());
        publishOrderScoped("ATTACHMENT_AVAILABLE", hint, originatingConnection);
    }

    private void publishOrderScoped(String event, JsonObject payload, UUID originatingConnection) {
        try {
            JsonObject copy = Objects.requireNonNull(payload, "payload").deepCopy();
            UUID orderId = UUID.fromString(copy.get("orderId").getAsString());
            publishForActors(event, copy, participants(orderId), originatingConnection);
        } catch (SQLException | RuntimeException ignored) {
            logFailure(event);
        }
    }

    private Set<UUID> participants(UUID orderId) throws SQLException {
        try (Connection connection = database.openConnection();
                PreparedStatement statement = connection.prepareStatement(
                        "SELECT requester_id, runner_id FROM orders WHERE id = ?")) {
            statement.setString(1, orderId.toString());
            try (ResultSet row = statement.executeQuery()) {
                if (!row.next()) {
                    return Set.of();
                }
                Set<UUID> actors = new LinkedHashSet<>();
                actors.add(UUID.fromString(row.getString("requester_id")));
                String runner = row.getString("runner_id");
                if (runner != null) {
                    actors.add(UUID.fromString(runner));
                }
                return Set.copyOf(actors);
            }
        }
    }

    private void publishForActors(String event, JsonObject payload, Set<UUID> actorIds, UUID excludedConnection) {
        TcpServer server = transport;
        if (server == null) {
            return;
        }
        ProtocolEnvelope envelope = ProtocolEnvelope.event(event, payload);
        for (UUID actorId : actorIds) {
            for (Session session : sessions.sessionsForActor(actorId)) {
                if (!session.connectionId().equals(excludedConnection)) {
                    send(server, session, envelope);
                }
            }
        }
    }

    private void publishToAuthenticated(String event, JsonObject payload) {
        TcpServer server = transport;
        if (server == null) {
            return;
        }
        ProtocolEnvelope envelope = ProtocolEnvelope.event(event, payload);
        for (Session session : sessions.authenticatedSessions()) {
            send(server, session, envelope);
        }
    }

    private static void send(TcpServer server, Session session, ProtocolEnvelope event) {
        try {
            server.publishEvent(session.connectionId(), session.generation(), event);
        } catch (RuntimeException ignored) {
            // A committed request remains successful even if one recipient is gone or saturated.
            logFailure("recipient delivery");
        }
    }

    private static void logFailure(String classification) {
        LOGGER.log(Level.FINE, "Post-commit event fan-out skipped: {0}", classification);
    }
}
