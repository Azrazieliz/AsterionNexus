package com.asterion.nexus

import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/** The same true original-pixel projection serves E01 output and an approved
 * Library artwork. It keeps aspect ratio, uses the native coverage projection
 * and binds the actual pixels in the independently observed encoder receipt. */
internal object NexusArtworkFeatureProjection {
    data class Source(val pixels:ByteArray,val fitted:JSONArray)
    fun project(raw:File,w:Int,h:Int,tw:Int,th:Int,signal:CancellationSignal):Source{
        require(raw.isFile&&raw.length()==NexusCanvasCapacity.pixels(w,h)*4&&tw>0&&th>0)
        val fitW=if(tw.toLong()*h>th.toLong()*w)(th.toLong()*w/h).coerceIn(1,tw.toLong()).toInt() else tw
        val fitH=if(tw.toLong()*h<th.toLong()*w)(tw.toLong()*h/w).coerceIn(1,th.toLong()).toInt() else th
        val observed=RandomAccessFile(raw,"r").use{file->
            NexusCanvasProjection.project(file,w,h,0,0,fitW,fitH,fitW,fitH,true,signal::throwIfCanceled)
        }
        val pixels=ByteArray(Math.multiplyExact(Math.multiplyExact(tw,th),4))
        val left=(tw-fitW)/2;val top=(th-fitH)/2
        for(row in 0 until fitH){
            signal.throwIfCanceled()
            observed.copyInto(pixels,((top+row)*tw+left)*4,row*fitW*4,(row+1)*fitW*4)
        }
        return Source(pixels,JSONArray(listOf(left,top,fitW,fitH)))
    }
    fun wire(source:Source):String{
        val digits="0123456789abcdef"
        return buildString(source.pixels.size*2){for(b in source.pixels){append(digits[(b.toInt() ushr 4) and 15]);append(digits[b.toInt() and 15])}}
    }
    fun verify(actual:JSONObject,source:Source,revision:String,head:String,tw:Int,th:Int,fullSha:String):JSONObject{
        require(actual.getString("schema")=="asterion.artwork-learned-preference-features/1"&&
            actual.getString("revision")==revision&&actual.getString("artworkHead")==head&&
            actual.getString("projectionRgbaSha256")==NexusCorpusProtocol.hex(MessageDigest.getInstance("SHA-256").digest(source.pixels))&&
            actual.getString("artisticAcceptance")=="unreviewed")
        val features=actual.getJSONArray("features")
        require(features.length() in 1..80&&(0 until features.length()).all{features.getDouble(it).isFinite()})
        return actual.put("fullRasterSha256",fullSha).put("projectionResolution",JSONArray(listOf(tw,th))).put("fittedRegion",source.fitted)
    }
}
