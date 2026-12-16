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
    /** A continuous item is often several screens long. Keep its full
     * coordinate system for gestures and drawing but decode just the
     * visible span. Empty means no visible original; null is a full page. */
    data class Slice(val horizontal:Boolean,val extent:Int,val start:Int,val end:Int){
        val pixels get()=end-start
        val centerShift get()=(start.toFloat()+end-extent)/2f
        fun matches(width:Float,height:Float)=start>=0&&end>start&&end<=extent&&
            extent.toFloat()==(if(horizontal)width else height)
    }
    val hidden=Slice(false,0,0,0)
    fun slice(horizontal:Boolean,rtl:Boolean,offset:Int,size:Int,start:Int,end:Int):Slice{
        if(size<=0||start>=end)return hidden
        val lo=(start.toLong()-offset).coerceIn(0L,size.toLong()).toInt()
        val hi=(end.toLong()-offset).coerceIn(0L,size.toLong()).toInt()
        if(lo>=hi)return hidden
        return if(horizontal&&rtl)Slice(true,size,size-hi,size-lo) else Slice(horizontal,size,lo,hi)
    }

    data class Projection(val left:Int,val top:Int,val right:Int,val bottom:Int){
        val visible get()=left<right&&top<bottom
    }
    data class Request(val targetWidth:Int,val targetHeight:Int,val left:Int,val top:Int,val right:Int,val bottom:Int){
        val pixels get()=(right.toLong()-left)*(bottom.toLong()-top)
        val valid get()=targetWidth>0&&targetHeight>0&&left>=0&&top>=0&&right<=targetWidth&&bottom<=targetHeight&&right>left&&bottom>top

        /** Use the same rounded edges to clear the overview and draw every
         * tile, including the last odd edge of a reduced detail window. */
        fun project(x:Float,y:Float,width:Float,height:Float):Projection{
            fun col(edge:Int)=(x+width.toDouble()*edge/targetWidth).roundToInt()
            fun row(edge:Int)=(y+height.toDouble()*edge/targetHeight).roundToInt()
            return Projection(col(left),row(top),col(right),row(bottom))
        }
    }
    data class Tile(val request:Request,val bitmap:Bitmap)
    data class Window(val requested:Request,val effective:Request,val crops:List<Tile>){
        val reduced get()=requested!=effective
        fun discardUnpublished(){for(tile in crops)tile.bitmap.recycle()}
    }
    /** Reproject both edges as integer fractions. An odd pixel at a source
     * boundary must remain inside the requested viewport after downsampling. */
    internal fun fit(source:Request,capacity:Long):Request{
        require(source.valid&&capacity>0)
        if(source.pixels<=capacity)return source
        var factor=kotlin.math.sqrt(capacity.toDouble()/source.pixels)
        while(true){
            val w=max(1,(source.targetWidth*factor).toInt())
            val h=max(1,(source.targetHeight*factor).toInt())
            val next=Request(w,h,
                (source.left.toLong()*w/source.targetWidth).toInt(),
                (source.top.toLong()*h/source.targetHeight).toInt(),
                ((source.right.toLong()*w+source.targetWidth-1L)/source.targetWidth).toInt(),
                ((source.bottom.toLong()*h+source.targetHeight-1L)/source.targetHeight).toInt())
            check(next.valid)
            if(next.pixels<=capacity)return next
            // Rounding outward can add two pixels per edge. Ensure progress
            // even for a single-pixel-wide, extremely tall original.
            factor*=min(.98,kotlin.math.sqrt(capacity.toDouble()/next.pixels))
        }
    }
    /** Split in target-raster coordinates. The shared edges are exact:
     * no duplicate pixels, uncovered seam, entire-source buffer or upscaling. */
    internal fun partition(area:Request,maxPixels:Long):List<Request>{
        require(area.valid&&maxPixels>0)
        val output=ArrayList<Request>()
        fun split(r:Request){
            val w=r.right-r.left
            val h=r.bottom-r.top
            if(r.pixels<=maxPixels&&max(w,h)<=4096){output.add(r);return}
            if(w>=h){
                val seam=r.left+w/2
                split(r.copy(right=seam));split(r.copy(left=seam))
            }else{
                val seam=r.top+h/2
                split(r.copy(bottom=seam));split(r.copy(top=seam))
            }
        }
        split(area)
        return output
    }
    fun window(original:NexusOriginalImage.Decoded,requested:Request):Window{
        val budget=NexusDecodeBudget.region()
        require(budget.perDecodePixels>=4096){"Not enough memory for image detail"}
        val area=fit(requested,budget.residentPixels)
        val parts=partition(area,budget.perDecodePixels)
        val ready=ArrayList<Tile>(parts.size)
        try{
            // Verify the same lease around the entire group, never expose a
            // partial mosaic whose trailing revision check did not succeed.
            original.withSource{source->
                for(part in parts){
                    if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()
                    ready.add(decode(source,part))
                }
            }
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()
            return Window(requested,area,ready)
        }catch(error:Throwable){
            for(tile in ready)tile.bitmap.recycle()
            throw error
        }
    }
    fun request(originalW:Int,originalH:Int,viewW:Float,viewH:Float,left:Float,top:Float,imageW:Float,imageH:Float,
                visible:Slice?=null):Request?{
        if(originalW<=0||originalH<=0||viewW<=0||viewH<=0||imageW<=0||imageH<=0||
            !listOf(viewW,viewH,left,top,imageW,imageH).all{it.isFinite()})return null
        if(visible?.matches(viewW,viewH)==false)return null
        val x=visible?.takeIf{it.horizontal}
        val y=visible?.takeUnless{it.horizontal}
        val minX=(x?.start?:0).toDouble()-left
        val minY=(y?.start?:0).toDouble()-top
        val maxX=(x?.end?.toDouble()?:viewW.toDouble())-left
        val maxY=(y?.end?.toDouble()?:viewH.toDouble())-top
        // A margin must not turn a letterbox-only viewport into a read.
        if(maxX<=0||maxY<=0||minX>=imageW||minY>=imageH)return null
        val ratio=min(1.0,min(imageW.toDouble()/originalW,imageH.toDouble()/originalH))
        val tw=(originalW*ratio).roundToInt().coerceAtLeast(1)
        val th=(originalH*ratio).roundToInt().coerceAtLeast(1)
        // Quantize the bounds to a modest tile margin. Nearby pan positions
        // reuse the same request rather than scheduling an identical decode.
        val q=128
        fun lower(x:Double,n:Int)=(floor(x/q)*q).toInt().coerceIn(0,n)
        fun upper(x:Double,n:Int)=(ceil(x/q)*q).toInt().coerceIn(0,n)
        val x0=lower(minX*tw/imageW,tw)
        val y0=lower(minY*th/imageH,th)
        val x1=upper(maxX*tw/imageW,tw)
        val y1=upper(maxY*th/imageH,th)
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
        if(bitmap.width!=r.right-r.left||bitmap.height!=r.bottom-r.top){
            bitmap.recycle()
            throw java.io.IOException("Unexpected crop dimensions")
        }
        if(Thread.currentThread().isInterrupted){bitmap.recycle();throw java.io.InterruptedIOException()}
        return Tile(r,bitmap)
        }finally{decoders.release()}
    }
}
