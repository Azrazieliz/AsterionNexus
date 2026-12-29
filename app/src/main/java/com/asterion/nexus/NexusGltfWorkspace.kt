package com.asterion.nexus

import android.app.ActivityManager
import android.content.Context

/** Capacity is measured for this opening, not a model-format maximum.
 * Keep independent reserves for Android/native/GPU work and Java parsing.
 * On Android direct buffers can also occupy nonmoving managed memory. */
internal object NexusGltfWorkspace {
    data class Admission(val sourceBytes:Long,val metadataBytes:Long,val renderBytes:Long)
    @JvmStatic fun heapRoom():Long{
        val vm=Runtime.getRuntime()
        return (vm.maxMemory()-vm.totalMemory()+vm.freeMemory()-maxOf(16L shl 20,vm.maxMemory()/8)).coerceAtLeast(0L)
    }
    private fun nativeRoom(c:Context):Long{
        val info=ActivityManager.MemoryInfo()
        (c.getSystemService(ActivityManager::class.java)?:return 0L).getMemoryInfo(info)
        if(info.lowMemory)return 0L
        return (info.availMem-maxOf(info.threshold,info.totalMem/8)).coerceAtLeast(0L)
    }
    fun direct(c:Context):Admission{
        val heap=heapRoom();val device=nativeRoom(c)
        // Source direct allocation, JSON, validators, renderer and upload
        // working copies have separate live capacity.
        return Admission(minOf(heap/2,device/5,Int.MAX_VALUE-16L),minOf(heap/10,device/20),
            minOf(device/3,Int.MAX_VALUE-16L))
    }
    fun bridgeBytes(c:Context):Long=minOf(nativeRoom(c)/6,Int.MAX_VALUE-16L)
    @JvmStatic fun conversionLimit(c:Context):Int=minOf(heapRoom()/5,nativeRoom(c)/8,Int.MAX_VALUE-16L).coerceAtLeast(0L).toInt()
    @JvmStatic fun conversionLimit():Int=(heapRoom()/5).coerceIn(0L,Int.MAX_VALUE-16L).toInt()
}
