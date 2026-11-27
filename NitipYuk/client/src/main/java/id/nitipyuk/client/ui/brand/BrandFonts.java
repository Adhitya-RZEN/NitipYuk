package id.nitipyuk.client.ui.brand;

import java.io.IOException;
import java.io.InputStream;
import java.util.List;
import javafx.scene.text.Font;

/** Loads the locally bundled Plus Jakarta Sans styles before JavaFX CSS is applied. */
public final class BrandFonts {
    private static final String FONT_DIRECTORY = "/fonts/plus-jakarta-sans/";
    private static final List<String> FONT_FILES = List.of(
            "PlusJakartaSans-Regular.ttf",
            "PlusJakartaSans-Medium.ttf",
            "PlusJakartaSans-SemiBold.ttf",
            "PlusJakartaSans-Bold.ttf");

    private BrandFonts() { }

    public static void load() throws IOException {
        for (String file : FONT_FILES) {
            try (InputStream input = BrandFonts.class.getResourceAsStream(FONT_DIRECTORY + file)) {
                if (input == null || Font.loadFont(input, 14) == null) {
                    throw new IOException("Unable to load local brand font: " + file);
                }
            }
        }
    }
}
