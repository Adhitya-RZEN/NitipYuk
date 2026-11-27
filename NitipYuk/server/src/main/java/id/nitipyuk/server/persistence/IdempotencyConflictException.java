package id.nitipyuk.server.persistence;

/** Indicates that an actor reused an operation ID with a different action or payload. */
public final class IdempotencyConflictException extends IllegalStateException {
    private static final long serialVersionUID = 1L;

    public IdempotencyConflictException() {
        super("Operation ID was already used for a different request");
    }
}
