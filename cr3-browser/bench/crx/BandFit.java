package de.regelsuche.math.algorithms.scientific;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.LinkedHashMap;
import java.util.List;

/** Normalize by capture, fit work per band plus live rows, then evaluate tested sizes. */
public final class BandFit {
    private BandFit() {}

    public static void main(String[] args) throws Exception {
        var lines = Files.readAllLines(Path.of(args[0]));
        for (String engine : List.of("java", "node")) {
            var groups = new LinkedHashMap<String, List<double[]>>();
            for (String line : lines) {
                String[] fields = line.split(" ");
                if (fields[0].equals(engine)) {
                    groups.computeIfAbsent(fields[1], k -> new ArrayList<>())
                            .add(new double[]{Double.parseDouble(fields[2]),Double.parseDouble(fields[3])});
                }
            }
            int size = groups.values().stream().mapToInt(List::size).sum();
            double[][] x = new double[2][size];
            double[] y = new double[size];
            int i = 0;
            for (var group : groups.values()) {
                double mean = group.stream().mapToDouble(pair -> pair[1]).average().orElseThrow();
                for (var pair : group) {
                    x[0][i] = pair[0];
                    x[1][i] = 1 / pair[0];
                    y[i++] = pair[1] / mean;
                }
            }
            if (size == 0) continue;
            // The solver centres its columns in place. Keep the candidate sizes in original units.
            int[] sizes = Arrays.stream(x[0]).mapToInt(v -> (int) v).distinct().sorted().toArray();
            if (sizes.length < 3 || sizes[0] <= 0) throw new IllegalArgumentException("Need three positive sizes");
            double[] fit = CenteredLeastSquares.solve(x,y);
            double best = Double.POSITIVE_INFINITY;
            int choice = 0;
            for (int rows : sizes) {
                double cost = fit[0]*rows + fit[1]/rows;
                if (cost < best) {
                    best = cost;
                    choice = rows;
                }
            }
            System.out.println(engine+" rows="+choice+" linear="+fit[0]+" reciprocal="+fit[1]);
        }
    }
}
