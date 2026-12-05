package com.photographer.focusstack.cr3.imagej.design;

import ij.IJ;
import ij.ImagePlus;
import ij.WindowManager;
import ij.gui.GenericDialog;
import ij.gui.Overlay;
import ij.gui.PointRoi;
import ij.io.SaveDialog;
import ij.measure.ResultsTable;
import ij.plugin.PlugIn;
import ij.process.ByteProcessor;
import java.io.IOException;
import java.io.Writer;
import java.nio.file.*;
import java.util.*;

/** Fiji menu commands for finite image measurement plans and optical marker traces. */
public final class MeasurementCommands implements PlugIn {
    @Override public void run(String mode) {
        try {
            switch(mode) {
                case "particles" -> particles(IJ.getImage());
                case "projection" -> projections();
                case "optical" -> optical(IJ.getImage());
                default -> throw new IllegalArgumentException("Unknown image measurement command: "+mode);
            }
        } catch (IllegalArgumentException | IllegalStateException | IOException ex) {
            IJ.error("Measurement design", ex.getMessage());
        }
    }

    private static void particles(ImagePlus image) throws IOException {
        var dialog=new GenericDialog("Particle-count rechecks");
        double middle=image.getDisplayRangeMin()/2+image.getDisplayRangeMax()/2;
        dialog.addNumericField("Foreground strictly above (raw units)",middle,2);
        dialog.addNumericField("Absolute error in each pixel",1,2);
        dialog.addCheckbox("Eight-connected foreground",false);
        dialog.addCheckbox("Show component-count distribution",false);
        dialog.addCheckbox("Export Regelsuche measurement table (up to 65536 masks)",false);
        dialog.showDialog();
        if(dialog.wasCanceled()) return;
        var plan=ParticleRechecks.analyze(image.getProcessor(),dialog.getNextNumber(),dialog.getNextNumber(),
                dialog.getNextBoolean(),ParticleRechecks.DEFAULT_WORK);
        var table=new ResultsTable();
        var overlay=new Overlay();
        for(var witness:plan.required()) {
            var p=witness.pixel();
            overlay.add(new PointRoi(p.x(),p.y()));
            table.incrementCounter();
            table.addValue("x",p.x());
            table.addValue("y",p.y());
            table.addValue("Bright in witness before flip",witness.brightBefore().toString());
            table.addValue("Count when dark",witness.countBefore());
            table.addValue("Count when bright",witness.countAfter());
        }
        var copy=new ImagePlus(image.getShortTitle()+" - required rechecks",image.getProcessor().duplicate());
        copy.setCalibration(image.getCalibration().copy());
        copy.setOverlay(overlay);
        copy.show();
        if(!plan.required().isEmpty()) table.show("Required particle rechecks");
        String summary="Uncertain pixels: "+plan.uncertain().size()+", minimum rechecks: "+plan.required().size();
        if(plan.required().isEmpty()) summary+=", particle count: "+plan.countAfterRecheck(Map.of());
        IJ.log(summary);
        if(dialog.getNextBoolean()) {
            var distribution = new ResultsTable();
            for (var bin : plan.histogram(ParticleRechecks.DEFAULT_WORK).entrySet()) {
                distribution.incrementCounter();
                distribution.addValue("Particle count", bin.getKey());
                distribution.addValue("Compatible masks", bin.getValue().toString());
            }
            distribution.show("Particle count distribution");
        }
        if(dialog.getNextBoolean()) save("Export particle table","particles",".tsv", w->plan.writeTable(w,65536));
    }

