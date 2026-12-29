package tui;

import artwork.Colors;
import com.googlecode.lanterna.TextColor;

/**
 * The colors a page is drawn with.
 *
 * @param accent for filling in behind text
 * @param strong for text that stands out
 */
record Style(TextColor accent, TextColor onAccent, TextColor strong, TextColor text, TextColor quiet, TextColor line) {

    private static final TextColor DEFAULT = TextColor.ANSI.DEFAULT;

    /** For terminals with only the basic colors. */
    static final Style PLAIN = new Style(TextColor.ANSI.CYAN, TextColor.ANSI.BLACK, TextColor.ANSI.CYAN, DEFAULT, DEFAULT, DEFAULT);

    /** On the terminal's own background, which may be light. The accent can't be read on that. */
    static Style onTerminal(Colors colors) {
        return new Style(colors.accent(), new TextColor.RGB(16, 16, 20), DEFAULT, DEFAULT,
                new TextColor.RGB(140, 140, 146), new TextColor.RGB(105, 105, 112));
    }

    /** On the picture's dark color. */
    static Style onTint(Colors colors) {
        return new Style(colors.accent(), new TextColor.RGB(16, 16, 20), colors.accent(), new TextColor.RGB(245, 245, 248),
                new TextColor.RGB(172, 172, 182), new TextColor.RGB(96, 96, 108));
    }
}
