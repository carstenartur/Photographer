package com.photographer.focusstack.cr3.processing;

import java.util.Optional;

/**
 * Resolves published optical calibration for verified full-field Canon recordings.
 * Selection uses capture metadata. Similar focal ranges can belong to optically different
 * lenses, so only explicitly supported body and lens identifiers are recognized.
 * The independently licensed calibration files and attribution are under META-INF/lensfun.
 */
public final class LensProfiles {
    private LensProfiles() {}

    /**
     * Looks up PTLens distortion, lateral chromatic scaling and PA vignetting coefficients.
     * Dimensions describe the complete developed active area in sensor orientation, before any
     * output crop or sampling. Unknown numeric metadata can be supplied as zero.
     * Missing aperture disables shading. Missing focus also disables shading when the published
     * coefficients depend on focus. Geometry needs only a known lens and valid focal length.
     *
     * @param cameraModel capture's Canon body model
     * @param lensModel capture's lens model, optional for the fixed-lens compact
     * @param focalMm actual focal length in millimetres
     * @param fNumber actual f-number
     * @param focusMetres focus distance in metres, or positive infinity for infinity focus
     * @param activeWidth width of the full active mosaic, before display orientation
     * @param activeHeight height of the full active mosaic, before display orientation
     * @return empty for unsupported lenses, capture modes or focal lengths
     */
    public static Optional<OpticalCorrection> find(String cameraModel, String lensModel, double focalMm,
            double fNumber, double focusMetres, int activeWidth, int activeHeight) {
        return LensCalibration.find(cameraModel, lensModel, focalMm, fNumber, focusMetres, activeWidth, activeHeight)
                .map(p -> new OpticalCorrection(p.a(), p.b(), p.c(), p.redScale(), p.blueScale(),
                        p.k1(), p.k2(), p.k3(), p.radiusScale()));
    }

    static String canonModel(String name) { return LensCalibration.canonModel(name); }
}