    private static void projections() throws IOException {
        var image=WindowManager.getCurrentImage();
        String[] margins=inputMargins(image);
        var dialog=new GenericDialog("Discrete projection design");
        dialog.addMessage("Enter measured row and column sums of a binary grid. "+
                (margins==null ? "Defaults are a 4 x 4 example." : "Defaults use the current binary plane."));
        dialog.addStringField("Row sums (top to bottom)",margins==null ? "1,1,1,1" : margins[0],30);
        dialog.addStringField("Column sums (left to right)",margins==null ? "1,1,1,1" : margins[1],30);
        dialog.addStringField("Allowed directions dx:dy", "1:-2 1:-1 1:1 1:2",35);
        dialog.addNumericField("Minimum cells on a line",2,0);
        dialog.addStringField("Known readings dx:dy:offset:sum (optional)","",35);
        dialog.addCheckbox("Export Regelsuche measurement table",false);
        dialog.showDialog();
        if(dialog.wasCanceled()) return;
        int[] rows=integers(dialog.getNextString());
        int[] cols=integers(dialog.getNextString());
        var directions=new ArrayList<ProjectionDesign.Direction>();
        for(String entry:words(dialog.getNextString())) {
            String[] v=entry.split(":",-1);
            if(v.length!=2) throw new IllegalArgumentException("Each direction needs dx:dy");
            directions.add(new ProjectionDesign.Direction(Integer.parseInt(v[0]),Integer.parseInt(v[1])));
        }
        double minimum=dialog.getNextNumber();
        if(minimum!=Math.rint(minimum) || minimum<1 || minimum>63)
            throw new IllegalArgumentException("Minimum line length must be an integer from 1 to 63");
        var observed=new LinkedHashMap<ProjectionDesign.Line,Integer>();
        for(String entry:words(dialog.getNextString())) {
            String[] v=entry.split(":",-1);
            if(v.length!=4) throw new IllegalArgumentException("Each known reading needs dx:dy:offset:sum");
            var direction=new ProjectionDesign.Direction(Integer.parseInt(v[0]),Integer.parseInt(v[1]));
            var line=new ProjectionDesign.Line(direction,Long.parseLong(v[2]));
            if(observed.put(line,Integer.parseInt(v[3]))!=null) throw new IllegalArgumentException("Repeated known line: "+entry);
        }
        var plan=ProjectionDesign.solve(rows,cols,directions,observed,(int)minimum,ProjectionDesign.DEFAULT_WORK);
        if(plan.fullAlias().isPresent()) {
            var pair=plan.fullAlias().orElseThrow();
            IJ.log("All allowed line sums agree for the two displayed binary images.");
            showMask("Projection alias A",pair.first(),cols.length,rows.length);
            showMask("Projection alias B",pair.second(),cols.length,rows.length);
        } else {
            IJ.log("Compatible images: "+plan.candidates().size()+", allowed lines: "+plan.lines().size()+
                    ", minimum lines: "+plan.selected().size()+", optimal plans: "+plan.optimalPlanCount());
            if(!plan.selected().isEmpty()) {
                var table=new ResultsTable();
                for(var line:plan.selected()) {
                    table.incrementCounter();
                    table.addValue("dx",line.direction().dx());
                    table.addValue("dy",line.direction().dy());
                    table.addValue("offset",line.offset());
                }
                table.show("Measure these lines (dx*y - dy*x = offset)");
            }
        }
        if(dialog.getNextBoolean()) save("Export projection table","projections",".tsv",plan::writeTable);
    }

    private static String[] inputMargins(ImagePlus image) {
        if(image==null || (long)image.getWidth()*image.getHeight()>63 || image.getBitDepth()==24) return null;
        var ip=image.getProcessor();
        int[] rows=new int[ip.getHeight()], cols=new int[ip.getWidth()];
        float on=0;
        for(int y=0;y<rows.length;y++) for(int x=0;x<cols.length;x++) {
            float current=ip.getf(x,y);
            if(current==0) continue;
            if(!Float.isFinite(current) || current<0 || on!=0 && on!=current) return null;
            on=current;
            rows[y]++;
            cols[x]++;
        }
        return new String[]{joined(rows),joined(cols)};
    }

    private static String joined(int[] values) {
        var s=new StringJoiner(",");
        for(int v:values) s.add(Integer.toString(v));
        return s.toString();
    }
    private static int[] integers(String text) {
        return Arrays.stream(text.trim().split("[,\\s]+")).mapToInt(Integer::parseInt).toArray();
    }
    private static List<String> words(String text) {
        return text.isBlank() ? List.of() : Arrays.asList(text.trim().split("\\s+"));
    }
    private static void showMask(String title,long mask,int width,int height) {
        var ip=new ByteProcessor(width,height);
        for(int i=0;i<width*height;i++) if((mask & (1L<<i))!=0) ip.set(i,255);
        new ImagePlus(title,ip).show();
    }

    private static void optical(ImagePlus image) throws IOException {
        var d=new GenericDialog("Read optical marker trace");
        d.addMessage("One registered frame per known symbol slot. The current area ROI is used on every frame.");
        d.addNumericField("Guard maximum",10,2);
        d.addNumericField("Zero maximum",70,2);
        d.addNumericField("One minimum",100,2);
        d.addCheckbox("Save confirmed binary trace as text",false);
        d.showDialog();
        if(d.wasCanceled()) return;
        var result=OpticalMarkerTrace.extract(image,image.getRoi(),d.getNextNumber(),d.getNextNumber(),d.getNextNumber());
        var table=new ResultsTable();
        for(var reading:result.frames()) {
            table.incrementCounter();
            table.addValue("Frame",reading.frame());
            table.addValue("Mean",reading.mean());
            table.addValue("Decision",reading.state().name());
        }
        table.show("Optical slot readings");
        if(result.trace().isEmpty()) {
            IJ.log("One or more slot means are ambiguous; no confirmed binary trace.");
            return;
        }
        String trace=result.trace().orElseThrow();
        IJ.log("Optical trace ("+trace.length()+" symbols): "+trace);
        if(d.getNextBoolean()) save("Export confirmed trace","optical-trace",".txt",w->w.write(trace+"\n"));
    }

    @FunctionalInterface private interface Content { void write(Writer writer) throws IOException; }
    private static void save(String title,String name,String suffix,Content content) throws IOException {
        var file=new SaveDialog(title,name,suffix);
        if(file.getFileName()==null) return;
        var target=Path.of(file.getDirectory(),file.getFileName()).toAbsolutePath();
        var temp=Files.createTempFile(target.getParent(),"measurement-",suffix);
        try {
            try(var writer=Files.newBufferedWriter(temp)) { content.write(writer); }
            try {
                Files.move(temp,target,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING);
            } catch(AtomicMoveNotSupportedException ignored) {
                Files.move(temp,target,StandardCopyOption.REPLACE_EXISTING);
            }
        } finally { Files.deleteIfExists(temp); }
    }
}
