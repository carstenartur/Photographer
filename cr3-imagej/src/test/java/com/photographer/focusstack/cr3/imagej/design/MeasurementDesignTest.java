package com.photographer.focusstack.cr3.imagej.design;

import ij.ImagePlus;
import ij.ImageStack;
import ij.gui.Roi;
import ij.process.*;
import org.junit.jupiter.api.Test;
import java.io.StringWriter;
import java.math.BigInteger;
import java.util.*;
import static org.junit.jupiter.api.Assertions.*;

class MeasurementDesignTest {
    private static final long WORK = 5_000_000;
    private static final ParticleRechecks.Pixel BRIDGE = new ParticleRechecks.Pixel(3,2);
    private static final ParticleRechecks.Pixel ISLAND = new ParticleRechecks.Pixel(7,1);
    private static final List<ProjectionDesign.Direction> DIRECTIONS = List.of(
            new ProjectionDesign.Direction(1,-2),new ProjectionDesign.Direction(1,-1),
            new ProjectionDesign.Direction(1,1),new ProjectionDesign.Direction(1,2));

    @Test void onlyBridgeAndIslandAffectTheCount() throws Exception {
        var image=new ByteProcessor(9,6);
        for(int y:List.of(2,3)) for(int x:List.of(1,2,4,5)) image.set(x,y,180);
        for(var p:List.of(BRIDGE,ISLAND,new ParticleRechecks.Pixel(1,1),new ParticleRechecks.Pixel(2,4),
                new ParticleRechecks.Pixel(4,1),new ParticleRechecks.Pixel(5,4))) image.set(p.x(),p.y(),128);
        for(boolean diagonals:List.of(false,true)) {
            var plan=ParticleRechecks.analyze(image,128,1,diagonals,WORK);
            assertEquals(6,plan.uncertain().size());
            assertEquals(Set.of(BRIDGE,ISLAND),new HashSet<>(plan.required().stream().map(ParticleRechecks.Witness::pixel).toList()));
            assertEquals(Map.of(1,BigInteger.valueOf(16),2,BigInteger.valueOf(32),3,BigInteger.valueOf(16)),plan.histogram(WORK));
            assertEquals(1,plan.countAfterRecheck(Map.of(BRIDGE,true,ISLAND,false)));
            assertEquals(3,plan.countAfterRecheck(Map.of(BRIDGE,false,ISLAND,true)));
            assertThrows(IllegalArgumentException.class,()->plan.countAfterRecheck(Map.of()));
            verifyByFloodFill(image,plan,diagonals);
            var writer=new StringWriter();
            plan.writeTable(writer,64);
            assertEquals(65,writer.toString().lines().count());
            assertTrue(writer.toString().startsWith("id\tclass\tbaseline\tp_"));
            assertThrows(IllegalStateException.class,()->plan.writeTable(new StringWriter(),63));
        }
    }

    @Test void independentUncertaintiesScaleWithoutGlobalEnumeration() {
        var image=new ByteProcessor(99,1);
        for(int x=0;x<99;x+=2) image.set(x,0,128);
        var plan=ParticleRechecks.analyze(image,128,1,false,WORK);
        assertEquals(50,plan.required().size());
        var histogram=plan.histogram(WORK);
        assertEquals(51,histogram.size());
        assertEquals(BigInteger.ONE.shiftLeft(50),histogram.values().stream().reduce(BigInteger.ZERO,BigInteger::add));
    }

    @Test void allMasksOfRandomSmallPlanesAgreeWithImageJFloodFill() {
        var random=new Random(57);
        for(int sample=0;sample<24;sample++) {
            var image=new ByteProcessor(4,4);
            for(int i=0;i<16;i++) image.set(i,random.nextInt(3)==0 ? 128 : random.nextBoolean() ? 180 : 20);
            for(boolean diagonals:List.of(false,true))
                verifyByFloodFill(image,ParticleRechecks.analyze(image,128,1,diagonals,WORK),diagonals);
        }
    }

