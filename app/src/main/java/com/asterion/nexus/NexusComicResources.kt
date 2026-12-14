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
        check(!memory.lowMemory){"Memory is low. Resume with more free memory; completed pages are retained."}
        if(Build.VERSION.SDK_INT>=29){
            val power=checkNotNull(context.getSystemService(PowerManager::class.java))
            check(power.currentThermalStatus<PowerManager.THERMAL_STATUS_SEVERE){
                "Phone too warm for another native page. Resume after cooling."
            }
        }
        val r=Runtime.getRuntime()
        return available(r.maxMemory(),(r.totalMemory()-r.freeMemory()).coerceAtLeast(0L),memory.availMem,memory.threshold)
    }

    fun page(context:Context,width:Int,height:Int) {
        check(estimate(width,height)<=budget(context)){
            "Not enough memory for the two native page surfaces and OCR workspace. Completed pages are retained."
        }
    }

    fun directory(context:Context,count:Int) {
        require(count>0)
        // Each page has a PNG and a receipt. The ZIP reader admits at most
        // 250,000 directory entries. Bound its simultaneous central records,
        // normalized path set and verification lookup by the actual phone.
        val entries=2L*count+1
        require(entries<=250_000L){"The review archive exceeds the supported ZIP directory."}
        require(entries*4096L+8L*MIB<=budget(context)){
            "Not enough memory for the review archive directory. Resume when more memory is available."
        }
    }
}
