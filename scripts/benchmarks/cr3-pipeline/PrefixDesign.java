import de.regelsuche.sdk.optimization.MeasurementPlanning;
import java.util.ArrayList;
import java.util.BitSet;

/** Select byte prefixes covering short Rice paths for every width on both runtimes. */
public class PrefixDesign {
    public static void main(String[] args) {
        var required = new BitSet();
        var candidates = new ArrayList<BitSet>();
        var prefixes = new ArrayList<Integer>();
        for (int prefix = 0; prefix < 256; prefix++) {
            var features = new BitSet();
            for (int k = 0; k < 8; k++) {
                int q = Integer.numberOfLeadingZeros(prefix) - 24;
                int length = q + 1 + k;
                int suffix = length > 8 ? 0 : (prefix >>> (8 - length)) & ((1 << k) - 1);
                int category = length > 8 ? 0 : suffix == 0 ? 1 : suffix == (1 << k) - 1 ? 2 : 3;
                features.set(8*k + category);
                if (length == 8) features.set(8*k + 4);
                if (length < 8) features.set(8*k + 5);
            }
            if (candidates.contains(features)) continue;
            prefixes.add(prefix);
            candidates.add(features);
            required.or(features);
        }
        for (int i = candidates.size() - 1; i >= 0; i--) {
            for (var other : candidates) {
                if (other == candidates.get(i)) continue;
                var difference = (BitSet) candidates.get(i).clone();
                difference.andNot(other);
                if (difference.isEmpty()) {
                    candidates.remove(i);
                    prefixes.remove(i);
                    break;
                }
            }
        }
        var result = MeasurementPlanning.minimumCover(required, candidates, 1000000);
        var covered = new BitSet();
        for (int index : result.selected()) covered.or(candidates.get(index));
        if (!covered.equals(required)) throw new AssertionError(result);
        System.out.println(required.cardinality() + " features " + result.status() + " " + result.selected().stream().map(prefixes::get).toList());
    }
}
