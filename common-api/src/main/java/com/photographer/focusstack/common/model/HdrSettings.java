package com.photographer.focusstack.common.model;

import com.fasterxml.jackson.annotation.JsonProperty;

/** Configuration for an HDR Timelapse session. */
public record HdrSettings(
        @JsonProperty("cameraProfileId") String cameraProfileId,
        @JsonProperty("intervalSeconds") int intervalSeconds,
        @JsonProperty("bracketCount") int bracketCount,
        @JsonProperty("evStep") double evStep,
        @JsonProperty("totalIntervals") int totalIntervals,
        @JsonProperty("saveRaw") boolean saveRaw,
        @JsonProperty("tonemapEnabled") boolean tonemapEnabled
) {
    public HdrSettings {
        if (intervalSeconds < 0 || intervalSeconds > 3600 || bracketCount < 1 || bracketCount > 31
                || totalIntervals < 1 || (long) totalIntervals * bracketCount > 1000
                || !Double.isFinite(evStep) || evStep < 0 || evStep > 10) {
            throw new IllegalArgumentException("Invalid HDR capture settings");
        }
    }

    public static HdrSettings defaults() {
        return new HdrSettings(null, 10, 3, 1.0, 100, false, true);
    }
}
