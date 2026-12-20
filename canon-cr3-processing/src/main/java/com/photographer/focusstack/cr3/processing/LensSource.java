package com.photographer.focusstack.cr3.processing;

import java.io.IOException;
import java.nio.file.Path;
import java.util.List;
import java.util.Optional;

/** Immutable, import-scoped catalog. Dimensions are the unrotated full active area. */
public final class LensSource {
    public static final LensSource BUILT_IN = new LensSource(null);
    private final LensfunCatalog local;

    private LensSource(LensfunCatalog local) {
        this.local = local;
    }

    /** Reads a snapshot of the top-level XML files. No I/O takes place during lookup. */
    public static LensSource load(Path directory) throws IOException {
        return new LensSource(LensfunCatalog.read(directory));
    }

    public List<String> diagnostics() {
        return local == null ? List.of() : local.diagnostics();
    }

    public record Capture(String camera, String lens, double focal, double aperture, double metres,
                          int width, int height) {}

    /** A single source owns every active component. */
    public record Match(String id, OpticalCorrection correction) {
        public String description() {
            var c = correction;
            return id + (c.a() != 0 || c.b() != 0 || c.c() != 0 ? " PTLens" : "")
                    + (c.redScale() != 1 || c.blueScale() != 1 ? " TCA" : "")
                    + (c.k1() != 0 || c.k2() != 0 || c.k3() != 0 ? " PA" : "");
        }

        /** Positive PA illumination over the whole sensor leaves the crop independent of focus. */
        public boolean sharesField(Match other) {
            if (other == null || !id.equals(other.id)) return false;
            var a = correction;
            var b = other.correction;
            return a.a() == b.a() && a.b() == b.b() && a.c() == b.c()
                    && a.redScale() == b.redScale() && a.blueScale() == b.blueScale()
                    && a.radiusScale() == b.radiusScale()
                    && (a.equals(b) || (fullField(a) && fullField(b)));
        }

        private static boolean fullField(OpticalCorrection c) {
            for (int i = 0; i <= 16384; i++) {
                if (c.attenuation(i / 16384.0) <= 0) return false;
            }
            return true;
        }
    }

    public Optional<Match> resolve(Capture capture) {
        if (local != null) {
            var found = local.find(capture);
            if (found.isPresent()) return found;
        }
        return LensProfiles.find(capture.camera(), capture.lens(), capture.focal(), capture.aperture(),
                capture.metres(), capture.width(), capture.height()).map(c -> {
                    String body = LensProfiles.canonModel(capture.camera());
                    String lens = body.equals("EOSR") ? LensProfiles.canonModel(capture.lens()) : "fixed";
                    return new Match("built-in/37238fce/" + body + "/" + lens, c);
                });
    }
}
