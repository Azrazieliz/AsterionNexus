package com.asterion.nexus

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.PowerManager
import java.io.InterruptedIOException

/** Per-page working estimates and live thermal/storage admission. The image
 * model's sampled detector is not the native page used to produce lettering. */
internal object NexusComicResources {
    private const val MIB=1024L*1024L
    // The original reader and offline OCR both require a compressed page
    // within this envelope. Never emit an edition the reader cannot reopen.
    const val PAGE_BYTES=128L*MIB

    fun estimate(width:Int,height:Int):Long {
        require(width>0&&height>0)
        val stride=(width.toLong()*4L+63L) and -64L
        val page=Math.multiplyExact(stride,height.toLong())
        require(page<=Int.MAX_VALUE){"Page exceeds the native bitmap byte-address range."}
        // One full source and one mutable OR one reopened page. The OCR
        // adapter decodes to a 2048px edge; allow that copy and its rescale.
        // Fixed scratch covers the existing bounded local patch/mask paths.
        val detector=minOf(page,2048L*2048L*4L)
        return 2L*page+2L*detector+16L*MIB
    }

    fun available(heap:Long,used:Long,physical:Long,threshold:Long):Long {
        require(heap>0&&used>=0&&physical>=0&&threshold>=0)
        val spare=(heap-used).coerceAtLeast(0)
        val managed=(spare-maxOf(16L*MIB,heap/8)).coerceAtLeast(0)
        return minOf(managed,(physical-threshold).coerceAtLeast(0)/2)
    }

    private fun budget(context:Context):Long {
        if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Comic processing paused")
        val memory=ActivityManager.MemoryInfo()
        checkNotNull(context.getSystemService(ActivityManager::class.java)).getMemoryInfo(memory)
        if(memory.lowMemory)throw NexusPhoneBudget.NotReady(NexusPhoneBudget.Readiness.MEMORY)
        if(Build.VERSION.SDK_INT>=29){
            val power=checkNotNull(context.getSystemService(PowerManager::class.java))
            if(power.currentThermalStatus>=PowerManager.THERMAL_STATUS_SEVERE)
                throw NexusPhoneBudget.NotReady(NexusPhoneBudget.Readiness.HEAT)
        }
        val r=Runtime.getRuntime()
        return available(r.maxMemory(),(r.totalMemory()-r.freeMemory()).coerceAtLeast(0L),memory.availMem,memory.threshold)
    }

    fun page(context:Context,width:Int,height:Int) {
        if(estimate(width,height)>budget(context))throw NexusPhoneBudget.NotReady(NexusPhoneBudget.Readiness.MEMORY)
    }

    /** A clean reading ZIP contains each finished page once, not the
     * per-page review receipts. Its real reader directory budget is the
     * appropriate resource admission, without imposing the draft's
     * doubled entry count on a permanent edition. */
    fun readingDirectory(context:Context,count:Int){
        require(count>0)
        require(count<=250_000){"The actual ZIP reader directory is unsupported"}
        if(count*4096L+8L*MIB>budget(context))throw NexusPhoneBudget.NotReady(NexusPhoneBudget.Readiness.MEMORY)
    }

    fun directory(context:Context,count:Int) {
        require(count>0)
        // Each page has a PNG and a receipt. The ZIP reader admits at most
        // 250,000 directory entries. Bound its simultaneous central records,
        // normalized path set and verification lookup by the actual phone.
        val entries=2L*count+1
        require(entries<=250_000L){"The review archive exceeds the supported ZIP directory."}
        if(entries*4096L+8L*MIB>budget(context))throw NexusPhoneBudget.NotReady(NexusPhoneBudget.Readiness.MEMORY)
    }
}
