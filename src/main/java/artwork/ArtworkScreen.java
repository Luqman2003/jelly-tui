package artwork;

import com.googlecode.lanterna.SGR;
import com.googlecode.lanterna.TerminalPosition;
import com.googlecode.lanterna.TerminalSize;
import com.googlecode.lanterna.TextCharacter;
import com.googlecode.lanterna.TextColor;
import com.googlecode.lanterna.graphics.TextGraphics;
import com.googlecode.lanterna.screen.TerminalScreen;
import com.googlecode.lanterna.terminal.Terminal;

import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Base64;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * A screen that can show pictures, as long as they don't overlap. Lanterna only knows about
 * characters, so pictures are sent to the terminal separately, for cells that Lanterna believes are blank.
 *
 * <p>One dialog can go on top of them. A kitty picture lies underneath the cells, and shows through the
 * ones without a background color. An iTerm2 picture is stored in the cells, so whatever is written
 * over it leaves a hole, and it has to be sent again once the dialog is gone.
 */
public class ArtworkScreen extends TerminalScreen {

    /** Where a picture goes, in cells. The background fills the cells again once it's gone. */
    public record Placement(byte[] png, int column, int row, int columns, int rows, TextColor background) {
        boolean sameSpotAs(Placement other) {
            return other != null && column == other.column && row == other.row
                    && columns == other.columns && rows == other.rows;
        }

        boolean sameAs(Placement other) {
            return sameSpotAs(other) && png == other.png && Objects.equals(background, other.background);
        }
    }

    /** The cells that a dialog takes up. */
    private record Cover(int column, int row, int columns, int rows) {
        boolean isOver(Placement p) {
            return column < p.column + p.columns && p.column < column + columns
                    && row < p.row + p.rows && p.row < row + rows;
        }
    }

    private static final String ESC = "\u001b";
    /** The most base64 the kitty protocol takes in one piece. */
    private static final int KITTY_CHUNK = 4096;
    /** Below half of the lowest number there is, kitty pictures go under the background colors too. */
    private static final int KITTY_UNDER_CELLS = Integer.MIN_VALUE / 2 - 1;
    /** Nothing ever draws this, so Lanterna writes the cell again when it believes that this is in it. */
    private static final TextCharacter UNKNOWN =
            TextCharacter.fromCharacter(' ', TextColor.ANSI.DEFAULT, TextColor.ANSI.DEFAULT, SGR.BLINK)[0];
    public static final double USUAL_CELL_SHAPE = 2;
    /** The terminal's answer: height, then width. iTerm2 adds decimals. */
    private static final Pattern CELL_SIZE = Pattern.compile("\u001b\\[6;([0-9.]+);([0-9.]+)[0-9.;]*t");

    /** iTerm2 asks the user before the first picture, and shows them this name. */
    private static final String FILE_NAME = Base64.getEncoder().encodeToString("jelly-tui artwork".getBytes(StandardCharsets.US_ASCII));

    private final ImageProtocol protocol;
    private final OutputStream out;
    private final List<Placement> wanted = new ArrayList<>();
    /** What's on the terminal now, with the number that a kitty terminal knows it by. */
    private final Map<Placement, Integer> shown = new IdentityHashMap<>();
    /** The dialog on top of the pictures, or null: the one to draw, and the one on the terminal now. */
    private Cover wantedCover;
    private Cover shownCover;
    private TerminalSize lastSize;
    private int lastId = 0;

    public ArtworkScreen(Terminal terminal, ImageProtocol protocol, OutputStream out) throws IOException {
        super(terminal);
        this.protocol = protocol;
        this.out = out;
    }

    public ImageProtocol protocol() {
        return protocol;
    }

    /** Starts over with no pictures, and no dialog. This and the next two take effect at the next refresh. */
    public synchronized void clearPictures() {
        wanted.clear();
        wantedCover = null;
    }

    public synchronized void addPicture(Placement placement) {
        if (!protocol.isSharp()) return;
        wanted.add(placement);
        if (protocol != ImageProtocol.KITTY) return;
        TextGraphics cells = newTextGraphics();
        cells.setBackgroundColor(TextColor.ANSI.DEFAULT);
        cells.fillRectangle(new TerminalPosition(placement.column, placement.row), new TerminalSize(placement.columns, placement.rows), ' ');
    }

    /** Keeps pictures out of these cells, for a dialog. It needs a background color of its own. */
    public synchronized void coverPictures(int column, int row, int columns, int rows) {
        wantedCover = new Cover(column, row, columns, rows);
    }

