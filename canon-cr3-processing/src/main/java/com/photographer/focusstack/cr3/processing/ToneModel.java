package com.photographer.focusstack.cr3.processing;

/** Platform-independent display curve and evaluated Picture Styles. */
public final class ToneModel {
    private ToneModel() {}
    private static final double SLOPE = 1.523;
    private static final double OFFSET = 2.0;
    public static boolean supports(String cameraModel, int pictureStyle) {
        if (cameraModel == null) return false;
        String model = cameraModel.strip();
        return ("Canon PowerShot G5 X Mark II".equalsIgnoreCase(model)
                && (pictureStyle == 0x84 || pictureStyle == 0x85))
                || ("Canon EOS R5".equalsIgnoreCase(model) && pictureStyle == 0x81)
                || ("Canon EOS-1D X Mark III".equalsIgnoreCase(model) && pictureStyle == 0x81)
                || ("Canon EOS R7".equalsIgnoreCase(model) && pictureStyle == 0x87)
                || ("Canon EOS R".equalsIgnoreCase(model)
                && (pictureStyle == 0x81 || pictureStyle == 0x83 || pictureStyle == 0x87));
    }

    static double mapPeak(double x) {
        if (x == 0 || x == 1) return x;
        double odds = Math.pow(x / (1 - x), SLOPE) * Math.exp(OFFSET);
        return .1 * x + .9 * odds / (1 + odds);
    }

}
