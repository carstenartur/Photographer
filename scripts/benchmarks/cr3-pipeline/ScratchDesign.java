import de.regelsuche.math.algorithms.planning.ScratchReuse.Access;
import de.regelsuche.math.algorithms.planning.ScratchReuse.Borrower;
import de.regelsuche.sdk.optimization.CancellationToken;
import de.regelsuche.sdk.optimization.OptimizationBudget;
import de.regelsuche.sdk.optimization.ScratchReuseSdk;

import java.util.ArrayList;
import java.util.List;

/** Offline check of write-before-read requirements for the strip kernels. */
public class ScratchDesign {
    public static void main(String[] args) {
        // A cell denotes an entire live range. A partial write must split the range.
        // Java padding remains zero for the lifetime of a row and is never borrowed.
        check("Java halo and rotating interior", 1, List.of(
                new Borrower(List.of(Access.write(0), Access.read(0))),
                new Borrower(List.of(Access.write(0), Access.read(0), Access.read(0)))), List.of());

        // Model one live mirrored row pair at a time. The three workers own
        // disjoint channels. Join before the tone stage and final output copy.
        var rgb = new ArrayList<Access>();
        for (int c = 0; c < 3; c++) rgb.add(Access.write(c));
        for (int c = 0; c < 3; c++) {
            rgb.add(Access.read(c));  // transfer incoming row to the lens ring
            rgb.add(Access.write(c)); // interpolate from the ring
        }
        for (int c = 0; c < 3; c++) rgb.add(Access.read(c));
        var input = new Borrower(List.of(Access.write(0), Access.write(1), Access.write(2),
                Access.read(0), Access.read(1), Access.read(2)));
        check("Wasm compressed input and RGB", 3, List.of(input, new Borrower(rgb)), List.of());
        // Negative control: omitting the incoming red write would expose old file bytes.
        check("missing red write", 3, List.of(input, new Borrower(rgb.subList(1, rgb.size()))), List.of(0));
    }

    private static void check(String name, int cells, List<Borrower> traces, List<Integer> expected) {
        var budget = OptimizationBudget.DEFAULT;
        var token = CancellationToken.NONE;
        var plan = ScratchReuseSdk.search(cells, traces, budget, token).verified().orElseThrow().plan();
        var checked = ScratchReuseSdk.verify(plan, traces, budget, token).verified().orElseThrow();
        if (!checked.plan().resetCells().equals(expected)) throw new AssertionError(plan);
        System.out.println(name + " " + plan);
    }
}