    private static void verifyByFloodFill(ByteProcessor input,ParticleRechecks.Plan plan,boolean diagonals) {
        int n=plan.uncertain().size();
        var essential=new HashSet<ParticleRechecks.Pixel>();
        int[] counts=new int[1<<n];
        for(int m=0;m<counts.length;m++) {
            var readings=new HashMap<ParticleRechecks.Pixel,Boolean>();
            for(int j=0;j<n;j++) readings.put(plan.uncertain().get(j),(m & (1<<j))!=0);
            counts[m]=count(input,readings,diagonals);
            assertEquals(counts[m],plan.countAfterRecheck(readings));
            for(int j=0;j<n;j++) if((m & (1<<j))!=0 && counts[m]!=counts[m^(1<<j)]) essential.add(plan.uncertain().get(j));
        }
        assertEquals(essential,new HashSet<>(plan.required().stream().map(ParticleRechecks.Witness::pixel).toList()));
        for(var witness:plan.required()) {
            Map<ParticleRechecks.Pixel,Boolean> values=new HashMap<>();
            witness.brightBefore().forEach(p->values.put(p,true));
            assertEquals(witness.countBefore(),count(input,values,diagonals));
            values.put(witness.pixel(),true);
            assertEquals(witness.countAfter(),count(input,values,diagonals));
            assertNotEquals(witness.countBefore(),witness.countAfter());
        }
    }

    private static int count(ByteProcessor input,Map<ParticleRechecks.Pixel,Boolean> readings,boolean diagonal) {
        var ip=input.duplicate();
        readings.forEach((p,on)->ip.set(p.x(),p.y(),on?129:127));
        ip.threshold(128);
        ip.setValue(0);
        var fill=new FloodFiller(ip);
        int result=0;
        for(int y=0;y<ip.getHeight();y++) for(int x=0;x<ip.getWidth();x++) if(ip.get(x,y)>0) {
            result++;
            if(diagonal) fill.fill8(x,y); else fill.fill(x,y);
        }
        return result;
    }

    @Test void malformedAndOversizedParticleInputsStop() {
        var crowded=new ByteProcessor(21,1);
        crowded.setValue(128);
        crowded.fill();
        assertThrows(IllegalStateException.class,()->ParticleRechecks.analyze(crowded,128,1,false,WORK));
        assertThrows(IllegalStateException.class,()->ParticleRechecks.analyze(crowded,128,1,false,1));
        assertThrows(IllegalArgumentException.class,()->ParticleRechecks.analyze(new FloatProcessor(1,1,new float[]{Float.NaN}),1,0,false,WORK));
        var plan=ParticleRechecks.analyze(new ByteProcessor(3,3),0,0,false,WORK);
        assertEquals(0,plan.countAfterRecheck(Map.of()));
    }

    @Test void tomographyExhaustsAllLinesAndExportsAuditableTable() throws Exception {
        int[] unit={1,1,1,1};
        var plan=ProjectionDesign.solve(unit,unit,DIRECTIONS,Map.of(),2,WORK);
        assertEquals(24,plan.candidates().size());
        assertEquals(22,plan.lines().size());
        assertEquals(4,plan.selected().size());
        assertEquals(8,plan.optimalPlanCount());
        assertEquals(Optional.empty(),plan.fullAlias());
        assertEquals(24,signatures(plan,plan.selected()).size());
        int bestThree=0;
        for(int a=0;a<22;a++) for(int b=0;b<a;b++) for(int c=0;c<b;c++)
            bestThree=Math.max(bestThree,signatures(plan,List.of(plan.lines().get(a),plan.lines().get(b),plan.lines().get(c))).size());
        assertEquals(20,bestThree);
        var writer=new StringWriter();
        plan.writeTable(writer);
        assertEquals(25,writer.toString().lines().count());
        assertEquals(25,writer.toString().lines().findFirst().orElseThrow().split("\t").length);
    }

