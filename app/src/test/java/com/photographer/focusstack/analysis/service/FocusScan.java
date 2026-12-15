package com.photographer.focusstack.analysis.service;

import com.photographer.focusstack.analysis.service.FocusDecisions.Decision;
import com.photographer.focusstack.analysis.service.FocusDecisions.Sampling;
import com.photographer.focusstack.analysis.service.FocusStudy.Box;
import java.awt.image.BufferedImage;
import java.io.ByteArrayInputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.BitSet;
import java.util.EnumMap;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;
import javax.imageio.ImageIO;

/** One chronological pass over the common disk crops. Only masks and regional score curves survive. */
final class FocusScan {
    static final double THRESHOLD = .3;
    private static final List<Integer> BLOCKS = List.of(64, 32, 16);
    private final Map<String, Decision> decisions = new TreeMap<>();
    private final Map<String, Long> elapsed = new TreeMap<>();
    private final Map<FocusMeasures, double[][]> scores = new EnumMap<>(FocusMeasures.class);
    private final ImageJProcessor processor = new ImageJProcessor();

    record Result(Map<String, Decision> decisions, Map<String, Long> analysisNs,
                  Map<FocusMeasures, double[][]> scores, double[][] diagonal) {}

    static int[] indices(FocusBenchmarkPlan plan, int block) {
        int columns = Math.ceilDiv(plan.crop().width(), block);
        var required = new BitSet();
        for (Box b : plan.regions()) {
            for (int row = b.y() / block; row < Math.ceilDiv(b.y() + b.height(), block); row++) {
                required.set(row * columns + b.x() / block,
                        row * columns + Math.ceilDiv(b.x() + b.width(), block));
            }
        }
        return required.stream().toArray();
    }

    private BitSet tiles(byte[] png, int block, int[] required) {
        var grid = processor.coverageMap(png, block).map();
        var passes = new BitSet();
        for (int j = 0; j < required.length; j++) {
            int tile = required[j];
            if (grid.scores()[tile / grid.width()][tile % grid.width()] >= THRESHOLD) passes.set(j);
        }
        return passes;
    }

    Result measure(FocusBenchmarkPlan plan, Path images) throws Exception {
        int count = plan.frames().size();
        double[][] diagonal = new double[count][plan.regions().size()];
        var target = new TreeMap<Integer, int[]>();
        var masks = new TreeMap<Integer, List<BitSet>>();
        for (int block : BLOCKS) {
            target.put(block, indices(plan, block));
            masks.put(block, new ArrayList<>());
        }
        for (var op : FocusMeasures.values()) scores.put(op, new double[count][plan.regions().size()]);
        long preparation = 0, read = 0;
        for (int i = 0; i < count; i++) {
            long load = System.nanoTime();
            byte[] png = Files.readAllBytes(FocusBenchmarkPlan.image(images, i));
            read += System.nanoTime() - load;
            for (int block : BLOCKS) {
                long start = System.nanoTime();
                masks.get(block).add(tiles(png, block, target.get(block)));
                elapsed.merge("TILE_" + block, System.nanoTime() - start, Long::sum);
            }
            long start = System.nanoTime();
            BufferedImage image = ImageIO.read(new ByteArrayInputStream(png));
            var patches = plan.regions().stream().map(b -> FocusMeasures.luma(image, b)).toList();
            preparation += System.nanoTime() - start;
            for (int d = 0; d < patches.size(); d++) diagonal[i][d] = FocusMeasures.diagonal(patches.get(d));
            for (var op : FocusMeasures.values()) {
                start = System.nanoTime();
                double[] row = scores.get(op)[i];
                for (int d = 0; d < patches.size(); d++) row[d] = op.score(patches.get(d));
                elapsed.merge(op.name(), System.nanoTime() - start, Long::sum);
            }
        }
        for (int block : BLOCKS) {
            long start = System.nanoTime();
            String key = "TILE_" + block;
            decisions.put(key, FocusDecisions.tiles(target.get(block).length, masks.get(block)));
            elapsed.merge(key, read + (System.nanoTime() - start), Long::sum);
        }
        for (var op : FocusMeasures.values()) {
            long scan = read + elapsed.get(op.name()) + preparation;
            solve(op.name(), op, Sampling.EVERY, scan);
            if (op == FocusMeasures.SML) {
                long start = System.nanoTime();
                decisions.put("SML_BRACKET", FocusDecisions.bracket(scores.get(op)));
                elapsed.put("SML_BRACKET", scan + (System.nanoTime() - start));
                solve("SML_STRIDE_FOUR", op, Sampling.STRIDE_FOUR, scan);
                solve("SML_ADAPTIVE_STEP", op, Sampling.ADAPTIVE, scan);
            }
        }
        return new Result(decisions, elapsed, scores, diagonal);
    }

    private void solve(String key, FocusMeasures op, Sampling sampling, long scan) {
        long start = System.nanoTime();
        decisions.put(key, FocusDecisions.curves(scores.get(op), sampling));
        elapsed.put(key, scan + (System.nanoTime() - start));
    }
}
