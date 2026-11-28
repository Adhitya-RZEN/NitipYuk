package id.nitipyuk.client.ui.preview;

/** Pure width calculations shared by the preview's adaptive card layouts. */
final class ResponsiveGridSizing {
    private ResponsiveGridSizing() { }

    static int columnsFor(double availableWidth, double minCardWidth, double gap, int maxColumns) {
        if (!Double.isFinite(availableWidth) || !Double.isFinite(minCardWidth) || !Double.isFinite(gap)
                || minCardWidth <= 0 || gap < 0 || maxColumns < 1) {
            throw new IllegalArgumentException("Grid dimensions must be finite and non-negative");
        }
        int fittingColumns = (int) Math.floor((Math.max(0, availableWidth) + gap) / (minCardWidth + gap));
        return Math.max(1, Math.min(maxColumns, fittingColumns));
    }

    static double cardWidth(double availableWidth, int columns, double gap, double maxCardWidth) {
        if (!Double.isFinite(availableWidth) || !Double.isFinite(gap) || !Double.isFinite(maxCardWidth)
                || availableWidth < 0 || columns < 1 || gap < 0 || maxCardWidth <= 0) {
            throw new IllegalArgumentException("Card dimensions must be finite and positive");
        }
        double distributedWidth = (availableWidth - (columns - 1) * gap) / columns;
        // Keep a logical-pixel gutter so FlowPane's snapped bounds do not wrap the final card.
        return Math.min(maxCardWidth, Math.max(0, Math.floor(distributedWidth - 1)));
    }
}
