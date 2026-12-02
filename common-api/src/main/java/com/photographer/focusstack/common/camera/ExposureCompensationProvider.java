package com.photographer.focusstack.common.camera;

/**
 * Optional, acknowledged exposure control in a camera mode where compensation
 * actually controls automatic exposure. Legacy no-op camera setters do not
 * satisfy this contract. Callers must hold exclusive camera ownership.
 */
public interface ExposureCompensationProvider {
    ExposureCompensationState getExposureCompensation();

    /** Sets an advertised EV value or throws; callers verify the resulting state. */
    void setExposureCompensation(double ev);
}
