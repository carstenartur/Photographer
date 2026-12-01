package com.photographer.focusstack.capture;

/** The camera's original exposure could not be confirmed after a sequence. */
public final class ExposureRestoreException extends IllegalStateException {
    public ExposureRestoreException(Throwable cause) {
        super("The camera's original exposure could not be restored", cause);
    }

    public static boolean occurred(Throwable failure) {
        if (failure instanceof ExposureRestoreException) return true;
        for (Throwable suppressed : failure.getSuppressed()) {
            if (occurred(suppressed)) return true;
        }
        return false;
    }
}
