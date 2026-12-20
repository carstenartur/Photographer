package com.photographer.focusstack.cr3.raw;

import java.util.function.IntConsumer;

/** The JS worker owns a single Wasm instance. */
public final class Cr3Workers {
    public static int count(int workers, int items) {
        if (workers < 0 || items < 1) throw new IllegalArgumentException();
        return 1;
    }

    public static void run(int tasks, IntConsumer action) {
        for (int i = 0; i < tasks; i++) action.accept(i);
    }
}
