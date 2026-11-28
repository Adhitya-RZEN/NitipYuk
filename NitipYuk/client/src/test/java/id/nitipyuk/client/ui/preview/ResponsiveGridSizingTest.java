package id.nitipyuk.client.ui.preview;

import static org.junit.jupiter.api.Assertions.assertEquals;

import org.junit.jupiter.api.Test;

class ResponsiveGridSizingTest {
    @Test
    void usesThreeColumnsWhenTheAvailableWidthFitsThreeReadableCards() {
        assertEquals(3, ResponsiveGridSizing.columnsFor(932, 300, 16, 3));
    }

    @Test
    void usesTwoColumnsAtCompactMarketplaceWidths() {
        assertEquals(2, ResponsiveGridSizing.columnsFor(816, 300, 16, 3));
    }

    @Test
    void fallsBackToOneColumnWhenOnlyOneReadableCardFits() {
        assertEquals(1, ResponsiveGridSizing.columnsFor(300, 300, 16, 3));
    }

    @Test
    void distributesAvailableWidthEvenlyAcrossCards() {
        assertEquals(399, ResponsiveGridSizing.cardWidth(816, 2, 16, 520));
        assertEquals(299, ResponsiveGridSizing.cardWidth(932, 3, 16, 520));
        assertEquals(389, ResponsiveGridSizing.cardWidth(796, 2, 16, 520));
    }
}
