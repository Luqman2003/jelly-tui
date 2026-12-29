package tui;

import com.googlecode.lanterna.TextColor;
import com.googlecode.lanterna.input.KeyStroke;
import com.googlecode.lanterna.input.KeyType;

/** One line of text that the user can type in. */
class TextField {

    private final boolean secret;
    private final StringBuilder text;
    private int cursor;

    TextField(String text, boolean secret) {
        this.text = new StringBuilder(text);
        this.cursor = text.length();
        this.secret = secret;
    }

    String text() {
        return text.toString();
    }

    void set(String newText) {
        text.setLength(0);
        text.append(newText);
        cursor = text.length();
    }

    void handle(KeyStroke key) {
        KeyType type = key.getKeyType();
        if (type == KeyType.ArrowLeft) cursor = Math.max(0, cursor - 1);
        if (type == KeyType.ArrowRight) cursor = Math.min(text.length(), cursor + 1);
        if (type == KeyType.Home) cursor = 0;
        if (type == KeyType.End) cursor = text.length();
        if (type == KeyType.Backspace && cursor > 0) text.deleteCharAt(--cursor);
        if (type == KeyType.Delete && cursor < text.length()) text.deleteCharAt(cursor);
        if (type != KeyType.Character || key.isAltDown()) return;
        if (key.isCtrlDown()) {
            if (key.getCharacter() == 'u') set("");
            return;
        }
        text.insert(cursor++, key.getCharacter().charValue());
    }

    /** Draws the part around the cursor, if it doesn't all fit. */
    void draw(Canvas c, int x, int y, int width, boolean focused, Style style, TextColor behind) {
        c.fill(x, y, width, 1, behind);
        int first = focused ? cursor : 0;
        int room = width - 3;
        while (first > 0 && room >= columns(first - 1)) room -= columns(--first);
        int at = x + 1;
        for (int i = first; i <= text.length(); i++) {
            boolean here = focused && i == cursor;
            if (i == text.length() && !here) break;
            int columns = i < text.length() ? columns(i) : 1;
            if (at + columns > x + width - 1) break;
            // One at a time, so that nothing the user types is taken for formatting
            c.text(at, y, i == text.length() ? " " : secret ? "•" : String.valueOf(text.charAt(i)),
                    here ? style.onAccent() : style.text(), here ? style.accent() : behind, false);
            at += columns;
        }
    }

    private int columns(int i) {
        return secret ? 1 : Canvas.columns(String.valueOf(text.charAt(i)));
    }
}
