package id.nitipyuk.server.network;

import com.google.gson.JsonObject;
import id.nitipyuk.shared.protocol.ProtocolEnvelope;

/** Server-side dispatch boundary for explicitly allowlisted, non-transport actions. */
@FunctionalInterface
public interface TcpRequestHandler {
    JsonObject handle(String sessionId, ProtocolEnvelope request) throws Exception;

    /** Handles a JSON or binary request and returns either a JSON payload or bounded binary content. */
    default TcpRequestResult handleFrame(String sessionId, ProtocolEnvelope request, byte[] binaryContent)
            throws Exception {
        if (binaryContent != null) {
            throw new TcpRequestException(
                    id.nitipyuk.shared.protocol.ProtocolErrorCode.INVALID_REQUEST,
                    "This action does not accept a binary frame.");
        }
        return TcpRequestResult.json(handle(sessionId, request));
    }

    /** Called before the transport starts dispatching requests for this socket. */
    default void connectionOpened(String sessionId) { }

    /** Called when the socket starts closing, including during an in-flight request. */
    default void connectionClosed(String sessionId) { }
}
