package tui;

import artwork.Colors;
import com.googlecode.lanterna.TextColor;

/** A page with only a message on it, for while there's nothing else to show. */
record Notice(String text, boolean colorful) implements View {

    @Override
    public TextColor background() {
        return colorful ? Colors.NEUTRAL.tint() : TextColor.ANSI.DEFAULT;
    }

    @Override
    public void draw(Canvas c) {
        String line = Canvas.cut(text, c.width - 4);
        c.text((c.width - Canvas.columns(line)) / 2, c.height / 2, line, colorful ? Style.onTint(Colors.NEUTRAL).quiet() : TextColor.ANSI.DEFAULT);
    }
}
