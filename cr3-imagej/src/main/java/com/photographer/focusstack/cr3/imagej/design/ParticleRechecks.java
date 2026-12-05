package com.photographer.focusstack.cr3.imagej.design;

import ij.process.ColorProcessor;
import ij.process.ImageProcessor;
import java.io.IOException;
import java.io.Writer;
import java.math.BigInteger;
import java.util.*;

/** Counts connected foreground on a scalar plane and designs exact, fixed binary pixel rechecks. */
public final class ParticleRechecks {
    public static final long DEFAULT_WORK = 250_000_000;
    private static final int BACKGROUND = -1, FOREGROUND = -2;

    public record Pixel(int x, int y) {
        String label() { return "p_" + x + "_" + y; }
    }

    /** Flip only pixel in both assignments. Other groups use the all-dark assignment. */
    public record Witness(Pixel pixel, List<Pixel> brightBefore, int countBefore, int countAfter) {
        public Witness { brightBefore = List.copyOf(brightBefore); }
    }

    private record Group(int[] variables, int[] deltas) {
        int mask(BitSet observed) {
            int mask = 0;
            for (int j = 0; j < variables.length; j++) if (observed.get(variables[j])) mask |= 1 << j;
            return mask;
        }
    }

    public static final class Plan {
        private final int fixedCount;
        private final List<Pixel> unknown;
        private final List<Witness> required;
        private final List<Group> groups;

        private Plan(int fixedCount, List<Pixel> unknown, List<Witness> required, List<Group> groups) {
            this.fixedCount = fixedCount;
            this.unknown = List.copyOf(unknown);
            this.required = List.copyOf(required);
            this.groups = List.copyOf(groups);
        }

        public List<Pixel> uncertain() { return unknown; }
        public List<Witness> required() { return required; }

        /** All required pixels must be supplied. Other uncertain pixels may be omitted. */
        public int countAfterRecheck(Map<Pixel, Boolean> readings) {
            for (Witness witness : required)
                if (readings.get(witness.pixel()) == null)
                    throw new IllegalArgumentException("Missing required recheck at " + witness.pixel());
            var bits = new BitSet(unknown.size());
            for (int i = 0; i < unknown.size(); i++) if (Boolean.TRUE.equals(readings.get(unknown.get(i)))) bits.set(i);
            return count(bits);
        }

        private int count(BitSet bits) {
            int count = fixedCount;
            for (Group group : groups) count += group.deltas[group.mask(bits)];
            return count;
        }

        /** Exact frequencies over the full Cartesian family, including disconnected uncertainty groups. */
        public Map<Integer, BigInteger> histogram(long maximumWork) {
            var work = new DesignWork(maximumWork);
            Map<Integer, BigInteger> totals = Map.of(fixedCount, BigInteger.ONE);
            for (Group group : groups) {
                var deltas = new TreeMap<Integer, BigInteger>();
                work.spend(group.deltas.length);
                for (int delta : group.deltas) deltas.merge(delta, BigInteger.ONE, BigInteger::add);
                work.spend((long) totals.size() * deltas.size());
                var next = new TreeMap<Integer, BigInteger>();
                for (var a : totals.entrySet()) for (var b : deltas.entrySet())
                    next.merge(a.getKey()+b.getKey(), a.getValue().multiply(b.getValue()), BigInteger::add);
                totals = next;
            }
            return Collections.unmodifiableMap(totals);
        }

        /** Regelsuche measurement-table format, with uncertainty bits as unit-cost probes. */
        public void writeTable(Writer out, long maximumRows) throws IOException {
            if (maximumRows < 1 || unknown.size() >= 63 || (1L << unknown.size()) > maximumRows)
                throw new IllegalStateException("Too many masks for the requested table export");
            out.write("id\tclass\tbaseline");
            for (Pixel p : unknown) out.write("\t"+p.label());
            out.write("\n");
            for (long state = 0; state < (1L << unknown.size()); state++) {
                if (Thread.currentThread().isInterrupted()) throw new IOException("Export interrupted");
                var bits = BitSet.valueOf(new long[]{state});
                out.write(state+"\t"+count(bits)+"\t");
                for (int p = 0; p < unknown.size(); p++) out.write(bits.get(p) ? "\t1" : "\t0");
                out.write("\n");
            }
        }
    }

    private ParticleRechecks() {}

