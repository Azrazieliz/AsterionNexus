package com.asterion.nexus

import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Shared literal alpha support representation; independent of Android IO. */
internal object NexusAnimationVisibilityBits {
    fun stride(w:Int,h:Int):Int{
        require(w>0&&h>0);val pixels=Math.multiplyExact(w.toLong(),h.toLong())
        return Math.toIntExact(Math.addExact(pixels,7)/8)
    }
    fun pack(rgba:ByteArray,w:Int,h:Int,frames:Int):ByteArray{
        require(frames>0);val pixels=Math.multiplyExact(w,h);val frameBytes=Math.multiplyExact(pixels,4)
        require(rgba.size==Math.multiplyExact(frameBytes,frames))
        val row=stride(w,h);val result=ByteArray(Math.multiplyExact(row,frames))
        for(f in 0 until frames)for(i in 0 until pixels){
            // Exact threshold of the existing native reciprocal observer.
            if((rgba[f*frameBytes+i*4+3].toInt() and 255)>=128){val at=f*row+i/8;result[at]=(result[at].toInt() or (1 shl (i%8))).toByte()}
        }
        return result
    }
    fun header(w:Int,h:Int,frames:Int)=ByteBuffer.allocate(16).order(ByteOrder.LITTLE_ENDIAN).put(byteArrayOf(65,52,86,49)).putInt(w).putInt(h).putInt(frames).array()
    fun bytes(w:Int,h:Int,frames:Int)=Math.addExact(16L,Math.multiplyExact(stride(w,h).toLong(),frames.toLong()))
}
