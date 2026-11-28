package id.nitipyuk.client.auth;

/** A view thread increments this generation whenever pending results lose authority. */
public final class SessionEpoch {
    private long value;

    public long advance() {
        return ++value;
    }

    public long current() {
        return value;
    }

    public boolean accepts(long submitted) {
        return submitted == value;
    }
}
