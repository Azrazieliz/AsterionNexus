package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Paint
import android.graphics.RectF
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONObject
import java.io.File

/** Exact immutable input illustration custody. A manually selected original
 * and a retained authored-project output use the same verified bytes, but a
 * production journal separately identifies who selected the reference. This
 * custody is neither an owner preference statement nor a training grant. */
internal data class E04Original(val sha:String,val bytes:Long,val width:Int,val height:Int,val mime:String){
    init{require(NexusCorpusProtocol.sha.matches(sha)&&bytes>0&&width>0&&height>0&&mime.startsWith("image/"))}
    fun json()=JSONObject().put("sha256",sha).put("bytes",bytes).put("width",width).put("height",height).put("mime",mime)
    companion object{
        fun read(row:JSONObject):E04Original{
            require(row.keys().asSequence().toSet()==setOf("sha256","bytes","width","height","mime"))
            return E04Original(row.getString("sha256"),row.getLong("bytes"),row.getInt("width"),row.getInt("height"),row.getString("mime"))
        }
        private fun dimensions(file:File):BitmapFactory.Options=BitmapFactory.Options().apply{
            inJustDecodeBounds=true;BitmapFactory.decodeFile(file.path,this)
            require(outWidth>0&&outHeight>0&&outMimeType?.startsWith("image/")==true){"Choose a decodable original illustration"}
        }
        /** Reference acquisition is exact by owner-selected bytes, not a
         * similar file or replacement at the same catalogue URL. */
        fun reopenExact(c:Context,sha:String,bytes:Long,signal:CancellationSignal):E04Original{
            val file=NexusRasterSurvey.original(c,sha,signal)
            require(file.length()==bytes)
            val d=dimensions(file)
            return E04Original(sha,bytes,d.outWidth,d.outHeight,checkNotNull(d.outMimeType))
        }
        fun captureExact(c:Context,uri:Uri,sha:String,bytes:Long,signal:CancellationSignal):E04Original{
            require(NexusCorpusProtocol.sha.matches(sha)&&bytes>0)
            require(NexusPhoneBudget.spendable(c.noBackupFilesDir)>=bytes){"Free space for the exact required original"}
            val file=NexusRasterSurvey.capture(c,uri,signal,bytes,expectedOriginalSha=sha,beforeRetain={
                require(it.length()==bytes);dimensions(it)
            },repairDamagedExact=true)
            require(file.length()==bytes)
            val d=dimensions(file);signal.throwIfCanceled()
            return E04Original(sha,bytes,d.outWidth,d.outHeight,checkNotNull(d.outMimeType))
        }
        fun capture(c:Context,uri:Uri,signal:CancellationSignal):E04Original{
            val allowance=NexusPhoneBudget.spendable(c.noBackupFilesDir)
            require(allowance>0){"Free space for the selected original illustration"}
            val file=NexusRasterSurvey.capture(c,uri,signal,allowance,beforeRetain={dimensions(it)})
            val d=dimensions(file);signal.throwIfCanceled()
            return E04Original(file.name.removeSuffix(".source"),file.length(),d.outWidth,d.outHeight,checkNotNull(d.outMimeType))
        }
    }
    fun sample(c:Context,w:Int,h:Int,signal:CancellationSignal):ByteArray{
        val file=NexusRasterSurvey.original(c,sha,signal)
        require(file.length()==bytes){"The retained illustration changed"}
        val opts=dimensions(file);require(opts.outWidth==width&&opts.outHeight==height&&opts.outMimeType==mime)
        val scale=minOf(w.toDouble()/width,h.toDouble()/height);val sw=width*scale;val sh=height*scale
        val available=Runtime.getRuntime().let{it.maxMemory()-it.totalMemory()+it.freeMemory()}
        require(Math.multiplyExact(w.toLong(),h.toLong())<=available/96){"Not enough current memory to project the illustration"}
        opts.inJustDecodeBounds=false;opts.inSampleSize=1;opts.inPreferredConfig=Bitmap.Config.ARGB_8888;opts.inScaled=false
        while(maxOf(width,height)/opts.inSampleSize/2>=maxOf(sw,sh).coerceAtLeast(1.0))opts.inSampleSize=Math.multiplyExact(opts.inSampleSize,2)
        signal.throwIfCanceled();val decoded=checkNotNull(BitmapFactory.decodeFile(file.path,opts))
        try{val target=Bitmap.createBitmap(w,h,Bitmap.Config.ARGB_8888)
            try{val x=(w-sw).toFloat()/2;val y=(h-sh).toFloat()/2
                Canvas(target).drawBitmap(decoded,null,RectF(x,y,w-x,h-y),Paint(Paint.FILTER_BITMAP_FLAG))
                val result=ByteArray(Math.multiplyExact(Math.multiplyExact(w,h),4));val row=IntArray(w)
                repeat(h){line->signal.throwIfCanceled();target.getPixels(row,0,w,0,line,w,1)
                    for((col,pixel) in row.withIndex()){val i=(line*w+col)*4
                        result[i]=(pixel ushr 16).toByte();result[i+1]=(pixel ushr 8).toByte();result[i+2]=pixel.toByte();result[i+3]=(pixel ushr 24).toByte()}}
                return result
            }finally{target.recycle()}
        }finally{decoded.recycle()}
    }
}
internal data class E04OriginalKey(val frame:Int,val original:E04Original){
    init{require(frame>=0)}
    fun json()=JSONObject().put("frame",frame).put("original",original.json())
    companion object{fun read(row:JSONObject):E04OriginalKey{
        require(row.keys().asSequence().toSet()==setOf("frame","original"))
        return E04OriginalKey(row.getInt("frame"),E04Original.read(row.getJSONObject("original")))
    }}
}
