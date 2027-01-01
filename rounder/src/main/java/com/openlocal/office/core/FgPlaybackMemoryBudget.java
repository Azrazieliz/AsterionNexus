package com.openlocal.office.core;

/** Media3 sample allocator budget derived from present process and system headroom.
 * It constrains working memory, never file size, duration, resolution or seeking. */
final class FgPlaybackMemoryBudget {
    private static final long BLOCK = 64L * 1024L;
    private FgPlaybackMemoryBudget() {}

    static int targetBytes(long maximumHeap, long allocatedHeap, long freeInHeap,
                           long systemAvailable, long systemLowThreshold, boolean preview) {
        final long used = Math.max(0L, allocatedHeap - Math.max(0L, freeInHeap));
        final long heapHeadroom = Math.max(0L, maximumHeap - used);
        // Decoders, Compose, cached original ranges and indexing coexist in
        // the process. Do not promise their spare heap to the sample allocator.
        final long heapShare = heapHeadroom / (preview ? 16L : 4L);
        final long systemShare = systemAvailable > 0L
                ? Math.max(0L, systemAvailable - Math.max(0L, systemLowThreshold)) / (preview ? 32L : 8L)
                : Long.MAX_VALUE;
        final long limit = Math.min(heapShare, systemShare);
        // Media3's default allocator uses 64 KiB segments. Keep the requested
        // target aligned and representable, even at extremely low headroom.
        final long aligned = Math.max(BLOCK, Math.min((long)Integer.MAX_VALUE - BLOCK, limit) / BLOCK * BLOCK);
        return (int)aligned;
    }
}
