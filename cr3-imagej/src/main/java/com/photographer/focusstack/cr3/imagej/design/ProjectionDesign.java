package com.photographer.focusstack.cr3.imagej.design;

import java.io.IOException;
import java.io.Writer;
import java.util.*;

/** Exact unit-cost selection of discrete line-sum observations on bounded binary grids. */
public final class ProjectionDesign {
    public static final long DEFAULT_WORK = 100_000_000;
    private static final int MAX_CANDIDATES = 512;

    /** Canonical primitive direction. A line consists of cells with dx*y - dy*x = offset. */
    public record Direction(int dx, int dy) {
        public Direction {
            if (dx < 0 || dx == 0 && dy <= 0 || gcd(dx, Math.abs((long)dy)) != 1)
                throw new IllegalArgumentException("Use primitive dx:dy with dx>0, or 0:1");
        }
        private static long gcd(long x, long y) {
            while (y != 0) { long r=x%y; x=y; y=r; }
            return x;
        }
        public long offset(int x,int y) { return (long)dx*y-(long)dy*x; }
    }
    public record Line(Direction direction, long offset) {
        public Line { Objects.requireNonNull(direction); }
        public String label() { return "line_"+direction.dx+"_"+direction.dy+"_"+offset; }
    }
    public record Alias(long first, long second) {}

    public static final class Plan {
        private final List<Long> candidates;
        private final List<Line> lines;
        private final long[] masks;
        private final List<Line> selected;
        private final long optimalPlanCount;
        private final Optional<Alias> fullAlias;

        private Plan(List<Long> candidates,List<Line> lines,long[] masks,List<Line> selected,long count,Alias alias) {
            this.candidates=List.copyOf(candidates);
            this.lines=List.copyOf(lines);
            this.masks=masks;
            this.selected=List.copyOf(selected);
            this.optimalPlanCount=count;
            this.fullAlias=Optional.ofNullable(alias);
        }
        public List<Long> candidates() { return candidates; }
        public List<Line> lines() { return lines; }
        public List<Line> selected() { return selected; }
        public long optimalPlanCount() { return optimalPlanCount; }
        /** When present, even measuring every allowed line cannot distinguish these two masks. */
        public Optional<Alias> fullAlias() { return fullAlias; }

        public void writeTable(Writer out) throws IOException {
            out.write("id\tclass\tbaseline");
            for (Line line:lines) out.write("\t"+line.label());
            out.write("\n");
            for (long candidate:candidates) {
                String id=Long.toUnsignedString(candidate,16);
                out.write(id+"\t"+id+"\t");
                for (long mask:masks) out.write("\t"+Long.bitCount(candidate&mask));
                out.write("\n");
            }
        }
    }

    private ProjectionDesign() {}

    public static Plan solve(int[] rows,int[] columns,List<Direction> allowed,Map<Line,Integer> observed,
                             int minimumCells,long maximumWork) {
        int height=rows.length, width=columns.length;
        if (height<1 || width<1 || (long)height*width>63 || minimumCells<1)
            throw new IllegalArgumentException("Use a binary grid of 1 to 63 cells and a positive minimum line length");
        validateMargins(rows,columns);
        var work=new DesignWork(maximumWork);
        var observedMasks=new long[observed.size()];
        var observedValues=new int[observed.size()];
        int index=0;
        for (var observation:observed.entrySet()) {
            long mask=mask(observation.getKey(),width,height);
            int value=observation.getValue();
            if(mask==0 || value<0 || value>Long.bitCount(mask)) throw new IllegalArgumentException("Invalid observed line sum");
            observedMasks[index]=mask; observedValues[index++]=value;
        }
        var catalog=new ArrayList<Long>();
        enumerate(0,0,rows[0],0,width,rows.clone(),columns.clone(),observedMasks,observedValues,catalog,work);
        if(catalog.isEmpty()) throw new IllegalArgumentException("No binary image satisfies the supplied observations");
        var lineMasks=new LinkedHashMap<Line,Long>();
        for(Direction d:new LinkedHashSet<>(allowed)) {
            Map<Long,Long> offsets=new TreeMap<>();
            for(int y=0;y<height;y++) for(int x=0;x<width;x++) {
                work.spend(1);
                offsets.merge(d.offset(x,y),1L<<(y*width+x),(a,b)->a|b);
            }
            for(var e:offsets.entrySet()) if(Long.bitCount(e.getValue())>=minimumCells)
                lineMasks.put(new Line(d,e.getKey()),e.getValue());
        }
        if(lineMasks.size()>256) throw new IllegalStateException("At most 256 allowed lines per search");
        var lines=List.copyOf(lineMasks.keySet());
        long[] masks=lineMasks.values().stream().mapToLong(Long::longValue).toArray();
        return select(catalog,lines,masks,work);
    }

