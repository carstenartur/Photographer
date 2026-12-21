package de.regelsuche.math.algorithms.scientific;

import java.nio.file.Files;
import java.nio.file.Path;

/** Fit median milliseconds against prefix bits and LUT size, using Regelsuche 0.5.5. */
public final class PrefixFit {
    private PrefixFit() {}

    public static void main(String[] args) throws Exception {
        var lines = Files.readAllLines(Path.of(args[0]));
        double[][] features = new double[2][lines.size()];
        double[] times = new double[lines.size()];
        for (int i=0; i<lines.size(); i++) {
            String[] fields = lines.get(i).split(" ");
            int bits = Integer.parseInt(fields[0]);
            features[0][i] = bits;
            features[1][i] = 1 << bits;
            times[i] = Double.parseDouble(fields[1]);
        }
        double[] fit = CenteredLeastSquares.solve(features,times);
        double best = Double.POSITIVE_INFINITY;
        int choice = 0;
        for (int bits=10; bits<=16; bits++) {
            double cost = fit[0]*bits + fit[1]*(1<<bits);
            if (cost < best) {
                best = cost;
                choice = bits;
            }
        }
        System.out.println("Predicted minimum at " + choice + " bits");
    }
}
