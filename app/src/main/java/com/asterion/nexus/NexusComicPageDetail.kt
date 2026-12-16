package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.Rect
import android.graphics.RectF
import android.os.ParcelFileDescriptor
import com.openlocal.office.core.FgRounderOriginalPreviews
import java.io.Closeable
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException

/** Detail for one exact comic member at a time. The full strip is still a
 * cheap overview; only the settled visible rectangle is decoded in detail.
 * Use the existing locked, private encoded-source slots rather than copying
 * a large compressed member into the Java or native bitmap heap. */
internal class NexusComicPageDetail private constructor(
    private val lease:FgRounderOriginalPreviews.OriginalSourceLease,
    private val descriptor:ParcelFileDescriptor,
    private val decoder:BitmapRegionDecoder,
    private val verify:Verify
):Closeable{
    fun interface Verify{@Throws(IOException::class) fun current()}
    data class Window(val horizontal:Boolean,val pageExtent:Int,val start:Int,val end:Int,
                      val viewportCross:Int,val overviewCross:Int)
    data class Crop(val bitmap:Bitmap,val source:Rect)

    /** A single verified viewport, not an independent cache per crop. Both
     * reading modes draw through the exact original coordinate transform.
     * Do not stack transparent original art on top of its own overview. */
    class Tile(private val crops:List<Crop>,private val source:Rect,
               private val sourceWidth:Int,private val sourceHeight:Int){
        private val destination=RectF()
        private val filter=Paint(Paint.FILTER_BITMAP_FLAG)
        fun draw(canvas:Canvas,left:Float,top:Float,width:Float,height:Float,overview:()->Unit){
            fun project(region:Rect){
                // Project before rounding. A cell at the far end of a long
                // strip may have a large negative origin in page pixels.
                destination.set((left+width.toDouble()*region.left/sourceWidth).toFloat(),
                    (top+height.toDouble()*region.top/sourceHeight).toFloat(),
                    (left+width.toDouble()*region.right/sourceWidth).toFloat(),
                    (top+height.toDouble()*region.bottom/sourceHeight).toFloat())
            }
            project(source)
            val saved=canvas.save()
            try{
                canvas.clipOutRect(destination)
                overview()
            }finally{canvas.restoreToCount(saved)}
            for(crop in crops){
                project(crop.source)
                canvas.drawBitmap(crop.bitmap,null,destination,filter)
            }
        }
        // Never recycle a frame that has been submitted to the renderer.
        fun discardUnpublished(){for(crop in crops)crop.bitmap.recycle()}
    }

    fun read(visible:Window):Tile?{
        interrupted()
        verify.current()
        val w=decoder.width
        val h=decoder.height
        val crop=area(visible,w,h)?:return null
        val available=NexusDecodeBudget.region()
        val sample=sample(crop.width(),crop.height(),visible.horizontal,visible.viewportCross,
            visible.overviewCross,available.residentPixels)?:return null
        return decode(crop,sample,w,h,available)
    }

    /** Pages can be panned on both axes at once. Decode only that rectangle
     * through the same revision-checked lease as the continuous reader. */
    fun read(visible:NexusPageWindow):Tile?{
        interrupted()
        verify.current()
        val w=decoder.width
        val h=decoder.height
        val available=NexusDecodeBudget.region()
        val region=visible.region(w,h,available.residentPixels)?:return null
        return decode(Rect(region.left,region.top,region.right,region.bottom),region.sample,w,h,available)
    }

    private fun decode(crop:Rect,sample:Int,w:Int,h:Int,budget:NexusDecodeBudget.RegionBudget):Tile{
        interrupted()
        val parts=parts(crop.width(),crop.height(),sample,budget)
        val ready=ArrayList<Crop>(parts.size)
        var charged=0L
        try{
            for(part in parts){
                interrupted()
                val region=Rect(crop.left+part.left,crop.top+part.top,
                    crop.left+part.right,crop.top+part.bottom)
                val expectedW=extent(region.width(),sample)
                val expectedH=extent(region.height(),sample)
                val live=NexusDecodeBudget.region()
                check(expectedW.toLong()*expectedH<=live.perDecodePixels &&
                    charged+expectedW.toLong()*expectedH<=live.residentPixels)
                val options=BitmapFactory.Options().apply{
                    inSampleSize=sample
                    inPreferredConfig=Bitmap.Config.ARGB_8888
                }
                val pixels=decoder.decodeRegion(region,options)?:throw IOException("Comic detail codec unavailable")
                try{
                    val count=pixels.width.toLong()*pixels.height
                    charged=Math.addExact(charged,count)
                    // A sampled odd outer edge may round down by one pixel.
                    check(pixels.width in maxOf(1,region.width()/sample)..expectedW &&
                        pixels.height in maxOf(1,region.height()/sample)..expectedH &&
                        count<=budget.perDecodePixels && charged<=budget.residentPixels)
                    ready.add(Crop(pixels,region))
                }catch(failure:Throwable){pixels.recycle();throw failure}
            }
            // Never expose a partial or obsolete set, even on the last edge.
            interrupted();verify.current();interrupted()
            return Tile(ready,crop,w,h)
        }catch(failure:Throwable){
            for(part in ready)part.bitmap.recycle()
            throw failure
        }
    }

    override fun close(){
        try{decoder.recycle()}finally{try{descriptor.close()}finally{lease.close()}}
    }

    companion object{
        @JvmStatic fun open(context:Context,input:InputStream,length:Long,width:Int,height:Int,
                            verify:Verify):NexusComicPageDetail{
            var lease:FgRounderOriginalPreviews.OriginalSourceLease?=null
            var descriptor:ParcelFileDescriptor?=null
            var decoder:BitmapRegionDecoder?=null
            try{
                val staged=input.use{
                    interrupted();verify.current()
                    FgRounderOriginalPreviews.stageOriginal(context,it,length).also{lease=it}
                }
                interrupted();verify.current()
                val file=staged.readDescriptor().also{descriptor=it}
                @Suppress("DEPRECATION")
                val raster=BitmapRegionDecoder.newInstance(file.fileDescriptor,false)
                    ?.also{decoder=it}?:throw IOException("Comic detail codec unavailable")
                if(raster.width!=width||raster.height!=height)throw IOException("Comic page geometry changed")
                interrupted();verify.current()
                return NexusComicPageDetail(staged,file,raster,verify)
            }catch(failure:Throwable){
                try{decoder?.recycle()}catch(close:Exception){failure.addSuppressed(close)}
                try{descriptor?.close()}catch(close:Exception){failure.addSuppressed(close)}
                try{lease?.close()}catch(close:Exception){failure.addSuppressed(close)}
                throw failure
            }
        }

        private fun interrupted(){
            if(Thread.currentThread().isInterrupted)throw InterruptedIOException("Comic detail cancelled")
        }

        private fun extent(value:Int,sample:Int)=((value.toLong()+sample-1)/sample).toInt()

        /** Partition the *sampled* visible rectangle, then return member
         * coordinates relative to that rectangle. Interior edges stay on the
         * sample grid and the final odd source pixel is never lost. */
        internal fun parts(width:Int,height:Int,sample:Int,budget:NexusDecodeBudget.RegionBudget):List<NexusImageRegion.Request>{
            require(width>0 && height>0 && sample in 1..128 && sample.countOneBits()==1)
            val w=extent(width,sample)
            val h=extent(height,sample)
            require(w<=4096 && h<=4096 && w.toLong()*h<=budget.residentPixels && budget.perDecodePixels>=4096)
            val visible=NexusImageRegion.Request(w,h,0,0,w,h)
            return NexusImageRegion.partition(visible,budget.perDecodePixels).map{part->
                NexusImageRegion.Request(width,height,part.left*sample,part.top*sample,
                    minOf(width,part.right*sample),minOf(height,part.bottom*sample))
            }
        }

        internal fun area(visible:Window,w:Int,h:Int):Rect?{
            if(w<=0||h<=0||visible.start<0||visible.end<=visible.start||visible.end>visible.pageExtent)return null
            val axis=if(visible.horizontal)w else h
            val lo=(visible.start.toLong()*axis/visible.pageExtent).toInt()
            val hi=((visible.end.toLong()*axis+visible.pageExtent-1)/visible.pageExtent).toInt()
            return if(visible.horizontal)Rect(lo,0,hi,h)else Rect(0,lo,w,hi)
        }

        internal fun sample(width:Int,height:Int,horizontal:Boolean,screenCross:Int,overviewCross:Int,budget:Long):Int?{
            if(width<=0||height<=0||screenCross<=overviewCross||budget<=0L)return null
            val nativeCross=if(horizontal)height else width
            var scale=1
            while(scale<128&&nativeCross/(scale*2)>=screenCross)scale*=2
            while(scale<=128){
                val w=(width.toLong()+scale-1)/scale
                val h=(height.toLong()+scale-1)/scale
                val cross=if(horizontal)h else w
                // A smaller re-decode is not a useful upgrade and must
                // not replace the already verified overview.
                if(cross<=overviewCross)return null
                if(w<=4096&&h<=4096&&w*h<=budget)return scale
                scale*=2
            }
            return null
        }
    }
}
