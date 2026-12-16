package com.photographer.focusstack.face.analysis;

import com.photographer.focusstack.face.analysis.PortraitFace.Point;
import com.photographer.focusstack.face.analysis.PortraitFocusStack.Area;
import com.photographer.focusstack.face.analysis.PortraitFusion.InvalidPortrait;
import java.awt.image.BufferedImage;
import java.awt.image.Raster;
import java.util.EnumMap;
import java.util.Map;

import static com.photographer.focusstack.face.analysis.PortraitFace.grey;

/**
 * Display-referred exposure fusion. Undo the sRGB transfer, compensate relative EV and
 * apply the same bounded shoulder and shadow curve to every source. A common linear
 * gain preserves hue. EV compensation is an estimate, not sensor calibration.
 */
public final class PortraitExposure {
    public record Reading(double detail, boolean shadows, boolean highlights) {}
    public record Measurement(Map<Area, Reading> areas, double level) {}

    private static final double[] LINEAR = new double[65536];
    private static final int SCALE = 1 << 20;
    private static final char[] ENCODE = new char[SCALE + 1];

    static {
        for (int i = 0; i < LINEAR.length; i++) {
            double encoded = i / 65535.;
            LINEAR[i] = encoded <= .04045 ? encoded / 12.92 : Math.pow((encoded + .055) / 1.055, 2.4);
        }
        // Extra precision in the table keeps neighbouring 16-bit dark samples distinct.
        for (int i = 0; i <= SCALE; i++) {
            double linear = i / (double) SCALE;
            double encoded = linear <= .0031308 ? 12.92 * linear : 1.055 * Math.pow(linear, 1 / 2.4) - .055;
            ENCODE[i] = (char) Math.round(65535 * encoded);
        }
    }

    final BufferedImage normal;
    final int[] proxy; // normalized RGB8 and original (pre-correction) peak in the high byte
    private final int width, height;

    public PortraitExposure(BufferedImage source, double ev) {
        if (!Double.isFinite(ev) || Math.abs(ev) > 20) throw new InvalidPortrait("Invalid exposure compensation");
        width = source.getWidth();
        height = source.getHeight();
        normal = PortraitSamples.create(width, height);
        proxy = new int[width * height];
        var output = normal.getRaster();
        Raster deep = PortraitSamples.deep(source) ? source.getRaster() : null;
        double scale = Math.pow(2, -ev);
        double[] gain = new double[LINEAR.length];
        for (int i = 0; i < gain.length; i++) {
            double peak = scale * LINEAR[i];
            // Lift the toe while preserving absolute black. Above 0.6 compress
            // smoothly towards white, allowing headroom for short exposures.
            double lifted = peak * (1 + 1.35 * Math.exp(-peak / .081));
            double display = lifted <= .6 ? lifted : 1 - .16 / (lifted - .2);
            gain[i] = peak == 0 ? 0 : display / LINEAR[i];
        }
        int[] rgb = new int[3];
        for (int y = 0, k = 0; y < height; y++) {
            for (int x = 0; x < width; x++, k++) {
                if (deep == null) {
                    int raw = source.getRGB(x, y);
                    for (int c = 0; c < 3; c++) rgb[c] = (raw >> (16 - 8 * c) & 255) * 257;
                } else {
                    for (int c = 0; c < 3; c++) rgb[c] = deep.getSample(x, y, c);
                }
                int peak = Math.max(rgb[0], Math.max(rgb[1], rgb[2]));
                int packed = (peak + 128) / 257;
                for (int c = 0; c < 3; c++) {
                    rgb[c] = ENCODE[(int) Math.round(SCALE * LINEAR[rgb[c]] * gain[peak])];
                    packed = packed << 8 | (rgb[c] + 128) / 257;
                }
                output.setPixel(x, y, rgb);
                proxy[k] = packed;
            }
        }
    }

    /** Reuse the normalized raster for detection when a bracket is dark or bright. */
    public BufferedImage normalized() { return normal; }

