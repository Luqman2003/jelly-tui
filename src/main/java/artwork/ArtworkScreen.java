package artwork;

import com.googlecode.lanterna.TerminalSize;
import com.googlecode.lanterna.TextColor;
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
 * characters, so pictures are sent to the terminal right after each refresh, over cells that Lanterna believes are blank.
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

    private static final String ESC = "\u001b";
    /** The most base64 the kitty protocol takes in one piece. */
    private static final int KITTY_CHUNK = 4096;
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

    /** Starts over with no pictures. This and the next one take effect at the next refresh. */
    public synchronized void clearPictures() {
        wanted.clear();
    }

    public synchronized void addPicture(Placement placement) {
        if (protocol.isSharp()) wanted.add(placement);
    }

    @Override
    public synchronized void refresh(RefreshType type) throws IOException {
        // Left to choose, Lanterna sometimes clears the terminal, and the pictures with it, without
        // saying so. Choosing here means knowing when the pictures have to be sent again.
        boolean complete = type == RefreshType.COMPLETE || !getTerminalSize().equals(lastSize);
        lastSize = getTerminalSize();

        List<Placement> old = shown.keySet().stream()
                .filter(p -> complete || wanted.stream().noneMatch(p::sameAs)).toList();
        List<Placement> fresh = wanted.stream()
                .filter(p -> complete || shown.keySet().stream().noneMatch(p::sameAs)).toList();
        // iTerm2 pictures live in the cells, so blank them before the text goes on top
        if (protocol == ImageProtocol.ITERM) {
            for (Placement p : old) {
                if (fresh.stream().noneMatch(p::sameSpotAs)) blank(p);
            }
        }
        super.refresh(complete ? RefreshType.COMPLETE : RefreshType.DELTA);
        if (old.isEmpty() && fresh.isEmpty()) return;

        // kitty pictures float over the text. The new ones go up first, so nothing flickers.
        Map<Placement, Integer> drawn = new IdentityHashMap<>();
        for (Placement p : fresh) {
            drawn.put(p, ++lastId);
            if (protocol == ImageProtocol.KITTY) drawKitty(p, lastId);
            else drawIterm(p);
        }
        for (Placement p : old) {
            int id = shown.remove(p);
            if (protocol == ImageProtocol.KITTY) write(ESC + "_Ga=d,d=I,i=" + id + ",q=2" + ESC + "\\");
        }
        shown.putAll(drawn);
        out.flush();
    }

    @Override
    public synchronized void stopScreen(boolean flushInput) throws IOException {
        if (!shown.isEmpty() && protocol == ImageProtocol.KITTY) {
            write(ESC + "_Ga=d,d=A,q=2" + ESC + "\\");
            out.flush();
        }
        shown.clear();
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
                s.append("a=T,f=100,C=1,q=2,i=").append(id).append(",c=").append(p.columns()).append(",r=").append(p.rows()).append(',');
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
