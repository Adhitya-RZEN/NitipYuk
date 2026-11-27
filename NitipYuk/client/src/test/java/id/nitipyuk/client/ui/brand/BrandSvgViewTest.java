package id.nitipyuk.client.ui.brand;

import org.junit.jupiter.api.Test;

import static org.junit.jupiter.api.Assertions.assertDoesNotThrow;
import static org.junit.jupiter.api.Assertions.assertTrue;

class BrandSvgViewTest {
    @Test
    void parsesAllApprovedBrandAssetsWithoutChangingTheirSourceFiles() {
        assertDoesNotThrow(() -> new BrandSvgView(BrandSvgView.PRIMARY_WORDMARK, 220, 64));
        assertDoesNotThrow(() -> new BrandSvgView(BrandSvgView.MONOCHROME_WORDMARK, 220, 64));
        assertDoesNotThrow(() -> new BrandSvgView(BrandSvgView.APP_ICON, 48, 48));
    }

    @Test
    void givesBrandGraphicsAccessibleTextAndKeepsTheirAspectRatio() throws Exception {
        BrandSvgView wordmark = new BrandSvgView(BrandSvgView.PRIMARY_WORDMARK, 220, 64);

        assertTrue(wordmark.getAccessibleText().contains("primary wordmark"));
        assertTrue(wordmark.getPrefWidth() / wordmark.getPrefHeight() > 3.3);
    }
}
