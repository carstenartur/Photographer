package com.photographer.focusstack.cr3.imagej;

import com.photographer.focusstack.dng.imageio.Cr2Decoder;
import ij.IJ;
import ij.ImagePlus;
import ij.io.OpenDialog;
import ij.plugin.PlugIn;
import ij.process.ShortProcessor;
import java.io.IOException;
import java.nio.file.Path;
import javax.imageio.stream.FileImageInputStream;

/** Import a Canon Bayer mosaic or its linear RGB16 development. */
public final class Cr2Importer implements PlugIn {
    @Override public void run(String arg) {
        boolean sensor = "sensor".equals(arg);
        String title = sensor ? "CR2 Sensor Data" : "CR2 Color Image";
        String file = new OpenDialog(title,null).getPath();
        if (file == null) return;
        try {
            open(Path.of(file),sensor).show();
        } catch (IOException | IllegalArgumentException error) {
            IJ.error(title,error.getMessage());
        }
    }

    public static ImagePlus open(Path path, boolean sensor) throws IOException {
        try (var input = new FileImageInputStream(path.toFile())) {
            var decoder = new Cr2Decoder(input);
            String name = path.getFileName().toString();
            if (!sensor) return Cr3ColorImporter.toComposite(name,decoder.develop().getRaster());
            var image = new ImagePlus(name,new ShortProcessor(decoder.sensorWidth(),decoder.sensorHeight(),
                    decoder.mosaic(),null));
            image.setIgnoreGlobalCalibration(true);
            image.setProp("CR2.CameraModel",decoder.cameraModel());
            image.setProp("CR2.CFA",decoder.pattern());
            image.setProp("CR2.BitDepth",14);
            return image;
        }
    }
}
