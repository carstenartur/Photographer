package com.photographer.focusstack.common.camera;

import java.util.List;

/** Optional read-only access to listed camera originals. Keys are transport-private. */
public interface OriginalMediaProvider {
    int MAX_ITEMS = 256;
    int MAX_CHUNK = 4 * 1024 * 1024;

    record Item(String key, String card, String folder, String name, Long size, String revision) {}
    record Catalog(List<Item> items, boolean truncated) {
        public Catalog {
            items = List.copyOf(items);
            if (items.size() > MAX_ITEMS) throw new IllegalArgumentException("Catalog exceeds limit");
        }
    }
    record Chunk(long offset, byte[] bytes, Long total, boolean complete) {}
    /** Stable opaque identity for binding selections across backend reuse and profile edits. */
    String originalSourceIdentity();
    Catalog listOriginals();
    Item inspectOriginal(Item listed);
    Chunk readOriginal(Item inspected, long offset, int limit);
}