    /** Each sample has the independent interval value ± error, and is foreground iff value > threshold. */
    public static Plan analyze(ImageProcessor plane, double threshold, double error, boolean diagonals, long maximumWork) {
        if (plane instanceof ColorProcessor || !Double.isFinite(threshold) || !Double.isFinite(error) || error < 0)
            throw new IllegalArgumentException("Use a scalar image, a finite threshold and a nonnegative finite error");
        var work = new DesignWork(maximumWork);
        int width = plane.getWidth(), height = plane.getHeight();
        int area = Math.multiplyExact(width, height);
        work.spend(area);
        var labels = new int[area];
        var pixels = new ArrayList<Pixel>();
        for (int i = 0; i < area; i++) {
            double v = plane.getf(i);
            if (!Double.isFinite(v)) throw new IllegalArgumentException("Nonfinite image sample at index "+i);
            if (v - error > threshold) labels[i] = FOREGROUND;
            else if (v + error <= threshold) labels[i] = BACKGROUND;
            else {
                if (pixels.size() >= 100_000) throw new IllegalStateException("More than 100,000 uncertain pixels");
                labels[i] = -3-pixels.size();
                pixels.add(new Pixel(i%width, i/width));
            }
        }
        int[] neighbors = new int[8];
        int fixed = labelFixed(labels, width, height, diagonals, neighbors, work);
        var components = new Components(Math.addExact(fixed, pixels.size()));
        var adjacent = new int[pixels.size()][];
        for (int v=0; v<pixels.size(); v++) {
            work.spend(9);
            Pixel p = pixels.get(v);
            int n = neighbors(p.y*width+p.x, width, height, diagonals, neighbors);
            var ids = new int[n];
            int used = 0;
            for (int j=0; j<n; j++) {
                int label = labels[neighbors[j]];
                if (label == BACKGROUND) continue;
                int id = label < 0 ? fixed-3-label : label;
                components.join(fixed+v, id);
                ids[used++] = id;
            }
            adjacent[v] = Arrays.copyOf(ids, used);
        }
        var members = new LinkedHashMap<Integer,List<Integer>>();
        for (int v=0; v<pixels.size(); v++)
            members.computeIfAbsent(components.root(fixed+v), key -> new ArrayList<>()).add(v);
        var groups = new ArrayList<Group>();
        var required = new ArrayList<Witness>();
        for (List<Integer> indices : members.values()) {
            Group group = evaluateGroup(indices, fixed, adjacent, work);
            groups.add(group);
            findEssential(group, fixed, pixels, required, work);
        }
        return new Plan(fixed, pixels, required, groups);
    }

    private static int neighbors(int index, int w, int h, boolean diagonals, int[] out) {
        int x = index%w, y=index/w, n=0;
        for (int dy=-1;dy<=1;dy++) for (int dx=-1;dx<=1;dx++) {
            if (dx==0 && dy==0 || !diagonals && dx!=0 && dy!=0) continue;
            if (x+dx>=0 && x+dx<w && y+dy>=0 && y+dy<h) out[n++]=(y+dy)*w+x+dx;
        }
        return n;
    }

    private static int labelFixed(int[] labels, int w, int h, boolean diagonal, int[] adjacent, DesignWork work) {
        int count=0;
        var queue = new int[labels.length];
        for (int i=0;i<labels.length;i++) if (labels[i]==FOREGROUND) {
            int head=0, tail=1;
            queue[0]=i;
            labels[i]=count;
            while(head<tail) {
                work.spend(1);
                int n=neighbors(queue[head++],w,h,diagonal,adjacent);
                for(int j=0;j<n;j++) if(labels[adjacent[j]]==FOREGROUND) {
                    labels[adjacent[j]]=count;
                    queue[tail++]=adjacent[j];
                }
            }
            count++;
        }
        return count;
    }

    private static Group evaluateGroup(List<Integer> members, int fixed, int[][] adjacent, DesignWork work) {
        int k=members.size();
        if (k>20) throw new IllegalStateException("A connected uncertainty group exceeds the 20-pixel exact limit");
        var local = new HashMap<Integer,Integer>();
        for(int j=0;j<k;j++) local.put(fixed+members.get(j),j);
        int[][] edges = new int[k][];
        for(int j=0;j<k;j++) {
            int[] neighbors=adjacent[members.get(j)];
            int[] targets=new int[neighbors.length];
            int used=0;
            for(int id:neighbors) {
                int target=local.computeIfAbsent(id, unused->local.size());
                if(target>=k || target<j) targets[used++]=target;
            }
            edges[j]=Arrays.copyOf(targets,used);
        }
        var dsu=new Components(local.size());
        var deltas=new int[1<<k];
        for(int mask=1;mask<deltas.length;mask++) {
            work.spend(1L+local.size()+8L*k);
            dsu.reset();
            int delta=Integer.bitCount(mask);
            for(int j=0;j<k;j++) if((mask & (1<<j))!=0) {
                for(int target:edges[j]) if((target>=k || (mask & (1<<target))!=0) && dsu.join(j,target)) delta--;
            }
            deltas[mask]=delta;
        }
        return new Group(members.stream().mapToInt(Integer::intValue).toArray(),deltas);
    }

    private static void findEssential(Group group, int base, List<Pixel> pixels, List<Witness> witnesses, DesignWork work) {
        for(int j=0;j<group.variables.length;j++) {
            int bit=1<<j;
            for(int before=0;before<group.deltas.length;before++) {
                work.spend(1);
                if((before&bit)!=0 || group.deltas[before]==group.deltas[before|bit]) continue;
                var bright=new ArrayList<Pixel>();
                for(int i=0;i<group.variables.length;i++) if((before&(1<<i))!=0) bright.add(pixels.get(group.variables[i]));
                witnesses.add(new Witness(pixels.get(group.variables[j]), bright, base+group.deltas[before], base+group.deltas[before|bit]));
                break;
            }
        }
    }
}
