package artwork;

import com.googlecode.lanterna.TextColor;

import java.awt.Color;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.stream.IntStream;

/** The name of a show as a picture: its own logo, or smooth lettering if it doesn't have one. */
class TitleArt {

    private static final int PIXELS_PER_CELL = 16;
    /** So that short names don't turn into giant letters. */
    private static final double TALLEST_LINE_IN_ROWS = 2.4;
    /** Some letters reach a little past the space that's measured for them. */
    private static final int MARGIN = 6;
    private static final int MOST_LINES = 3;
    /** How much a logo has to stand out from the background. 1 is not at all, and 21 is black on white. */
    private static final double ENOUGH_CONTRAST = 4.5;
    /** The first one that's installed is used. The first is on every Mac. */
    private static final String[] TYPEFACES = {"AvenirNextCondensed-Heavy", "Roboto Condensed", "Open Sans Condensed", "DejaVu Sans Condensed"};

    private TitleArt() {}

    // ---- Logos ----

    /** Fits a logo into the space, or returns null if there's nothing in it to see. */
    static Picture logo(Picture.Source source, int mostColumns, int mostRows, double cellShape, TextColor.RGB background) throws IOException {
        BufferedImage logo = trim(source);
        if (logo == null) return null;
        brighten(logo, background);

        double shape = (double) logo.getWidth() / logo.getHeight();
        double columns = Math.min(mostColumns, mostRows * cellShape * shape);
        double rows = columns / shape / cellShape;
        int width = (int) Math.max(1, Math.round(columns * PIXELS_PER_CELL));
        int height = (int) Math.max(1, Math.round(width / shape));
        // Halving first keeps thin lines from breaking up
        while (logo.getWidth() >= width * 2 && logo.getHeight() >= height * 2) {
            logo = scale(logo, logo.getWidth() / 2, logo.getHeight() / 2);
        }

        Sheet sheet = new Sheet((int) Math.ceil(columns - 0.01), (int) Math.ceil(rows - 0.01), cellShape, background);
        sheet.graphics.drawImage(logo, 0, 0, width, height, null);
        return sheet.toPicture();
    }

    /** Cuts off the empty space around a logo. */
    private static BufferedImage trim(Picture.Source s) {
        int left = s.width(), right = -1, top = s.height(), bottom = -1;
        for (int y = 0; y < s.height(); y++) {
            for (int x = 0; x < s.width(); x++) {
                if (s.pixels()[y * s.width() + x] >>> 24 < 24) continue;
                left = Math.min(left, x);
                right = Math.max(right, x);
                top = Math.min(top, y);
                bottom = Math.max(bottom, y);
            }
        }
        if (right < 0) return null;
        int width = right - left + 1, height = bottom - top + 1;
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        image.setRGB(0, 0, width, height, s.pixels(), top * s.width() + left, s.width());
        return image;
    }

    /** Logos are often made for light pages. Lightens one whose brightest parts would get lost on the background. */
    private static void brighten(BufferedImage logo, TextColor.RGB background) {
        int width = logo.getWidth(), height = logo.getHeight();
        int[] pixels = logo.getRGB(0, 0, width, height, null, 0, width);
        int[] solid = Arrays.stream(pixels).filter(p -> p >>> 24 > 128).toArray();
        if (solid.length == 0) return;
        double behind = Colors.luminance(new Color(background.getRed(), background.getGreen(), background.getBlue()));
        // The color that a tenth of the logo is brighter than, going by a sample
        int step = solid.length / 1000 + 1;
        int bright = IntStream.range(0, solid.length / step).map(i -> solid[i * step]).boxed()
                .sorted((a, b) -> Double.compare(Colors.luminance(new Color(b)), Colors.luminance(new Color(a))))
                .skip(solid.length / step / 10).findFirst().orElse(solid[0]);

        double amount = 0;
        while (amount < 1 && (Colors.luminance(new Color(lighten(bright, bright, amount))) + 0.05) / (behind + 0.05) < ENOUGH_CONTRAST) {
            amount += 0.05;
        }
        if (amount == 0) return;
        for (int i = 0; i < pixels.length; i++) pixels[i] = lighten(pixels[i], bright, amount);
        logo.setRGB(0, 0, width, height, pixels, 0, width);
    }

    /** Up to half, makes the color stronger, which keeps its hue. After that, mixes in white. */
    private static int lighten(int pixel, int bright, double amount) {
        int strongest = Math.max(1, Math.max(bright >> 16 & 255, Math.max(bright >> 8 & 255, bright & 255)));
        double gain = 1 + (255.0 / strongest - 1) * Math.min(1, amount * 2);
        double white = Math.max(0, amount * 2 - 1);
        int result = pixel >>> 24;
        for (int shift = 16; shift >= 0; shift -= 8) {
            double channel = Math.min(255, (pixel >> shift & 255) * gain);
            result = result << 8 | (int) Math.round(channel + (255 - channel) * white);
        }
        return result;
    }

