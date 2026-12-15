package com.asterion.nexus

/** Conservative per-decode limits; retain at least 24 MiB of heap headroom,
 * reserve concurrent decode space, and budget for native decoder scratch.
 * Limits apply only to presentation, never retained source or export bytes. */
internal object NexusDecodeBudget{
    internal fun pixelsFor(maxHeap:Long,usedHeap:Long,animated:Boolean,region:Boolean):Double{
        val remaining=(maxHeap-usedHeap.coerceAtLeast(0L)).coerceAtLeast(0L)
        val headroom=(remaining-24L*1024L*1024L).coerceAtLeast(0L)
        val bytesPerPixel=if(animated)24.0 else if(region)16.0 else 12.0
        val upper=if(animated)1_600_000.0 else if(region)3_500_000.0 else 6_000_000.0
        return (headroom/2.0/bytesPerPixel).coerceIn(65_536.0,upper)
    }
    internal data class RegionBudget(val residentPixels:Long,val perDecodePixels:Long)
    /** A multi-crop viewport can exceed a single decoder's allowance. Across
     * both possible leases reserve eight bytes/pixel for each retained wide
     * gamut tile, eight for its display copy and eight for transient decoder
     * scratch. The source raster size does not determine this reservation. */
    internal fun regionFor(maxHeap:Long,usedHeap:Long):RegionBudget{
        val spare=(maxHeap.coerceAtLeast(0L)-usedHeap.coerceAtLeast(0L)).coerceAtLeast(0L)
        val available=(spare-(24L shl 20)).coerceAtLeast(0L)
        val resident=available/2L/24L
        return RegionBudget(resident,minOf(resident,pixelsFor(maxHeap,usedHeap,false,true).toLong()))
    }
    internal fun region():RegionBudget{
        val rt=Runtime.getRuntime()
        return regionFor(rt.maxMemory(),rt.totalMemory()-rt.freeMemory())
    }
    fun pixels(animated:Boolean,region:Boolean):Double{
        val r=Runtime.getRuntime()
        return pixelsFor(r.maxMemory(),r.totalMemory()-r.freeMemory(),animated,region)
    }
}