    private static Set<List<Integer>> signatures(ProjectionDesign.Plan plan,List<ProjectionDesign.Line> lines) {
        Set<List<Integer>> signatures=new HashSet<>();
        for(long mask:plan.candidates()) signatures.add(lines.stream().map(line->read(mask,line,4,4)).toList());
        return signatures;
    }

    private static int read(long mask,ProjectionDesign.Line line,int w,int h) {
        int result=0;
        for(int y=0;y<h;y++) for(int x=0;x<w;x++)
            if((mask & (1L<<(y*w+x)))!=0 && line.direction().offset(x,y)==line.offset()) result++;
        return result;
    }

    @Test void fullAliasAndKnownMeasurementChangeTheResult() {
        int[] unit={1,1,1,1};
        var diagonal=ProjectionDesign.solve(unit,unit,DIRECTIONS.subList(1,3),Map.of(),1,WORK);
        assertEquals(23,signatures(diagonal,diagonal.lines()).size());
        var alias=diagonal.fullAlias().orElseThrow();
        assertNotEquals(alias.first(),alias.second());
        var known=new HashMap<ProjectionDesign.Line,Integer>();
        for(var line:diagonal.lines()) {
            int value=read(alias.first(),line,4,4);
            assertEquals(value,read(alias.second(),line,4,4));
            known.put(line,value);
        }
        var refine=ProjectionDesign.solve(unit,unit,DIRECTIONS,known,2,WORK);
        assertEquals(Set.of(alias.first(),alias.second()),new HashSet<>(refine.candidates()));
        assertEquals(1,refine.selected().size());
        assertThrows(IllegalStateException.class,()->ProjectionDesign.solve(unit,unit,DIRECTIONS,Map.of(),2,1));
        assertThrows(IllegalArgumentException.class,()->ProjectionDesign.solve(new int[]{1},new int[]{0},DIRECTIONS,Map.of(),1,WORK));
        assertThrows(IllegalArgumentException.class,()->ProjectionDesign.solve(unit,unit,DIRECTIONS,
                Map.of(new ProjectionDesign.Line(DIRECTIONS.get(0),0),2),1,WORK));
        var trivial=ProjectionDesign.solve(new int[]{0,0},new int[]{0,0},List.of(),Map.of(),1,WORK);
        assertEquals(1,trivial.optimalPlanCount());
        assertTrue(trivial.selected().isEmpty());
    }

    @Test void opticalTracePreservesRepeatedSymbolsAndFlagsAmbiguousSlots() throws Exception {
        var stack=new ImageStack(2,1);
        for(int v:new int[]{5,45,60,155,5}) stack.addSlice(new ByteProcessor(2,1,new byte[]{(byte)v,(byte)230}));
        var image=new ImagePlus("slots",stack);
        var roi=new Roi(0,0,1,1);
        var result=OpticalMarkerTrace.extract(image,roi,10,70,100);
        assertEquals(Optional.of("001"),result.trace());
        assertEquals(5,result.frames().size());
        var writer=new StringWriter();
        result.writeReadings(writer);
        assertTrue(writer.toString().contains("2\t45.0\tZERO"));
        stack.getProcessor(3).set(0,82);
        var ambiguous=OpticalMarkerTrace.extract(image,roi,10,70,100);
        assertTrue(ambiguous.trace().isEmpty());
        assertEquals(OpticalMarkerTrace.State.AMBIGUOUS,ambiguous.frames().get(2).state());
        assertEquals(Optional.of(""),OpticalMarkerTrace.extract(new ImagePlus("guard",new ByteProcessor(1,1)),null,0,1,2).trace());
        var single = new ImagePlus("one float slot",new FloatProcessor(1,1,new float[]{140.5f}));
        assertEquals(Optional.of("1"),OpticalMarkerTrace.extract(single,null,10,70,100).trace());
        assertThrows(IllegalArgumentException.class,()->OpticalMarkerTrace.extract(image,roi,70,10,100));
    }
}
