package com.photographer.focusstack.analysis.service;

import de.regelsuche.measurement.MinimumCover;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.List;
import java.util.stream.IntStream;

/** Optional post-capture selection. Coordinates refer to the unwarped, developed image. */
public record FocusRegions(int columns, int rows, List<Integer> tiles) {
    public FocusRegions {
        if (columns < 1 || columns > 64 || rows < 1 || rows > 64 || tiles.isEmpty() || tiles.size() > 32) {
            throw new IllegalArgumentException("Choose 1 to 32 tiles on a grid of up to 64 by 64");
        }
        for (Integer tile : tiles) {
            if (tile == null || tile < 0 || tile >= columns * rows) {
                throw new IllegalArgumentException("Focus tile outside grid");
            }
        }
        tiles = tiles.stream().distinct().sorted().toList();
    }

    public static FocusRegions parse(List<Integer> grid) {
        if (grid == null) return null;
        if (grid.size() < 3 || grid.get(0) == null || grid.get(1) == null) {
            throw new IllegalArgumentException("Supply columns, rows and at least one tile for sml");
        }
        return new FocusRegions(grid.get(0), grid.get(1), grid.subList(2, grid.size()));
    }

    public enum Status { REDUCED, ALL, UNRESOLVED, SEARCH_LIMIT }
    public record Selection(Status status, List<Integer> indices) {}

    /** One row per exposure. Use exactly the pilot's rise and near-peak criteria. */
    Selection select(double[][] scores) {
        var all = IntStream.range(0, scores.length).boxed().toList();
        var passes = new ArrayList<BitSet>();
        for (int i = 0; i < scores.length; i++) passes.add(new BitSet());
        var required = new BitSet();
        for (int d = 0; d < tiles.size(); d++) {
            double low = Double.POSITIVE_INFINITY, high = -1, base = 0;
            for (double[] row : scores) {
                low = Math.min(low, row[d]);
                if (row[d] > high) {
                    high = row[d];
                    base = low;
                }
            }
            // An initial maximum has no preceding rise. Keep everything if any detail lacks evidence.
            if (high - base < Math.max(.25, .20 * base)) return new Selection(Status.UNRESOLVED, all);
            required.set(d);
            for (int i = 0; i < scores.length; i++) {
                if (scores[i][d] >= high - .1 * (high - base)) passes.get(i).set(d);
            }
        }
        var result = MinimumCover.solve(required, passes, 10_000, false, units -> {});
        if (result.status() != MinimumCover.Status.MINIMUM) {
            return new Selection(result.status() == MinimumCover.Status.SEARCH_LIMIT
                    ? Status.SEARCH_LIMIT : Status.UNRESOLVED, all);
        }
        var selected = result.selected().stream().sorted().toList();
        return new Selection(selected.size() == scores.length ? Status.ALL : Status.REDUCED, selected);
    }

    double[] measure(BufferedImage image) {
        int width = image.getWidth(), height = image.getHeight();
        if (width / columns < 8 || height / rows < 8 || Math.ceilDiv(width, columns) > 65_536) {
            throw new IllegalArgumentException("Use focus tiles at least 8 by 8 and at most 65536 pixels wide");
        }
        var lines = new double[3][Math.ceilDiv(width, columns)];
        double[] scores = new double[tiles.size()];
        for (int i = 0; i < tiles.size(); i++) {
            int tile = tiles.get(i), x = tile % columns, y = tile / columns;
            int left = (int) ((long) x * width / columns), top = (int) ((long) y * height / rows);
            int right = (int) ((x + 1L) * width / columns), bottom = (int) ((y + 1L) * height / rows);
            scores[i] = sml(image, left, top, right - left, bottom - top, lines);
        }
        return scores;
    }

    // Three rolling luminance rows. Do not mix in gradients from neighbouring tiles.
    private static double sml(BufferedImage image, int left, int top, int width, int height, double[][] lines) {
        double sum = 0;
        for (int y = 0; y < height; y++) {
            double[] c = lines[y % 3];
            for (int x = 0; x < width; x++) {
                int rgb = image.getRGB(left + x, top + y);
                c[x] = .2126 * (rgb >> 16 & 255) + .7152 * (rgb >> 8 & 255) + .0722 * (rgb & 255);
            }
            if (y < 2) continue;
            double[] a = lines[(y + 1) % 3], b = lines[(y + 2) % 3];
            for (int x = 1; x < width - 1; x++) {
                sum += Math.abs(b[x - 1] + b[x + 1] - 2 * b[x]) + Math.abs(a[x] + c[x] - 2 * b[x]);
            }
        }
        return sum / ((width - 2.) * (height - 2.));
    }
}