    private static void validateMargins(int[] rows,int[] columns) {
        int sr=0, sc=0;
        for(int v:rows) {
            if(v<0 || v>columns.length) throw new IllegalArgumentException("Invalid row margin");
            sr+=v;
        }
        for(int v:columns) {
            if(v<0 || v>rows.length) throw new IllegalArgumentException("Invalid column margin");
            sc+=v;
        }
        if(sr!=sc) throw new IllegalArgumentException("Row and column totals differ");
    }

    private static long mask(Line line,int width,int height) {
        long result=0;
        for(int y=0;y<height;y++) for(int x=0;x<width;x++)
            if(line.direction.offset(x,y)==line.offset) result |= 1L<<(y*width+x);
        return result;
    }

    private static void enumerate(int y,int x,int needed,long bitmap,int w,int[] rows,int[] rest,
                                  long[] known,int[] values,List<Long> catalog,DesignWork work) {
        work.spend(1);
        if(x==w) {
            if(needed!=0) return;
            if(y+1<rows.length) enumerate(y+1,0,rows[y+1],bitmap,w,rows,rest,known,values,catalog,work);
            else {
                work.spend(known.length);
                for(int i=0;i<known.length;i++) if(Long.bitCount(bitmap&known[i])!=values[i]) return;
                if(catalog.size()>=MAX_CANDIDATES) throw new IllegalStateException("More than 512 compatible images");
                catalog.add(bitmap);
            }
            return;
        }
        if(needed<=w-x-1 && rest[x]<=rows.length-y-1)
            enumerate(y,x+1,needed,bitmap,w,rows,rest,known,values,catalog,work);
        if(needed>0 && rest[x]>0) {
            rest[x]--;
            enumerate(y,x+1,needed-1,bitmap|(1L<<(y*w+x)),w,rows,rest,known,values,catalog,work);
            rest[x]++;
        }
    }

    private static Plan select(List<Long> catalog,List<Line> lines,long[] masks,DesignWork work) {
        int pairCount=catalog.size()*(catalog.size()-1)/2;
        var unresolved=new BitSet(pairCount);
        unresolved.set(0,pairCount);
        var separated=new BitSet[lines.size()];
        for(int p=0;p<lines.size();p++) separated[p]=new BitSet(pairCount);
        int pair=0;
        for(int a=0;a<catalog.size();a++) for(int b=0;b<a;b++,pair++) {
            work.spend(1L+lines.size());
            boolean any=false;
            for(int p=0;p<lines.size();p++) {
                if(Long.bitCount(catalog.get(a)&masks[p])!=Long.bitCount(catalog.get(b)&masks[p])) {
                    separated[p].set(pair);
                    any=true;
                }
            }
            if(!any) return new Plan(catalog,lines,masks,List.of(),0,new Alias(catalog.get(a),catalog.get(b)));
        }
        var search=new CoverSearch(separated,work);
        for(int size=0;size<=lines.size();size++) {
            search.visit(0,0,new int[size],unresolved);
            if(search.first!=null) {
                var chosen=Arrays.stream(search.first).mapToObj(lines::get).toList();
                return new Plan(catalog,lines,masks,chosen,search.count,null);
            }
        }
        throw new IllegalStateException("Failed to resolve a separable catalogue");
    }

    private static final class CoverSearch {
        final BitSet[] separated;
        final DesignWork work;
        int[] first;
        long count;
        CoverSearch(BitSet[] separated,DesignWork work) { this.separated=separated; this.work=work; }
        void visit(int start,int depth,int[] chosen,BitSet unresolved) {
            work.spend(1);
            if(depth==chosen.length) {
                if(unresolved.isEmpty()) {
                    if(first==null) first=chosen.clone();
                    count=Math.incrementExact(count);
                }
                return;
            }
            int last=separated.length-(chosen.length-depth);
            for(int p=start;p<=last;p++) {
                work.spend(1L+unresolved.length()/64);
                if(!unresolved.intersects(separated[p])) continue;
                var next=(BitSet)unresolved.clone();
                next.andNot(separated[p]);
                chosen[depth]=p;
                visit(p+1,depth+1,chosen,next);
            }
        }
    }
}
