package com.photographer.focusstack.cr3.processing;

final class LensResources {
    private LensResources() {}

    static java.io.InputStream open(String name) {
        return LensResources.class.getResourceAsStream("/META-INF/lensfun/" + name);
    }
}
