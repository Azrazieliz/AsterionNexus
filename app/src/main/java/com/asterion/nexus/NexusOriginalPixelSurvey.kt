package com.asterion.nexus

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.BitmapRegionDecoder
import android.graphics.Rect
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/** Full encoded-raster observation independent of preview size. Each cell
 * integrates all of its native pixels, including transparent pixels. This
 * is measured evidence, not a claim of semantic identity or artistic truth. */
internal object NexusOriginalPixelSurvey {
    internal class Accumulator(val width:Int,val height:Int,private val directional:Boolean=false){
        init{
            require(width>0&&height>0&&Math.multiplyExact(width.toLong(),height.toLong())<=Long.MAX_VALUE/65025L)
            require(NexusJournalWire.admitLocal(Math.multiplyExact(width.toLong(),8L),2))
        }
        private val cells=Array(256){LongArray(9)}
        private val above=IntArray(width)
        private val tensor=if(directional)Array(256){LongArray(4)}else null
        private var next=0
        fun accept(row:IntArray,y:Int){
            require(row.size==width&&y==next&&y<height)
            var left=0
            for(x in row.indices){
                val pixel=row[x]
                val a=pixel ushr 24
                val r=pixel ushr 16 and 255;val g=pixel ushr 8 and 255;val b=pixel and 255
                val l=(54*r+183*g+19*b+128) ushr 8
                val index=(16L*y/height*16+16L*x/width).toInt()
                val cell=cells[index]
                cell[0]++;cell[1]+=a.toLong();cell[2]+=l.toLong();cell[3]+=(l*l).toLong()
                if(x>0)cell[4]+=kotlin.math.abs(l-left).toLong()
                if(y>0)cell[5]+=kotlin.math.abs(l-above[x]).toLong()
                if(tensor!=null&&x>0&&y>0){
                    val dx=(l-left).toLong();val dy=(l-above[x]).toLong()
                    val t=tensor[index]
                    t[0]++;t[1]+=dx*dx;t[2]+=dy*dy;t[3]+=dx*dy
                }
                cell[6]+=(r-g).toLong();cell[7]+=(b-g).toLong()
                if(a<255)cell[8]++
                above[x]=l;left=l
            }
            next++
        }
        fun finish():JSONObject{
            require(next==height)
            val count=Math.multiplyExact(width.toLong(),height.toLong())
            require(cells.sumOf{it[0]}==count)
            return JSONObject().put("schema","nexus.original-pixel-survey/1")
                .put("coordinateSystem","encoded-raster").put("width",width).put("height",height).put("pixels",count)
                .put("completeNativeResolution",true).put("cells",JSONArray(cells.map{JSONArray(it.toList())}))
                .put("fields",JSONArray(listOf("count","alphaSum","luminanceSum","luminanceSquaredSum",
                    "horizontalDifference","verticalDifference","redMinusGreen","blueMinusGreen","nonOpaqueCount")))
                .apply{tensor?.let{put("directionalStructure",JSONObject().put("schema","nexus.original-luminance-structure-tensor/1")
                    .put("fields",JSONArray(listOf("jointNativeNeighbors","horizontalSquare","verticalSquare","crossProduct")))
                    .put("cells",JSONArray(it.map{cell->JSONArray(cell.toList())})))}}
        }
    }
    @Suppress("DEPRECATION")
    fun measure(file:File,signal:CancellationSignal,directional:Boolean=false):JSONObject{
        signal.throwIfCanceled()
        val region=try{BitmapRegionDecoder.newInstance(file.path,false)}
            catch(_:java.io.IOException){null}
            catch(_:IllegalArgumentException){null}
            catch(_:UnsupportedOperationException){null}
        if(region!=null)try{
            val w=region.width;val h=region.height;val accum=Accumulator(w,h,directional)
            val row=IntArray(w)
            val options=BitmapFactory.Options().apply{inPreferredConfig=Bitmap.Config.ARGB_8888;inScaled=false;inSampleSize=1}
            val rowBytes=Math.multiplyExact(w.toLong(),4L)
            val workspace=NexusJournalWire.residentLimit(4)
            if(workspace.toLong()<rowBytes)throw NexusResidentBudget.MemoryPressure()
            val strip=(workspace/rowBytes).coerceIn(1,256).toInt()
            var top=0
            while(top<h){
                signal.throwIfCanceled()
                val bottom=minOf(h.toLong(),top.toLong()+strip).toInt()
                val bitmap=checkNotNull(region.decodeRegion(Rect(0,top,w,bottom),options))
                try{
                    require(bitmap.width==w&&bitmap.height==bottom-top)
                    for(y in top until bottom){signal.throwIfCanceled();bitmap.getPixels(row,0,w,0,y-top,w,1);accum.accept(row,y)}
                }finally{bitmap.recycle()}
                top=bottom
            }
            return accum.finish()
        }finally{region.recycle()}
        // Some actual image codecs cannot region-decode. Use the complete
        // original in memory only when the physical process can admit it.
        val bounds=BitmapFactory.Options().apply{inJustDecodeBounds=true}
        BitmapFactory.decodeFile(file.path,bounds)
        require(bounds.outWidth>0&&bounds.outHeight>0)
        val area=Math.multiplyExact(bounds.outWidth.toLong(),bounds.outHeight.toLong())
        require(NexusJournalWire.admitLocal(Math.multiplyExact(area,4L),3))
        val options=BitmapFactory.Options().apply{inPreferredConfig=Bitmap.Config.ARGB_8888;inScaled=false;inSampleSize=1}
        val bitmap=checkNotNull(BitmapFactory.decodeFile(file.path,options))
        try{
            require(bitmap.width==bounds.outWidth&&bitmap.height==bounds.outHeight)
            val accum=Accumulator(bitmap.width,bitmap.height,directional);val row=IntArray(bitmap.width)
            for(y in 0 until bitmap.height){signal.throwIfCanceled();bitmap.getPixels(row,0,bitmap.width,0,y,bitmap.width,1);accum.accept(row,y)}
            return accum.finish()
        }finally{bitmap.recycle()}
    }
}
