package com.photographer.focusstack.dng.imageio;

import java.awt.Rectangle;
import java.awt.image.BufferedImage;
import java.io.IOException;
import java.util.Iterator;
import java.util.List;
import javax.imageio.ImageReadParam;
import javax.imageio.ImageReader;
import javax.imageio.ImageTypeSpecifier;
import javax.imageio.metadata.IIOMetadata;
import javax.imageio.stream.ImageInputStream;

/** Active-area, linear RGB16 CR2 reader. */
public final class Cr2ImageReader extends ImageReader {
    private Cr2Decoder decoder;
    Cr2ImageReader(Cr2ImageReaderSpi spi) { super(spi); }

    @Override public void setInput(Object input, boolean forward, boolean ignore) {
        super.setInput(input,forward,ignore);
        decoder = null;
    }

    private Cr2Decoder decoder(int index) throws IOException {
        if (index != 0) throw new IndexOutOfBoundsException(index);
        if (input == null) throw new IllegalStateException("Missing CR2 input");
        if (decoder == null) decoder = new Cr2Decoder((ImageInputStream) input);
        return decoder;
    }

    @Override public int getNumImages(boolean search) throws IOException { decoder(0); return 1; }
    @Override public int getWidth(int index) throws IOException { return decoder(index).columns; }
    @Override public int getHeight(int index) throws IOException { return decoder(index).rows; }
    @Override public Iterator<ImageTypeSpecifier> getImageTypes(int index) throws IOException {
        decoder(index);
        return List.of(Cr2Decoder.RGB).iterator();
    }
    @Override public IIOMetadata getStreamMetadata() { return null; }
    @Override public IIOMetadata getImageMetadata(int index) throws IOException { decoder(index); return null; }

    @Override public BufferedImage read(int index, ImageReadParam param) throws IOException {
        var image = decoder(index).develop();
        if (param == null) return image;
        int w = image.getWidth(), h = image.getHeight();
        var out = getDestination(param,getImageTypes(index),w,h);
        Rectangle src = new Rectangle(), dst = new Rectangle();
        computeRegions(param,w,h,out,src,dst);
        checkReadParamBandSettings(param,3,out.getRaster().getNumBands());
        var from = image.getRaster().createChild(src.x,src.y,src.width,src.height,0,0,param.getSourceBands());
        var to = out.getRaster().createWritableChild(dst.x,dst.y,dst.width,dst.height,0,0,param.getDestinationBands());
        int[] pixel = new int[from.getNumBands()];
        for (int y=0; y<dst.height; y++) {
            for (int x=0; x<dst.width; x++) {
                from.getPixel(x*param.getSourceXSubsampling(),y*param.getSourceYSubsampling(),pixel);
                to.setPixel(x,y,pixel);
            }
        }
        return out;
    }
}
