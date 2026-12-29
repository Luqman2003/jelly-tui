package artwork;

import com.googlecode.lanterna.TextColor;

import javax.imageio.IIOImage;
import javax.imageio.ImageIO;
import javax.imageio.ImageWriteParam;
import javax.imageio.ImageWriter;
import javax.imageio.stream.ImageOutputStream;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;

/**
 * Artwork cut to fit a number of cells.
 *
 * @param png    for terminals that draw pictures, or null for the ones that don't
 * @param blocks for the ones that don't, or null: one color for the top half of each cell and one for
 *               the bottom half, row by row
 */
public record Picture(int columns, int rows, byte[] png, int[] blocks) {

    /** The most pixels a cell gets across: enough for a high-resolution display. */
    private static final int PIXELS_PER_CELL = 16;

    /** The decoded artwork, before it's cut to size. */
    record Source(int width, int height, int[] pixels) {
        static Source decode(byte[] file) throws IOException {
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(file));
            return image == null ? null : of(image);
        }

        static Source of(BufferedImage image) {
            int w = image.getWidth(), h = image.getHeight();
            return new Source(w, h, image.getRGB(0, 0, w, h, null, 0, w));
        }

        Colors colors() {
            return Colors.of(shrink(this, 48, 48, (double) width / height));
        }
    }

    /**
     * @param cellShape how many times taller than wide a cell is
     * @param fadeInto  the color the left and bottom edges fade into, or null to leave them alone
     */
    static Picture of(Source source, int columns, int rows, double cellShape, TextColor.RGB fadeInto, boolean sharp) throws IOException {
        double shape = columns / (rows * cellShape);
        if (!sharp) {
            int[] blocks = shrink(source, columns, rows * 2, shape);
            fade(blocks, columns, rows * 2, fadeInto);
            return new Picture(columns, rows, null, blocks);
        }

        // Keep every pixel that the display can show, and leave any stretching to the terminal.
        // Shrinking by a whole number keeps edges even.
        double cutWidth = Math.min(source.width, source.height * shape);
        int by = Math.max(1, (int) (cutWidth / (columns * PIXELS_PER_CELL)));
        int width = Math.max(1, (int) (cutWidth / by));
        int height = Math.max(1, (int) (cutWidth / shape / by));
        int[] pixels = shrink(source, width, height, shape);
        fade(pixels, width, height, fadeInto);
        return new Picture(columns, rows, encode(pixels, width, height), null);
    }

    /** An image that already has the size and shape of its cells, for terminals that draw pictures. */
    static Picture whole(BufferedImage image, int columns, int rows) throws IOException {
        Source s = Source.of(image);
        return new Picture(columns, rows, encode(s.pixels, s.width, s.height), null);
    }

    /** Cuts the middle out of the source in the given shape, and averages it down to the given size. */
    private static int[] shrink(Source s, int width, int height, double shape) {
        double cutWidth = Math.min(s.width, s.height * shape);
        double cutHeight = Math.min(s.height, s.width / shape);
        double left = (s.width - cutWidth) / 2, top = (s.height - cutHeight) / 2;
        int[] out = new int[width * height];
        for (int y = 0; y < height; y++) {
            int y0 = Math.min(s.height - 1, (int) (top + cutHeight * y / height));
            int y1 = Math.max(y0 + 1, Math.min(s.height, (int) (top + cutHeight * (y + 1) / height)));
            for (int x = 0; x < width; x++) {
                int x0 = Math.min(s.width - 1, (int) (left + cutWidth * x / width));
                int x1 = Math.max(x0 + 1, Math.min(s.width, (int) (left + cutWidth * (x + 1) / width)));
                long r = 0, g = 0, b = 0;
                for (int sy = y0; sy < y1; sy++) {
                    for (int sx = x0; sx < x1; sx++) {
                        int p = s.pixels[sy * s.width + sx];
                        r += p >> 16 & 255;
                        g += p >> 8 & 255;
                        b += p & 255;
                    }
                }
                int n = (y1 - y0) * (x1 - x0);
                out[y * width + x] = (int) (r / n) << 16 | (int) (g / n) << 8 | (int) (b / n);
            }
        }
        return out;
    }

    private static void fade(int[] pixels, int width, int height, TextColor.RGB into) {
        if (into == null) return;
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                double fromLeft = smooth(x / (width * 0.4));
                double fromBottom = smooth((height - 1 - y) / (height * 0.35));
                double keep = fromLeft * fromBottom;
                int p = pixels[y * width + x];
                pixels[y * width + x] = mix(p >> 16 & 255, into.getRed(), keep) << 16
                        | mix(p >> 8 & 255, into.getGreen(), keep) << 8
                        | mix(p & 255, into.getBlue(), keep);
            }
        }
    }

    private static double smooth(double t) {
        t = Math.max(0, Math.min(1, t));
        return t * t * (3 - 2 * t);
    }

    private static int mix(int color, int into, double keep) {
        return (int) Math.round(color * keep + into * (1 - keep));
    }

    private static byte[] encode(int[] pixels, int width, int height) throws IOException {
        BufferedImage image = new BufferedImage(width, height, BufferedImage.TYPE_INT_RGB);
        image.setRGB(0, 0, width, height, pixels, 0, width);
        ByteArrayOutputStream png = new ByteArrayOutputStream();
        ImageWriter writer = ImageIO.getImageWritersByFormatName("png").next();
        try (ImageOutputStream out = ImageIO.createImageOutputStream(png)) {
            writer.setOutput(out);
            ImageWriteParam param = writer.getDefaultWriteParam();
            param.setCompressionMode(ImageWriteParam.MODE_EXPLICIT);
            param.setCompressionQuality(0.7f);
            writer.write(null, new IIOImage(image, null, null), param);
        } finally {
            writer.dispose();
        }
        return png.toByteArray();
    }
}
