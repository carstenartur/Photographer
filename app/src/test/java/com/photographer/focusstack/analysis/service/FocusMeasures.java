package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.analysis.service.FocusStudy.Box;
import java.awt.image.BufferedImage;

/** Operators on the exact requested pixels, with no samples crossing a region edge. */
enum FocusMeasures {
    LAPLACIAN, SML, TENENGRAD, HAAR, ADAPTIVE_SML, PREVIEW_SML, PREVIEW_TENENGRAD;

    static double[][] luma(BufferedImage image, Box b) {
        double[][] f = new double[b.height()][b.width()];
        for (int y = 0; y < f.length; y++) {
            for (int x = 0; x < f[y].length; x++) {
                int rgb = image.getRGB(b.x() + x, b.y() + y);
                f[y][x] = .2126 * (rgb >> 16 & 255) + .7152 * (rgb >> 8 & 255) + .0722 * (rgb & 255);
            }
        }
        return f;
    }

    double score(double[][] f) {
        return switch (this) {
            case PREVIEW_TENENGRAD -> f.length < 12 || f[0].length < 12 ? 0 : TENENGRAD.score(half(half(f)));
            case PREVIEW_SML -> SML.score(half(f));
            case HAAR -> (detailEnergy(f) + detailEnergy(half(f))) / 2;
            case ADAPTIVE_SML -> adaptive(f, 0, 0, f[0].length, f.length);
            default -> spatial(f, 0, 0, f[0].length, f.length);
        };
    }

    private double spatial(double[][] f, int x0, int y0, int width, int height) {
        double sum = 0, squares = 0;
        for (int y = y0 + 1; y < y0 + height - 1; y++) {
            double[] a = f[y - 1], b = f[y], c = f[y + 1];
            for (int x = x0 + 1; x < x0 + width - 1; x++) {
                if (this == TENENGRAD) {
                    double gx = a[x + 1] + 2 * b[x + 1] + c[x + 1] - a[x - 1] - 2 * b[x - 1] - c[x - 1];
                    double gy = c[x - 1] + 2 * c[x] + c[x + 1] - a[x - 1] - 2 * a[x] - a[x + 1];
                    squares += (gx * gx + gy * gy) / 16;
                } else {
                    double xx = b[x - 1] + b[x + 1] - 2 * b[x];
                    double yy = a[x] + c[x] - 2 * b[x];
                    if (this == LAPLACIAN) {
                        sum += xx + yy;
                        squares += (xx + yy) * (xx + yy);
                    } else {
                        sum += Math.abs(xx) + Math.abs(yy);
                    }
                }
            }
        }
        double n = (width - 2.) * (height - 2.);
        if (this == SML) return sum / n;
        return Math.sqrt(Math.max(0, squares / n - (sum / n) * (sum / n)));
    }

    // Follow a localized concentration of texture while keeping at least 16x16 pixels per child.
    private static double adaptive(double[][] f, int x, int y, int w, int h) {
        double parent = SML.spatial(f, x, y, w, h);
        if (w < 32 || h < 32) return parent;
        double best = parent;
        int bx = 0, by = 0, bw = 0, bh = 0;
        for (int j = 0; j < 2; j++) {
            for (int i = 0; i < 2; i++) {
                int left = x + i * (w / 2), top = y + j * (h / 2);
                int width = i == 0 ? w / 2 : w - w / 2, height = j == 0 ? h / 2 : h - h / 2;
                double child = SML.spatial(f, left, top, width, height);
                if (child > best) {
                    best = child;
                    bx = left;
                    by = top;
                    bw = width;
                    bh = height;
                }
            }
        }
        return best > 1.25 * parent ? adaptive(f, bx, by, bw, bh) : parent;
    }

    private static double[][] half(double[][] f) {
        double[][] next = new double[f.length / 2][f[0].length / 2];
        for (int y = 0; y < next.length; y++) {
            for (int x = 0; x < next[y].length; x++) {
                int i = x * 2, j = y * 2;
                next[y][x] = (f[j][i] + f[j][i + 1] + f[j + 1][i] + f[j + 1][i + 1]) / 4;
            }
        }
        return next;
    }

    /** Median absolute diagonal Haar response. Texture as well as noise can contribute. */
    static double diagonal(double[][] f) {
        double[] a = new double[(f.length / 2) * (f[0].length / 2)];
        int i = 0;
        for (int y = 1; y < f.length; y += 2) {
            for (int x = 1; x < f[y].length; x += 2) {
                a[i++] = Math.abs(f[y - 1][x - 1] - f[y - 1][x] - f[y][x - 1] + f[y][x]);
            }
        }
        java.util.Arrays.sort(a);
        return (a[(a.length - 1) / 2] + a[a.length / 2]) / 2;
    }

    private static double detailEnergy(double[][] f) {
        double sum = 0;
        for (int y = 1; y < f.length; y += 2) {
            for (int x = 1; x < f[y].length; x += 2) {
                double a = f[y - 1][x - 1], b = f[y - 1][x], c = f[y][x - 1], d = f[y][x];
                double h = a - b + c - d, v = a + b - c - d, diag = a - b - c + d;
                sum += h * h + v * v + diag * diag;
            }
        }
        return Math.sqrt(sum / (f.length / 2) / (f[0].length / 2)) / 2;
    }
}
