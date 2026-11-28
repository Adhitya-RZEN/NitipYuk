package id.nitipyuk.client.order;

import id.nitipyuk.shared.protocol.ProtocolErrorCode;

/** Result of actor-scoped operation recovery. NOT_FOUND remains explicitly inconclusive. */
public record OperationStatus(State state, MutationReceipt result, ProtocolErrorCode errorCode) {
    public enum State { COMMITTED, REJECTED, NOT_FOUND }

    public OperationStatus {
        if (state == null || state == State.COMMITTED && (result == null || errorCode != null)
                || state == State.REJECTED && (errorCode == null || result != null)
                || state == State.NOT_FOUND && (result != null || errorCode != null)) {
            throw new IllegalArgumentException("Invalid operation status response");
        }
    }
}
