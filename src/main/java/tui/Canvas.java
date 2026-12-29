package tui;

import artwork.ArtworkScreen;
import artwork.Picture;
import com.googlecode.lanterna.SGR;
import com.googlecode.lanterna.Symbols;
import com.googlecode.lanterna.TerminalTextUtils;
import com.googlecode.lanterna.TextColor;
import com.googlecode.lanterna.graphics.TextGraphics;

import java.util.ArrayList;
import java.util.List;

/** One frame being drawn. Anything outside the window is ignored. */
class Canvas {

    final int width;
    final int height;
    final TextColor background;
    private final ArtworkScreen screen;
    private final TextGraphics graphics;
    private final boolean picturesAsBlocks;

    /** @param picturesAsBlocks draw pictures with characters, so that a dialog can go on top of them */
    Canvas(ArtworkScreen screen, TextColor background, boolean picturesAsBlocks) {
        this.screen = screen;
        this.background = background;
        this.picturesAsBlocks = picturesAsBlocks || !screen.protocol().isSharp();
        this.graphics = screen.newTextGraphics();
        this.width = screen.getTerminalSize().getColumns();
        this.height = screen.getTerminalSize().getRows();
        screen.clearPictures();
        fill(0, 0, width, height, background);
    }

    void fill(int x, int y, int w, int h, TextColor color) {
        graphics.setBackgroundColor(color);
        for (int row = y; row < y + h; row++) {
            for (int column = x; column < x + w; column++) graphics.setCharacter(column, row, ' ');
        }
    }

    void text(int x, int y, String text, TextColor color) {
        text(x, y, text, color, background, false);
    }

    void bold(int x, int y, String text, TextColor color) {
        text(x, y, text, color, background, true);
    }

    void text(int x, int y, String text, TextColor color, TextColor behind, boolean bold) {
        graphics.setForegroundColor(color);
        graphics.setBackgroundColor(behind);
        if (bold) graphics.putString(x, y, clean(text), SGR.BOLD);
        else graphics.putString(x, y, clean(text));
    }

    /** Draws text over several lines, and returns how many it took. */
    int paragraph(int x, int y, int width, int mostLines, String text, TextColor color) {
        List<String> lines = wrap(text, width, mostLines);
        for (int i = 0; i < lines.size(); i++) text(x, y + i, lines.get(i), color);
        return lines.size();
    }

    void box(int x, int y, int w, int h, TextColor color, TextColor behind) {
        if (w < 2 || h < 2) return;
        String line = String.valueOf(Symbols.SINGLE_LINE_HORIZONTAL).repeat(w - 2);
        text(x, y, Symbols.SINGLE_LINE_TOP_LEFT_CORNER + line + Symbols.SINGLE_LINE_TOP_RIGHT_CORNER, color, behind, false);
        text(x, y + h - 1, Symbols.SINGLE_LINE_BOTTOM_LEFT_CORNER + line + Symbols.SINGLE_LINE_BOTTOM_RIGHT_CORNER, color, behind, false);
        verticalLine(x, y + 1, h - 2, color, behind);
        verticalLine(x + w - 1, y + 1, h - 2, color, behind);
    }

    void verticalLine(int x, int y, int h, TextColor color, TextColor behind) {
        for (int i = 0; i < h; i++) text(x, y + i, String.valueOf(Symbols.SINGLE_LINE_VERTICAL), color, behind, false);
    }

    void progressBar(int x, int y, int w, double progress, TextColor done, TextColor rest, TextColor behind) {
        int filled = progress <= 0 ? 0 : (int) Math.max(1, Math.round(w * progress));
        text(x, y, "━".repeat(filled), done, behind, false);
        text(x + filled, y, "━".repeat(w - filled), rest, behind, false);
    }

    void picture(Picture picture, int x, int y) {
        if (!picturesAsBlocks) {
            screen.addPicture(new ArtworkScreen.Placement(picture.png(), x, y, picture.columns(), picture.rows(), background));
            return;
        }
        int[] colors = picture.blocks();
        for (int row = 0; row < picture.rows(); row++) {
            for (int column = 0; column < picture.columns(); column++) {
                graphics.setForegroundColor(rgb(colors[row * 2 * picture.columns() + column]));
                graphics.setBackgroundColor(rgb(colors[(row * 2 + 1) * picture.columns() + column]));
                graphics.setCharacter(x + column, y + row, '▀');
            }
        }
    }

    private static TextColor rgb(int color) {
        return new TextColor.RGB(color >> 16 & 255, color >> 8 & 255, color & 255);
    }

    // ---- Measuring text. Chinese, Japanese and Korean characters take up two columns each. ----

    static int columns(String text) {
        return TerminalTextUtils.getColumnWidth(text);
    }

    static String cut(String text, int width) {
        text = clean(text);
        if (columns(text) <= width) return text;
        if (width < 1) return "";
        return start(text, width - 1).stripTrailing() + "…";
    }

    static List<String> wrap(String text, int width, int mostLines) {
        List<String> lines = new ArrayList<>();
        if (width < 1 || mostLines < 1) return lines;
        String line = "";
        for (String word : clean(text).trim().split("\\s+")) {
            String longer = line.isEmpty() ? word : line + " " + word;
            if (columns(longer) <= width) {
                line = longer;
                continue;
            }
            if (!line.isEmpty()) lines.add(line);
            // Longer than a whole line, which is normal in languages without spaces
            while (columns(word) > width) {
                String piece = start(word, width);
                if (piece.isEmpty()) break;
                lines.add(piece);
                word = word.substring(piece.length());
            }
            line = word;
        }
        if (!line.isEmpty()) lines.add(line);
        if (lines.size() <= mostLines) return lines;
        List<String> shown = new ArrayList<>(lines.subList(0, mostLines));
        shown.set(mostLines - 1, cut(shown.get(mostLines - 1) + " " + lines.get(mostLines), width));
        return shown;
    }

    private static String start(String text, int width) {
        int end = 0;
        while (end < text.length()) {
            int next = text.offsetByCodePoints(end, 1);
            if (columns(text.substring(0, next)) > width) break;
            end = next;
        }
        return text.substring(0, end);
    }

    /** Summaries can hold line breaks and bits of HTML, and Lanterna refuses control characters. */
    static String clean(String text) {
        return text == null ? "" : text.replaceAll("(?i)<br\\s*/?>", " ").replaceAll("</?[A-Za-z][^>]*>", "")
                .replaceAll("\\p{Cntrl}+", " ");
    }
}
