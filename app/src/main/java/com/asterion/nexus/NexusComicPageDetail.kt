package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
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
    data class Tile(val bitmap:Bitmap,val source:Rect,val sourceWidth:Int,val sourceHeight:Int)

    fun read(visible:Window):Tile?{
        interrupted()
        verify.current()
        val w=decoder.width
        val h=decoder.height
        val crop=area(visible,w,h)?:return null
        val available=NexusDecodeBudget.region()
        val sample=sample(crop.width(),crop.height(),visible.horizontal,visible.viewportCross,
            visible.overviewCross,minOf(available.perDecodePixels,available.residentPixels))?:return null
        return decode(crop,sample,w,h)
    }

    /** Pages can be panned on both axes at once. Decode only that rectangle
     * through the same revision-checked lease as the continuous reader. */
    fun read(visible:NexusPageWindow):Tile?{
        interrupted()
        verify.current()
        val w=decoder.width
        val h=decoder.height
        val available=NexusDecodeBudget.region()
        val region=visible.region(w,h,minOf(available.perDecodePixels,available.residentPixels))?:return null
        return decode(Rect(region.left,region.top,region.right,region.bottom),region.sample,w,h)
    }

    private fun decode(crop:Rect,sample:Int,w:Int,h:Int):Tile{
        interrupted()
        val options=BitmapFactory.Options().apply{
            inSampleSize=sample
            inPreferredConfig=Bitmap.Config.ARGB_8888
        }
        val pixels=decoder.decodeRegion(crop,options)?:throw IOException("Comic detail codec unavailable")
        try{
            interrupted()
            verify.current()
            return Tile(pixels,crop,w,h)
        }catch(failure:Throwable){pixels.recycle();throw failure}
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
