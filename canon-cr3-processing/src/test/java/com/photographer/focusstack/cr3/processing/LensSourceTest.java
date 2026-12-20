package com.photographer.focusstack.cr3.processing;

import static org.junit.jupiter.api.Assertions.*;

import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Arrays;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;

class LensSourceTest {
    private static final Path PANEL = Path.of("../docs/cleanroom/lensfun");
    @TempDir Path directory;

    private LensSource load(String xml) throws IOException {
        Files.writeString(directory.resolve("camera.xml"), xml);
        return LensSource.load(directory);
    }

    private static LensSource.Capture capture(double focal, double aperture, double focus) {
        return new LensSource.Capture("EOS R", "RF24-105mm F4L IS USM", focal, aperture, focus, 6744, 4500);
    }

    @Test void matchesIndependentLensfunPanel() throws IOException {
        var source = LensSource.load(PANEL);
        for (String line : Files.readAllLines(PANEL.resolve("reference.txt"))) {
            double[] p = Arrays.stream(line.split(" ")).mapToDouble(Double::parseDouble).toArray();
            var match = source.resolve(capture(p[0], 4, 10)).orElseThrow();
            assertTrue(match.id().startsWith("local/"));
            var c = match.correction();
            double x = p[1] - 3371.5, y = p[2] - 2249.5;
            double radius = Math.hypot(x, y);
            double scale = c.distortionScale(radius / 2249.5);
            int i = 3;
            for (double channel : new double[]{c.redScale(), 1, c.blueScale()}) {
                assertTrue(Math.hypot(x * scale * channel + 3371.5 - p[i++],
                        y * scale * channel + 2249.5 - p[i++]) <= .25, line);
            }
            double r = radius / Math.hypot(3371.5, 2249.5);
            assertEquals(1, 1 / c.attenuation(r * r) / p[9], .01);
        }
    }

    @Test void snapshotsAndFallsBackWithoutMixing() throws IOException {
        String xml = Files.readString(PANEL.resolve("profile.xml"));
        var source = load(xml.replace("linear", "poly3"));
        assertFalse(source.diagnostics().isEmpty());
        Files.delete(directory.resolve("camera.xml"));
        for (var c : new LensSource.Capture[]{capture(24, 0, 10), capture(24, 4, 0)}) {
            var lens = source.resolve(c).orElseThrow().correction();
            assertEquals(.001, lens.a());
            assertEquals(1, lens.redScale());
            assertEquals(0, lens.k1());
        }
        var outside = capture(50, 4, 10);
        assertEquals(LensSource.BUILT_IN.resolve(outside), source.resolve(outside));
        var shot = capture(24, 4, 10);
        assertEquals(LensSource.BUILT_IN.resolve(shot),
                load(xml.replace(">1</cropfactor>", ">1.6</cropfactor>")).resolve(shot));
        assertTrue(source.resolve(new LensSource.Capture("EOS R", null, 24, 4, 10, 6744, 4500)).isEmpty());
        assertTrue(source.resolve(new LensSource.Capture("EOS R", shot.lens(), 24, 4, 10, 4000, 3000)).isEmpty());
    }

    @Test void fixedLensAndAmbiguityDoNotDependOnOrder() throws IOException {
        String xml = Files.readString(PANEL.resolve("profile.xml")).replace("EOS R", "PowerShot G5 X Mark II")
                .replace("Canon RF</mount>", "canonG5X2</mount>").replace(">1</cropfactor>", ">2.73</cropfactor>")
                .replace("Canon RF 24-105mm F4 L IS USM", "G5 X Mark II &amp; compatibles");
        var c = new LensSource.Capture("PowerShot G5 X Mark II", null, 24, 4, 10, 5496, 3668);
        assertTrue(load(xml).resolve(c).orElseThrow().id().startsWith("local/"));
        for (String duplicate : new String[]{"a.xml", "z.xml"}) {
            var file = Files.writeString(directory.resolve(duplicate), xml.replaceAll("<camera>.*</camera>", ""));
            var source = LensSource.load(directory);
            assertTrue(source.diagnostics().stream().anyMatch(s -> s.contains("Ambiguous lens")));
            assertEquals(LensSource.BUILT_IN.resolve(c), source.resolve(c));
            Files.delete(file);
        }
    }

    @Test void rejectsExternalEntitiesAndMalformedXml() {
        assertThrows(IOException.class, () -> load("<broken>"));
        assertThrows(IOException.class, () -> load("<!DOCTYPE lensdatabase [<!ENTITY x SYSTEM 'file:///missing'>]>"
                + "<lensdatabase version='1'>&x;</lensdatabase>"));
    }
}
