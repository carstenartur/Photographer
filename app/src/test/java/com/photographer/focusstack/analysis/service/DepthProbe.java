package com.photographer.focusstack.analysis.service;

import java.awt.image.BufferedImage;
import java.util.List;
import java.util.Random;

/** Opt-in low-contrast simulation. See docs/focus-depth-refocus.md. */
public final class DepthProbe {
  private DepthProbe() {}

  public static void main(String[] args) {
    int w = 240, h = 100;
    for (double noise : new double[] {0, 2, 5, 10}) {
      int valid = 0, all = 0, in = 0;
      double err = 0;
      for (int k = 0; k < 8; k++) {
        var r = new Random(2342 + k);
        int[] texture = r.ints(w * h, 118, 138).toArray();
        var depth = new FocusPlanes(w, h);
        for (int frame = 1; frame <= 5; frame++) {
          var image = new BufferedImage(w, h, BufferedImage.TYPE_INT_RGB);
          for (int y = 0; y < h; y++)
            for (int x = 0; x < w; x++) {
              int radius = Math.abs(frame - (2 + x / 80)), sum = 0, n = 0;
              for (int a = -radius; a <= radius; a++)
                for (int b = -radius; b <= radius; b++)
                  if (a * a + b * b <= radius * radius) {
                    sum += texture[Math.floorMod(y + a, h) * w + Math.floorMod(x + b, w)];
                    n++;
                  }
              int v =
                  (int) Math.clamp(Math.round(sum / (double) n + noise * r.nextGaussian()), 0, 255);
              image.setRGB(x, y, v * 65793);
            }
          depth.add(image);
        }
        var map =
            depth.metricDepth(
                new MetricDepth.Calibration("test", List.of(.8, 1., 1.2, 1.4, 1.6), .01),
                "test",
                .25);
        for (int i = 0; i < w * h; i++) {
          int x = i % w, y = i / w;
          if (x % 80 < 8 || x % 80 >= 72 || y < 8 || y >= 92) continue;
          all++;
          double target = 1. + .2 * (x / 80);
          if (Double.isNaN(map.z()[i])) continue;
          valid++;
          err += Math.abs(target - map.z()[i]);
          if (map.lower()[i] <= target && target <= map.upper()[i]) in++;
        }
      }
      System.out.println(
          noise
              + " "
              + valid
              + "/"
              + all
              + " MAE="
              + err / valid
              + " interval coverage="
              + in / (double) valid);
    }
  }
}