    @Override
    public synchronized void refresh(RefreshType type) throws IOException {
        // Left to choose, Lanterna sometimes clears the terminal, and the pictures with it, without
        // saying so. Choosing here means knowing when the pictures have to be sent again.
        boolean complete = type == RefreshType.COMPLETE || !getTerminalSize().equals(lastSize);
        lastSize = getTerminalSize();

        boolean coverChanged = !Objects.equals(shownCover, wantedCover);
        Cover hole = protocol == ImageProtocol.ITERM && coverChanged ? shownCover : null;
        shownCover = wantedCover;

        List<Placement> old = shown.keySet().stream()
                .filter(p -> complete || isDamaged(p, hole) || wanted.stream().noneMatch(p::sameAs)).toList();
        List<Placement> fresh = wanted.stream()
                .filter(p -> complete || isDamaged(p, hole) || shown.keySet().stream().noneMatch(p::sameAs)).toList();
        // iTerm2 pictures live in the cells, so blank them before the text goes on top
        if (protocol == ImageProtocol.ITERM) {
            for (Placement p : old) {
                if (fresh.stream().noneMatch(p::sameSpotAs)) blank(p);
            }
        }
        // kitty pictures go up before the cells above them are cleared, and before the old ones are
        // taken away, so nothing flickers. A complete refresh would remove them again, so it goes first.
        boolean picturesFirst = protocol == ImageProtocol.KITTY && !complete;
        if (!picturesFirst) super.refresh(complete ? RefreshType.COMPLETE : RefreshType.DELTA);
        Map<Placement, Integer> drawn = new IdentityHashMap<>();
        for (Placement p : fresh) {
            drawn.put(p, ++lastId);
            if (protocol == ImageProtocol.KITTY) drawKitty(p, lastId);
            else drawIterm(p);
        }
        if (picturesFirst) super.refresh(RefreshType.DELTA);
        for (Placement p : old) {
            int id = shown.remove(p);
            if (protocol == ImageProtocol.KITTY) write(ESC + "_Ga=d,d=I,i=" + id + ",q=2" + ESC + "\\");
        }
        shown.putAll(drawn);
        out.flush();

        // Lanterna can't tell that a picture is in the dialog's cells, or was just drawn over them
        if (protocol == ImageProtocol.ITERM && wantedCover != null
                && (coverChanged || !old.isEmpty() || !fresh.isEmpty())) {
            forget(wantedCover);
            super.refresh(RefreshType.DELTA);
        }
    }

    private static boolean isDamaged(Placement p, Cover hole) {
        return hole != null && hole.isOver(p);
    }

    /** Makes the next refresh write these cells, even if they haven't changed. */
    private void forget(Cover cover) {
        for (int row = cover.row; row < cover.row + cover.rows; row++) {
            for (int column = cover.column; column < cover.column + cover.columns; column++) {
                getFrontBuffer().setCharacterAt(column, row, UNKNOWN);
            }
        }
    }

    @Override
    public synchronized void stopScreen(boolean flushInput) throws IOException {
        if (!shown.isEmpty() && protocol == ImageProtocol.KITTY) {
            write(ESC + "_Ga=d,d=A,q=2" + ESC + "\\");
            out.flush();
        }
        shown.clear();
        shownCover = null;
        super.stopScreen(flushInput);
    }

    /**
     * Asks the terminal how many times taller than wide its characters are. Call it before the
     * screen starts, while nothing else is reading the keyboard.
     */
    public static double askCellShape(InputStream in, OutputStream out) throws IOException {
        out.write((ESC + "[16t").getBytes(StandardCharsets.US_ASCII));
        out.flush();
        StringBuilder reply = new StringBuilder();
        long deadline = System.nanoTime() + 300_000_000L;
        while (System.nanoTime() < deadline) {
            if (in.available() == 0) {
                try {
                    Thread.sleep(5);
                } catch (InterruptedException e) {
                    Thread.currentThread().interrupt();
                    break;
                }
                continue;
            }
            reply.append((char) in.read());
            Matcher size = CELL_SIZE.matcher(reply);
            if (size.find()) {
                double shape = Double.parseDouble(size.group(1)) / Double.parseDouble(size.group(2));
                return shape >= 1 && shape <= 4 ? shape : USUAL_CELL_SHAPE;
            }
        }
        return USUAL_CELL_SHAPE;
    }

    private void drawKitty(Placement p, int id) throws IOException {
        String data = Base64.getEncoder().encodeToString(p.png());
        StringBuilder s = new StringBuilder(data.length() + 1024).append(ESC).append('7').append(moveTo(p.column(), p.row()));
        for (int from = 0; from < data.length(); from += KITTY_CHUNK) {
            int to = Math.min(data.length(), from + KITTY_CHUNK);
            s.append(ESC).append("_G");
            if (from == 0) {
                s.append("a=T,f=100,C=1,q=2,z=").append(KITTY_UNDER_CELLS).append(",i=").append(id).append(",c=").append(p.columns()).append(",r=").append(p.rows()).append(',');
            }
            s.append("m=").append(to < data.length() ? 1 : 0).append(';').append(data, from, to).append(ESC).append('\\');
        }
        write(s.append(ESC).append('8').toString());
    }

    private void drawIterm(Placement p) throws IOException {
        write(ESC + "7" + moveTo(p.column(), p.row())
                + ESC + "]1337;File=name=" + FILE_NAME + ";inline=1;doNotMoveCursor=1;preserveAspectRatio=0;size=" + p.png().length
                + ";width=" + p.columns() + ";height=" + p.rows() + ":"
                + Base64.getEncoder().encodeToString(p.png()) + "\u0007" + ESC + "8");
    }

    private void blank(Placement p) throws IOException {
        StringBuilder s = new StringBuilder(ESC + "7" + ESC + "[0m");
        s.append(ESC).append('[').append(new String(p.background().getBackgroundSGRSequence(), StandardCharsets.US_ASCII)).append('m');
        for (int i = 0; i < p.rows(); i++) {
            s.append(moveTo(p.column(), p.row() + i)).append(" ".repeat(p.columns()));
        }
        write(s.append(ESC).append('8').toString());
    }

    private static String moveTo(int column, int row) {
        return ESC + "[" + (row + 1) + ";" + (column + 1) + "H";
    }

    private void write(String s) throws IOException {
        out.write(s.getBytes(StandardCharsets.US_ASCII));
    }
}
