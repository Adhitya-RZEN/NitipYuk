package id.nitipyuk.server.network;

import com.google.gson.JsonObject;
import id.nitipyuk.shared.protocol.ProtocolEnvelope;

/** Server-side dispatch boundary for explicitly allowlisted, non-transport actions. */
@FunctionalInterface
public interface TcpRequestHandler {
    JsonObject handle(String sessionId, ProtocolEnvelope request) throws Exception;

    /** Called before the transport starts dispatching requests for this socket. */
    default void connectionOpened(String sessionId) { }

    /** Called when the socket starts closing, including during an in-flight request. */
    default void connectionClosed(String sessionId) { }
}
