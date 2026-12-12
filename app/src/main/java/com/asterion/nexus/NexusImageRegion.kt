package com.asterion.nexus

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.Rect
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.min
import kotlin.math.max
import kotlin.math.roundToInt

/** Geometry and crop decoding for selected-original zoom. The target raster
 * tracks the screen scale up to native resolution; the returned bitmap contains
 * only the visible rectangle (plus a small pan margin), not the full raster.
 */
internal object NexusImageRegion {
    data class Request(val targetWidth:Int,val targetHeight:Int,val left:Int,val top:Int,val right:Int,val bottom:Int)
    data class Tile(val request:Request,val bitmap:Bitmap)
    fun request(originalW:Int,originalH:Int,viewW:Float,viewH:Float,left:Float,top:Float,imageW:Float,imageH:Float):Request?{
        if(originalW<=0||originalH<=0||viewW<=0||viewH<=0||imageW<=0||imageH<=0||
            !listOf(viewW,viewH,left,top,imageW,imageH).all{it.isFinite()})return null
        val ratio=min(1.0,min(imageW.toDouble()/originalW,imageH.toDouble()/originalH))
        val tw=(originalW*ratio).roundToInt().coerceAtLeast(1)
        val th=(originalH*ratio).roundToInt().coerceAtLeast(1)
        // Quantize the bounds to a modest tile margin. Nearby pan positions
        // reuse the same request rather than scheduling an identical decode.
        val q=128
        fun lower(x:Double,n:Int)=(floor(x/q)*q).toInt().coerceIn(0,n)
        fun upper(x:Double,n:Int)=(ceil(x/q)*q).toInt().coerceIn(0,n)
        val x0=lower((-left/imageW*tw).toDouble(),tw)
        val y0=lower((-top/imageH*th).toDouble(),th)
        val x1=upper(((viewW-left)/imageW*tw).toDouble(),tw)
        val y1=upper(((viewH-top)/imageH*th).toDouble(),th)
        if(x1<=x0||y1<=y0)return null
        return Request(tw,th,x0,y0,x1,y1)
    }
    private val decoders=java.util.concurrent.Semaphore(2,true)
    fun decode(source:ImageDecoder.Source,r:Request):Tile{
        val pixels=(r.right.toLong()-r.left)*(r.bottom.toLong()-r.top)
        require(r.targetWidth>0&&r.targetHeight>0&&r.left>=0&&r.top>=0&&
            r.right<=r.targetWidth&&r.bottom<=r.targetHeight&&r.right>r.left&&r.bottom>r.top&&pixels<=NexusDecodeBudget.pixels(false,true).toLong()){
            "Original detail exceeds the visible decode budget"
        }
        decoders.acquire()
        try{
        if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()
        val bitmap=ImageDecoder.decodeBitmap(source){decoder,_,_->
            decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setTargetSize(r.targetWidth,r.targetHeight)
            decoder.setCrop(Rect(r.left,r.top,r.right,r.bottom))
        }
        check(bitmap.width==r.right-r.left&&bitmap.height==r.bottom-r.top){"Unexpected crop dimensions"}
        if(Thread.currentThread().isInterrupted){bitmap.recycle();throw java.io.InterruptedIOException()}
        return Tile(r,bitmap)
        }finally{decoders.release()}
    }
}
