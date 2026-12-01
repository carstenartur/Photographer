package com.photographer.focusstack.capture;

/** The camera's original exposure could not be confirmed after a sequence. */
public final class ExposureRestoreException extends IllegalStateException {
    public ExposureRestoreException(Throwable cause) {
        super("The camera's original exposure could not be restored", cause);
    }

    public static boolean occurred(Throwable failure) {
        var seen = java.util.Collections.newSetFromMap(new java.util.IdentityHashMap<Throwable, Boolean>());
        var pending = new java.util.ArrayDeque<Throwable>();
        if (failure != null) pending.add(failure);
        while (!pending.isEmpty()) {
            Throwable current = pending.removeFirst();
            if (!seen.add(current)) continue;
            if (current instanceof ExposureRestoreException) return true;
            if (current.getCause() != null) pending.add(current.getCause());
            java.util.Collections.addAll(pending, current.getSuppressed());
        }
        return false;
    }
}
