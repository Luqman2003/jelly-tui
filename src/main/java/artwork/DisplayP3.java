package artwork;

import java.io.ByteArrayOutputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.zip.CRC32;
import java.util.zip.DeflaterOutputStream;

/**
 * iTerm2 takes text colors to be in Apple's Display P3 color space, but pictures to be in the usual
 * sRGB, so the same dark background comes out as two different shades. Pictures that are converted
 * and labeled as Display P3 blend in with the page.
 */
class DisplayP3 {

    private static final Path PROFILE = Path.of("/System/Library/ColorSync/Profiles/Display P3.icc");
    /** The length of a PNG's signature and its first chunk, which the color profile has to come after. */
    private static final int PNG_START = 33;
    private static final int STEPS = 4096;

    private final byte[] profile;
    private final double[] toLinear = new double[256];
    private final int[] fromLinear = new int[STEPS + 1];

    private DisplayP3(byte[] profile) {
        this.profile = profile;
        for (int i = 0; i < 256; i++) toLinear[i] = Colors.linear(i);
        for (int i = 0; i <= STEPS; i++) {
            double v = (double) i / STEPS;
            v = v <= 0.0031308 ? v * 12.92 : 1.055 * Math.pow(v, 1 / 2.4) - 0.055;
            fromLinear[i] = (int) Math.round(v * 255);
        }
    }

    /** Null for terminals that use sRGB for everything. */
    static DisplayP3 forTerminal(Map<String, String> env) {
        if (!"iTerm.app".equals(env.get("TERM_PROGRAM"))) return null;
        try {
            return new DisplayP3(Files.readAllBytes(PROFILE));
        } catch (IOException e) {
            return null;
        }
    }

    Picture.Source convert(Picture.Source source) {
        int[] pixels = new int[source.pixels().length];
        for (int i = 0; i < pixels.length; i++) {
            int p = source.pixels()[i];
            double r = toLinear[p >> 16 & 255], g = toLinear[p >> 8 & 255], b = toLinear[p & 255];
            pixels[i] = p & 0xff000000
                    | encode(0.822462 * r + 0.177538 * g) << 16
                    | encode(0.033194 * r + 0.966806 * g) << 8
                    | encode(0.017083 * r + 0.072397 * g + 0.910520 * b);
        }
        return new Picture.Source(source.width(), source.height(), pixels);
    }

    private int encode(double linear) {
        return fromLinear[(int) Math.round(Math.max(0, Math.min(1, linear)) * STEPS)];
    }

    /** Adds the color profile to a picture. */
    Picture label(Picture picture) throws IOException {
        if (picture == null || picture.png() == null) return picture;
        ByteArrayOutputStream chunk = new ByteArrayOutputStream();
        chunk.write("iCCPDisplay P3\0\0".getBytes(StandardCharsets.ISO_8859_1));
        try (DeflaterOutputStream packed = new DeflaterOutputStream(chunk)) {
            packed.write(profile);
        }
        CRC32 checksum = new CRC32();
        checksum.update(chunk.toByteArray());

        ByteArrayOutputStream png = new ByteArrayOutputStream(picture.png().length + chunk.size() + 8);
        DataOutputStream out = new DataOutputStream(png);
        out.write(picture.png(), 0, PNG_START);
        out.writeInt(chunk.size() - 4); // The length doesn't count the four letters of the chunk's name
        out.write(chunk.toByteArray());
        out.writeInt((int) checksum.getValue());
        out.write(picture.png(), PNG_START, picture.png().length - PNG_START);
        return new Picture(picture.columns(), picture.rows(), png.toByteArray(), picture.blocks());
    }
}
