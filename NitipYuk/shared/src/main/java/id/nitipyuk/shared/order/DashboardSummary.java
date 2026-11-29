package id.nitipyuk.shared.order;

/** Server-counted dashboard totals read from one consistent order snapshot. */
public record DashboardSummary(long requestedActive, long helpedActive, long available) {
    public DashboardSummary {
        if (requestedActive < 0 || helpedActive < 0 || available < 0) {
            throw new IllegalArgumentException("Dashboard totals cannot be negative");
        }
    }
}
