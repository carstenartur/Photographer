package com.photographer.focusstack.dng.imageio;

import java.io.EOFException;
import java.io.IOException;
import java.util.Arrays;
import java.util.Locale;
import javax.imageio.ImageReader;
import javax.imageio.spi.ImageReaderSpi;
import javax.imageio.spi.ServiceRegistry;
import javax.imageio.stream.ImageInputStream;

/** Select the CR2 reader before generic TIFF readers that return only the JPEG. */
public final class Cr2ImageReaderSpi extends ImageReaderSpi {
    public Cr2ImageReaderSpi() {
        super("Photographer","1.0",new String[]{"CR2","cr2"},new String[]{"cr2"},
                new String[]{"image/x-canon-cr2"},Cr2ImageReader.class.getName(),
                new Class<?>[]{ImageInputStream.class},null,false,null,null,null,null,false,null,null,null,null);
    }

    @Override public void onRegistration(ServiceRegistry registry, Class<?> category) {
        if (category != ImageReaderSpi.class) return;
        var providers = registry.getServiceProviders(ImageReaderSpi.class,false);
        while (providers.hasNext()) {
            var other = providers.next();
            if (Arrays.stream(other.getFormatNames()).anyMatch("TIFF"::equalsIgnoreCase))
                registry.setOrdering(ImageReaderSpi.class,this,other);
        }
    }

    @Override public boolean canDecodeInput(Object source) throws IOException {
        if (!(source instanceof ImageInputStream stream)) return false;
        stream.mark();
        try {
            byte[] header = new byte[12];
            stream.readFully(header);
            return header[0]==73 && header[1]==73 && header[2]==42 && header[3]==0
                    && header[8]==67 && header[9]==82 && header[10]==2 && header[11]==0;
        } catch (EOFException truncated) {
            return false;
        } finally {
            stream.reset();
        }
    }

    @Override public ImageReader createReaderInstance(Object extension) { return new Cr2ImageReader(this); }
    @Override public String getDescription(Locale locale) { return "Canon CR2 full Bayer RGB16"; }
}
