package id.nitipyuk.client.ui;

import java.util.Locale;
import javafx.scene.control.Label;

/** Decorative initials for an adjacent, fully labeled identity. */
public final class ParticipantBadge extends Label {
    public ParticipantBadge(String name) {
        String[] words = name.strip().split("(?U)\\s+");
        String initials = words[0].isEmpty() ? "?" : firstCharacter(words[0]);
        if (words.length > 1) initials += firstCharacter(words[words.length - 1]);
        setText(initials.toUpperCase(Locale.forLanguageTag("id-ID")));
        getStyleClass().add("participant-icon");
        setMouseTransparent(true);
    }

    private static String firstCharacter(String word) {
        return new String(Character.toChars(word.codePointAt(0)));
    }
}