    private static BufferedImage scale(BufferedImage image, int width, int height) {
        BufferedImage scaled = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        Graphics2D g = scaled.createGraphics();
        g.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BILINEAR);
        g.drawImage(image, 0, 0, width, height, null);
        g.dispose();
        return scaled;
    }

    // ---- Lettering ----

    /** Writes a name as large as fits, over one or more lines. The last line gets the accent color. */
    static Picture lettering(String name, int mostColumns, int mostRows, double cellShape, Colors colors) throws IOException {
        String[] words = name.trim().split("\\s+");
        double width = mostColumns * PIXELS_PER_CELL - MARGIN;
        double row = PIXELS_PER_CELL * cellShape;

        // Measure at one size, because letters grow evenly
        Font font = typeface(name).deriveFont(100f);
        FontMetrics metrics = new BufferedImage(1, 1, BufferedImage.TYPE_INT_RGB).createGraphics().getFontMetrics(font);
        double lineHeight = metrics.getAscent() + metrics.getDescent();
        List<String> lines = List.of();
        double size = 0;
        for (int count = 1; count <= Math.min(MOST_LINES, words.length); count++) {
            List<String> split = split(words, count, metrics);
            int widest = split.stream().mapToInt(metrics::stringWidth).max().orElse(1);
            double fits = Math.min(width / Math.max(1, widest), Math.min(mostRows * row / count, TALLEST_LINE_IN_ROWS * row) / lineHeight);
            if (fits > size * 1.05) {
                size = fits;
                lines = split;
            }
        }
        // Smaller than the text around it would look silly
        if (lines.isEmpty() || size * lineHeight < row) return null;

        font = font.deriveFont((float) (100 * size));
        lineHeight *= size;
        double widest = 0;
        for (String line : lines) widest = Math.max(widest, metrics.stringWidth(line) * size);
        Sheet sheet = new Sheet((int) Math.min(mostColumns, Math.ceil((widest + MARGIN) / PIXELS_PER_CELL)),
                (int) Math.min(mostRows, Math.ceil(lineHeight * lines.size() / row)), cellShape, colors.tint());
        sheet.graphics.setFont(font);
        for (int i = 0; i < lines.size(); i++) {
            boolean accent = i > 0 && i == lines.size() - 1;
            sheet.graphics.setColor(accent ? new Color(colors.accent().getRed(), colors.accent().getGreen(), colors.accent().getBlue())
                    : new Color(245, 245, 248));
            sheet.graphics.drawString(lines.get(i), 0f, (float) (lineHeight * i + metrics.getAscent() * size));
        }
        return sheet.toPicture();
    }

    private static Font typeface(String text) {
        for (String name : TYPEFACES) {
            Font font = new Font(name, name.contains("-") ? Font.PLAIN : Font.BOLD, 1);
            // Java quietly hands out its default font when one isn't installed
            if (!font.getFamily().equals(Font.DIALOG) && font.canDisplayUpTo(text) == -1) return font;
        }
        return new Font(Font.SANS_SERIF, Font.BOLD, 1);
    }

    /** Splits words over a number of lines so that the longest line is as short as possible. */
    private static List<String> split(String[] words, int lines, FontMetrics metrics) {
        if (lines == 1) return List.of(String.join(" ", words));
        List<String> best = null;
        int bestWidth = Integer.MAX_VALUE;
        for (int first = 1; first <= words.length - lines + 1; first++) {
            List<String> split = new ArrayList<>();
            split.add(String.join(" ", Arrays.copyOfRange(words, 0, first)));
            split.addAll(split(Arrays.copyOfRange(words, first, words.length), lines - 1, metrics));
            int widest = split.stream().mapToInt(metrics::stringWidth).max().orElse(0);
            if (widest < bestWidth) {
                bestWidth = widest;
                best = split;
            }
        }
        return best;
    }

    /** Something to draw on, that covers a whole number of cells. */
    private static class Sheet {
        final int columns;
        final int rows;
        final BufferedImage image;
        final Graphics2D graphics;

        Sheet(int columns, int rows, double cellShape, TextColor.RGB background) {
            this.columns = Math.max(1, columns);
            this.rows = Math.max(1, rows);
            image = new BufferedImage(this.columns * PIXELS_PER_CELL,
                    (int) Math.round(this.rows * PIXELS_PER_CELL * cellShape), BufferedImage.TYPE_INT_RGB);
            graphics = image.createGraphics();
            graphics.setColor(new Color(background.getRed(), background.getGreen(), background.getBlue()));
            graphics.fillRect(0, 0, image.getWidth(), image.getHeight());
            graphics.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            graphics.setRenderingHint(RenderingHints.KEY_INTERPOLATION, RenderingHints.VALUE_INTERPOLATION_BICUBIC);
        }

        Picture toPicture() throws IOException {
            graphics.dispose();
            return Picture.whole(image, columns, rows);
        }
    }
}
