package com.photographer.focusstack.cr3.imagej.design;

import ij.ImagePlus;
import ij.gui.Roi;
import ij.ImageStack;

import java.awt.Rectangle;
import java.io.IOException;
import java.io.Writer;
import java.util.*;

/** One scalar brightness measurement per externally delimited symbol slot in a registered stack. */
public final class OpticalMarkerTrace {
    public enum State { GUARD, ZERO, ONE, AMBIGUOUS }
    public record Reading(int frame,double mean,State state) {}
    public record Result(List<Reading> frames, Optional<String> trace) {
        public Result { frames=List.copyOf(frames); Objects.requireNonNull(trace); }
        public void writeReadings(Writer out) throws IOException {
            out.write("frame\tmean\tstate\n");
            for(var frame:frames) out.write(frame.frame+"\t"+frame.mean+"\t"+frame.state+"\n");
        }
    }
    private OpticalMarkerTrace() {}
    @FunctionalInterface
    private interface Sample { double at(int x, int y); }

    public static Result extract(ImagePlus image,Roi roi,double guardMaximum,double zeroMaximum,double oneMinimum) {
        if(!Double.isFinite(guardMaximum) || !Double.isFinite(zeroMaximum) || !Double.isFinite(oneMinimum)
                || !(guardMaximum<zeroMaximum && zeroMaximum<oneMinimum))
            throw new IllegalArgumentException("Require finite guardMaximum < zeroMaximum < oneMinimum");
        if(image.getNChannels()!=1 || image.getNSlices()>1 && image.getNFrames()>1 || (roi!=null && !roi.isArea()))
            throw new IllegalArgumentException("Use a single-channel sequence and an area ROI");
        if (image.getType() != ImagePlus.GRAY8 && image.getType() != ImagePlus.GRAY16 && image.getType() != ImagePlus.GRAY32)
            throw new IllegalArgumentException("Select a scalar brightness channel");
        // ImageJ 1.54j can initialize the AWT macro recorder when materializing a singleton stack.
        ImageStack stack = image.getStackSize() == 1 ? null : image.getImageStack();
        Rectangle bounds=new Rectangle(0,0,image.getWidth(),image.getHeight());
        if(roi!=null) bounds=bounds.intersection(roi.getBounds());
        List<Reading> frames=new ArrayList<>();
        var symbols=new StringBuilder();
        boolean ambiguous=false;
        for(int frame=1;frame<=image.getStackSize();frame++) {
            if(Thread.currentThread().isInterrupted()) throw new IllegalStateException("Trace extraction interrupted");
            Sample sample;
            if (stack != null) sample = stack.getProcessor(frame)::getf;
            else if (image.getType() == ImagePlus.GRAY32) sample = (x, y) -> Float.intBitsToFloat(image.getPixel(x, y)[0]);
            else sample = (x, y) -> image.getPixel(x, y)[0];
            long count=0;
            double sum=0;
            for(int y=bounds.y;y<bounds.y+bounds.height;y++) for(int x=bounds.x;x<bounds.x+bounds.width;x++) {
                if(roi!=null && !roi.contains(x,y)) continue;
                sum+=sample.at(x,y);
                count++;
            }
            if(count==0) throw new IllegalArgumentException("ROI contains no image samples");
            double mean=sum/count;
            State state=State.AMBIGUOUS;
            if(Double.isFinite(mean)) {
                if(mean<=guardMaximum) state=State.GUARD;
                else if(mean<=zeroMaximum) state=State.ZERO;
                else if(mean>=oneMinimum) state=State.ONE;
            }
            switch(state) {
                case ZERO -> symbols.append('0');
                case ONE -> symbols.append('1');
                case AMBIGUOUS -> ambiguous=true;
                case GUARD -> { }
            }
            frames.add(new Reading(frame,mean,state));
        }
        return new Result(frames,ambiguous ? Optional.empty() : Optional.of(symbols.toString()));
    }
}
