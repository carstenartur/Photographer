// Offline analysis only. Compile on the classpath with regelsuche-math-algorithms 0.5.5.
// Use its package to access the internal centered solver without a runtime dependency.
package de.regelsuche.math.algorithms.scientific;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;

public final class GalleryFit {
    private GalleryFit() {}

    // One retained correspondence per line: rawX rawY jpegX jpegY on a 1200 x 800 grid.
    public static void main(String[] args) throws Exception {
        for (String file : args) {
            double[][] points;
            try (var lines = Files.lines(Path.of(file))) {
                points = lines.map(s -> Arrays.stream(s.strip().split("\\s+"))
                        .mapToDouble(Double::parseDouble).toArray()).toArray(double[][]::new);
            }
            double[] transform = new double[4];
            for (int axis = 0; axis < 2; axis++) {
                final int j = axis;
                double[] x = Arrays.stream(points).mapToDouble(p -> p[j]).toArray();
                double[] y = Arrays.stream(points).mapToDouble(p -> p[j+2]).toArray();
                double slope = CenteredLeastSquares.solve(new double[][]{x},y)[0];
                transform[j] = slope;
                transform[j+2] = Arrays.stream(points).mapToDouble(p -> p[j+2]-slope*p[j])
                        .average().orElseThrow() / (j == 0 ? 1200 : 800);
            }
            System.out.println(file + " " + Arrays.toString(transform));
        }
    }
}