    public Measurement measure(PortraitFace face) {
        var areas = new EnumMap<Area, Reading>(Area.class);
        int[] histogram = new int[256];
        int n = 0;
        int radius = PortraitFocusStack.radius(face);
        for (Area area : Area.values()) {
            Point p = PortraitFocusStack.estimate(area, face);
            int x = (int) Math.round(p.x()), y = (int) Math.round(p.y());
            if (x < radius || y < radius || x >= width - radius || y >= height - radius) continue;
            for (int j = y - radius; j <= y + radius; j++) {
                for (int i = x - radius; i <= x + radius; i++) {
                    histogram[grey(proxy[j * width + i])]++;
                    n++;
                }
            }
            areas.put(area, reading(x, y, radius));
        }
        int level = 0;
        for (int seen = 0; level < 255 && (seen += histogram[level]) * 2 < n; level++) {
            // Median across all in-frame feature windows.
        }
        return new Measurement(Map.copyOf(areas), level);
    }

    Reading reading(int x, int y, int radius) {
        int dark = 0, clipped = 0;
        for (int j = y - radius; j <= y + radius; j++) {
            for (int i = x - radius; i <= x + radius; i++) {
                int peak = proxy[j * width + i] >>> 24;
                if (peak < 20) dark++;
                if (peak >= 250) clipped++;
            }
        }
        int n = (2 * radius + 1) * (2 * radius + 1);
        return new Reading(PortraitFocusStack.detail(proxy, width, x, y, radius), dark <= .05 * n, clipped <= .02 * n);
    }

    /** Prefer photons in the shadows, avoid saturated channels, and suppress out-of-focus samples. */
    private static double weight(int pixel, double detail) {
        int peak = pixel >>> 24;
        double usable = Math.min(1, Math.min(peak / 94., (255 - peak) / 28.));
        // A long sweep can contain many slightly softer versions of a sharp
        // patch. Keep their combined weight from washing out the focus peak.
        double focus = (Math.min(120, detail) + 1) / 32;
        double fourth = focus * focus * focus * focus;
        return (.00001 + usable * usable) * fourth * fourth;
    }

    /** Stream registered tiles into one native RGB16 raster and one float per pixel. */
    static final class Blend {
        final BufferedImage image;
        final float[] weights;
        final BufferedImage anchor;
        final BufferedImage normalizedAnchor;
        long shadows, lifted;

        Blend(BufferedImage anchor, PortraitExposure base) {
            this.anchor = anchor;
            normalizedAnchor = base.normal;
            image = PortraitSamples.create(anchor.getWidth(), anchor.getHeight());
            image.getRaster().setRect(normalizedAnchor.getRaster());
            weights = new float[base.proxy.length];
        }

        void add(PortraitExposure source, int x, int y, int dx, int dy, int radius, double detail, boolean base) {
            var out = image.getRaster();
            var in = source.normal.getRaster();
            int width = image.getWidth();
            for (int j = 1 - radius; j < radius; j++) {
                for (int i = 1 - radius; i < radius; i++) {
                    int px = x + i, py = y + j;
                    int k = py * width + px, other = k + dy * width + dx;
                    double tent = (1 - Math.abs(i) / (double) radius) * (1 - Math.abs(j) / (double) radius);
                    int pixel = source.proxy[other];
                    // Do not admit clipped donors, even if a clipping edge scored highly.
                    if (!base && ((pixel >>> 24) >= 254 || (pixel >>> 24) <= 2)) continue;
                    double w = tent * weight(pixel, detail);
                    weights[k] += (float) w;
                    if (base) continue;
                    double fraction = w / weights[k];
                    for (int c = 0; c < 3; c++) {
                        int initial = out.getSample(px, py, c);
                        int sample = in.getSample(px + dx, py + dy, c);
                        out.setSample(px, py, c, initial + (int) Math.round(fraction * (sample - initial)));
                    }
                }
            }
        }

        void restoreBorder(int x, int y, double mask) {
            // The complete reference gets the same display transform. Applying
            // an EV change only to the head leaves an artificial bright outline.
            if (mask < 1 && weights[y * image.getWidth() + x] > 0) {
                var out = image.getRaster();
                for (int c = 0; c < 3; c++) {
                    int original = normalizedAnchor.getRaster().getSample(x, y, c);
                    int result = out.getSample(x, y, c);
                    out.setSample(x, y, c, original + (int) Math.round(mask * (result - original)));
                }
            }
            if (mask >= .5) {
                int level = grey(anchor.getRGB(x, y));
                if (level < 48) {
                    shadows++;
                    if (grey(image.getRGB(x, y)) > level) lifted++;
                }
            }
        }
    }
}
