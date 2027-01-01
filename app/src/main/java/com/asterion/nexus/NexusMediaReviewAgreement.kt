package com.asterion.nexus

import android.media.MediaExtractor
import android.media.MediaFormat
import android.media.MediaMetadataRetriever
import android.graphics.Bitmap
import org.json.JSONObject
import java.io.File
import java.io.InterruptedIOException
import kotlin.math.*

/** A decoded similarity witness is an invitation to inspect real originals,
 * never an edition or destructive equivalence proof. */
internal object NexusMediaReviewAgreement {
    private fun active(stop:()->Boolean){if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Media comparison paused")}
    private data class Tracks(val duration:Long,val audio:Int?,val video:Boolean)
    private fun tracks(file:File):Tracks?=tracks{it.setDataSource(file.path)}
    private fun tracks(bind:(MediaExtractor)->Unit):Tracks?{
        val ex=MediaExtractor()
        try{
            bind(ex)
            var duration=0L;var audio:Int?=null;var video=false
            for(i in 0 until ex.trackCount){
                val f=ex.getTrackFormat(i);val mime=f.getString(MediaFormat.KEY_MIME).orEmpty()
                if(mime.startsWith("audio/")&&audio==null)audio=i
                if(mime.startsWith("video/"))video=true
                if((mime.startsWith("audio/")||mime.startsWith("video/"))&&f.containsKey(MediaFormat.KEY_DURATION))
                    duration=maxOf(duration,f.getLong(MediaFormat.KEY_DURATION))
            }
            return if(duration>0&&(audio!=null||video))Tracks(duration/1000L,audio,video)else null
        }finally{ex.release()}
    }
    private fun visualFrame(retriever:MediaMetadataRetriever,at:Long):IntArray?{
        val frame=retriever.getScaledFrameAtTime(at*1000L,MediaMetadataRetriever.OPTION_CLOSEST,32,18)?:return null
        try{
            val scaled=Bitmap.createScaledBitmap(frame,32,18,true)
            try{return IntArray(32*18).also{scaled.getPixels(it,0,32,0,0,32,18)}}
            finally{if(scaled!==frame)scaled.recycle()}
        }finally{frame.recycle()}
    }
    data class Discovery(val durationMs:Long,val keys:Set<String>)
    /** Content-only candidate retrieval. Scheduled separately from pair
     * comparisons so recovery keeps its own durable member frontier. */
    fun discovery(source:android.media.MediaDataSource,stop:()->Boolean):Discovery {
        // Each native decoder closes its wrapper, but the caller owns this
        // bounded exact-range source. The same cache survives frame/audio
        // inspection without staging the entire original into a temp file.
        val failure=java.util.concurrent.atomic.AtomicReference<java.io.IOException?>()
        fun borrowed()=object:android.media.MediaDataSource(){
            override fun readAt(position:Long,buffer:ByteArray,offset:Int,size:Int):Int {
                active(stop)
                return try{source.readAt(position,buffer,offset,size)}catch(e:java.io.IOException){failure.compareAndSet(null,e);throw e}
            }
            override fun getSize()=source.size
            override fun close()=Unit
        }
        val result=discoveryBound(stop,{it.setDataSource(borrowed())},{it.setDataSource(borrowed())}){track,start,end->
            NexusEpisodePcm.read(borrowed(),track,start,end,stop)
        }
        failure.get()?.let{throw it}
        return result
    }
    private fun discoveryBound(stop:()->Boolean,bindExtractor:(MediaExtractor)->Unit,bindRetriever:(MediaMetadataRetriever)->Unit,
                               audio:(Int,Long,Long)->FloatArray):Discovery {
        active(stop)
        val source=tracks(bindExtractor)?:throw java.io.IOException("No decodable media track for comparison discovery")
        val duration=source.duration
        if(duration<=0)throw java.io.IOException("Media duration unavailable")
        val keys=linkedSetOf<String>()
        if(source.video){
            val retriever=MediaMetadataRetriever()
            try{
                bindRetriever(retriever)
                for((window,at) in (1..5).map{duration*it/6}.distinct().withIndex()){
                    active(stop)
                    val pixels=visualFrame(retriever,at)?:throw java.io.IOException("Media candidate frame unavailable")
                    NexusMediaDiscoveryFingerprint.video(pixels).forEach{keys+="v:$window:$it"}
                }
            }finally{retriever.release()}
        }
        if(source.audio!=null){
            val length=minOf(3500L,(duration*4/10).coerceAtLeast(1L))
            for((window,start) in listOf((duration-length)/6,(duration-length)/2,(duration-length)*5/6).distinct().withIndex()){
                active(stop)
                val samples=audio(source.audio,start,start+length)
                NexusMediaDiscoveryFingerprint.audio(samples).forEach{keys+="a:$window:$it"}
            }
        }
        active(stop)
        return Discovery(duration,keys)
    }
    fun compare(left:File,right:File,stop:()->Boolean):JSONObject?{
        active(stop)
        val a=tracks(left)?:throw java.io.IOException("First original has no available decoded track")
        val b=tracks(right)?:throw java.io.IOException("Second original has no available decoded track")
        if(a.video!=b.video||abs(a.duration-b.duration)>maxOf(100L,minOf(a.duration,b.duration)/100L))return null
        val duration=minOf(a.duration,b.duration)
        if(duration<=0)return null
        var frames=0;var error=0.0;var changes=0
        if(a.video){
            val l=MediaMetadataRetriever();val r=MediaMetadataRetriever()
            try{
                l.setDataSource(left.path);r.setDataSource(right.path)
                var previous:IntArray?=null
                for(at in (1..7).map{duration*it/8}.distinct()){
                    active(stop)
                    val x=visualFrame(l,at)?:throw java.io.IOException("First original frame unavailable")
                    val y=visualFrame(r,at)?:throw java.io.IOException("Second original frame unavailable")
                    // A flat black/white placeholder is not imagery evidence.
                    if(x.distinct().size<8||y.distinct().size<8)return null
                    val observed=NexusDecodedSceneAgreement.visual(x,y)?:return null
                    previous?.let{if(NexusDecodedSceneAgreement.visual(it,x)==null)changes++}
                    previous=x;error+=observed.mean;frames++
                }
            }finally{try{l.release()}finally{r.release()}}
        }
        val audioScores=mutableListOf<Double>()
        if(a.audio!=null&&b.audio!=null){
            val length=minOf(3500L,(duration*4/10).coerceAtLeast(1L))
            // Compare separated interior windows to avoid treating a common
            // introduction, repeated logo or shared soundtrack as a work.
            val starts=listOf((duration-length)/6,(duration-length)/2,(duration-length)*5/6).distinct()
            for(start in starts){
                active(stop)
                val x=NexusEpisodePcm.read(left,a.audio,start,start+length,stop)
                val y=NexusEpisodePcm.read(right,b.audio,start,start+length,stop)
                if(x.size!=y.size||x.size<256)return null
                if(x.count{it.isFinite()}<x.size*.95||y.count{it.isFinite()}<y.size*.95)
                    throw java.io.IOException("Decoded comparison audio interval has missing samples")
                audioScores.add(NexusDecodedReviewAudio.compare(x,y,stop)?:return null)
            }
        }
        // Static image videos can only supply a useful candidate if their
        // actual sound also agrees. A silent moving video remains explicitly
        // visual-only; no soundtrack/dub/cut identity is asserted.
        if(a.video){if(frames==0||changes==0&&audioScores.isEmpty())return null}
        else if(audioScores.isEmpty())return null
        active(stop)
        return JSONObject().put("schema","nexus.decoded-media-review/1")
            .put("leftDurationMs",a.duration).put("rightDurationMs",b.duration)
            .put("visualFrames",frames).put("visualMeanError",if(frames>0)error/frames else JSONObject.NULL)
            .put("motionChanges",changes).put("audioWindows",audioScores.size)
            .put("audioMinimumCorrelation",audioScores.minOrNull()?:JSONObject.NULL)
            .put("audioTracksCompared",a.audio!=null&&b.audio!=null)
            .put("retirementAuthorized",false)
    }
}
