package artwork;

import com.googlecode.lanterna.TextColor;

import java.awt.Color;

/** Two colors taken from a picture: a bright one for highlights and a dark one for backgrounds. */
public record Colors(TextColor.RGB accent, TextColor.RGB tint) {

    /** For pictures without any color of their own, and until a picture has loaded. */
    public static final Colors NEUTRAL = new Colors(new TextColor.RGB(200, 206, 220), new TextColor.RGB(20, 22, 28));

    private static final int HUES = 24;

    static Colors of(int[] pixels) {
        // The hue that stands out most: how much of it there is, weighted by how vivid it is
        double[] weight = new double[HUES];
        double[] x = new double[HUES];
        double[] y = new double[HUES];
        double total = 0;
        float[] hsb = new float[3];
        for (int pixel : pixels) {
            Color.RGBtoHSB(pixel >> 16 & 255, pixel >> 8 & 255, pixel & 255, hsb);
            double w = hsb[1] * hsb[1] * hsb[2];
            int bucket = (int) (hsb[0] * HUES) % HUES;
            weight[bucket] += w;
            x[bucket] += w * Math.cos(hsb[0] * 2 * Math.PI);
            y[bucket] += w * Math.sin(hsb[0] * 2 * Math.PI);
            total += w;
        }
        if (total < pixels.length * 0.01) return NEUTRAL;

        int best = 0;
        for (int i = 1; i < HUES; i++) {
            if (weight[i] > weight[best]) best = i;
        }
        float hue = (float) (Math.atan2(y[best], x[best]) / (2 * Math.PI));

        // Blues and reds are dark even at full strength, so wash them out until black text reads well on them
        float saturation = 0.62f;
        Color accent = Color.getHSBColor(hue, saturation, 1);
        while (luminance(accent) < 0.42 && saturation > 0) {
            saturation -= 0.04f;
            accent = Color.getHSBColor(hue, saturation, 1);
        }
        return new Colors(rgb(accent), rgb(Color.getHSBColor(hue, 0.55f, 0.17f)));
    }

    static double luminance(Color c) {
        return 0.2126 * linear(c.getRed()) + 0.7152 * linear(c.getGreen()) + 0.0722 * linear(c.getBlue());
    }

    static double linear(int channel) {
        double v = channel / 255.0;
        return v <= 0.04045 ? v / 12.92 : Math.pow((v + 0.055) / 1.055, 2.4);
    }

    private static TextColor.RGB rgb(Color c) {
        return new TextColor.RGB(c.getRed(), c.getGreen(), c.getBlue());
    }
}
