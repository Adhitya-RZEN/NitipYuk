package id.nitipyuk.server.network;

import id.nitipyuk.shared.protocol.ProtocolError;
import id.nitipyuk.shared.protocol.ProtocolErrorCode;

/** Expected request rejection with an explicitly user-safe error. */
public final class TcpRequestException extends Exception {
    private final ProtocolError error;

    public TcpRequestException(ProtocolErrorCode code, String safeMessage) {
        super(safeMessage);
        error = new ProtocolError(code, safeMessage);
    }

    public ProtocolError error() {
        return error;
    }
}
