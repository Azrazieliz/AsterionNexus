package com.asterion.nexus

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import java.io.File
import kotlinx.coroutines.*

/** Preview follows the playback head of the actual retained stereo track.
 * If a route cannot start or stops advancing, fail rather than previewing
 * a muted sequence as synchronized sound. Not lip-sync or latency proof. */
internal class NexusAnimationMixClock(
    private val source:File,private val pcm:NexusAnimationPreviewPcm,private val rate:Int
):java.io.Closeable {
    private val buffer=AudioTrack.getMinBufferSize(rate,AudioFormat.CHANNEL_OUT_STEREO,AudioFormat.ENCODING_PCM_16BIT)
        .also{require(it>0){"This device cannot play the retained mix at $rate Hz"}}
    private fun build(mode:Int,bytes:Int)=AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
        .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
        .setTransferMode(mode).setBufferSizeInBytes(bytes).build()
    private data class Target(val track:AudioTrack,val static:Boolean)
    private val output:Target=run {
        val requested=Math.toIntExact((maxOf(buffer,16384).toLong()+3L)/4L*4L)
        pcm.staticBytes(requested/4)?.let{return@run Target(build(AudioTrack.MODE_STATIC,it),true)}
        val track=build(AudioTrack.MODE_STREAM,requested)
        val short=try{
            require(track.state==AudioTrack.STATE_INITIALIZED)
            pcm.staticBytes(track.bufferSizeInFrames)
        }catch(e:Throwable){track.release();throw e}
        if(short==null)Target(track,false) else{
            // The sink may round up the stream capacity. Do not start a
            // stream that would never receive enough authored frames.
            track.release()
            Target(build(AudioTrack.MODE_STATIC,short),true)
        }
    }
    private val track get()=output.track
    private var primed=0L
    private var prepared=false
    private var started=false

    private fun write(bytes:ByteArray,offset:Int,count:Int):Int=
        track.write(bytes,offset,count,AudioTrack.WRITE_NON_BLOCKING).also{
            require(it in 0..count&&it%4==0){"Audio output stopped. Resume with a supported route."}
        }

    suspend fun prepare(check:()->Unit){
        withContext(Dispatchers.IO){
            check();require(!prepared&&!started)
            pcm.open(source).use{file->
                if(output.static){
                    val bytes=ByteArray(Math.toIntExact(pcm.bytes))
                    file.readFully(bytes)
                    ensureActive();check()
                    require(write(bytes,0,bytes.size)==bytes.size){"The device did not queue the exact short soundtrack."}
                    primed=pcm.bytes
                }else{
                    val bytes=ByteArray(16384)
                    val target=minOf(pcm.bytes,Math.multiplyExact(4L,track.bufferSizeInFrames.toLong()))
                    while(primed<target){
                        ensureActive();check()
                        val count=minOf(bytes.size.toLong(),target-primed).toInt()
                        file.readFully(bytes,0,count)
                        ensureActive();check()
                        val written=write(bytes,0,count)
                        primed+=written
                        // A short transfer marks the actual pre-play capacity.
                        // The live producer resumes from bytes actually queued.
                        if(written<count)break
                    }
                    require(primed>0){"The device did not prime the retained soundtrack."}
                }
            }
            prepared=true
        }
    }

    suspend fun stream(check:()->Unit){
        require(started&&prepared)
        if(primed==pcm.bytes)return
        withContext(Dispatchers.IO){
            val bytes=ByteArray(16384)
            pcm.open(source,primed).use{file->
                var left=pcm.bytes-primed
                while(left>0){
                    ensureActive();check()
                    val count=minOf(bytes.size.toLong(),left).toInt()
                    file.readFully(bytes,0,count)
                    var written=0
                    while(written<count){
                        ensureActive();check()
                        val size=write(bytes,written,count-written)
                        if(size==0)delay(3) else written+=size
                    }
                    left-=count
                }
            }
        }
    }

    fun play(){
        require(!started&&prepared&&track.state==AudioTrack.STATE_INITIALIZED)
        track.play()
        started=true
    }
    suspend fun await(sample:Long):Long{
        require(started&&sample in 0..pcm.frames)
        var prior=-1L
        var observed=SystemClock.elapsedRealtime()
        while(true){
            val position=track.playbackHeadPosition.toLong() and 0xffff_ffffL
            if(position>=sample)return position
            val now=SystemClock.elapsedRealtime()
            if(position!=prior){prior=position;observed=now}
            require(now-observed<4000){"The sound playback clock stopped"}
            delay(((sample-position)*1000/rate).coerceIn(1,10))
        }
    }
    suspend fun finish(){await(pcm.frames)}
    override fun close(){try{if(track.playState==AudioTrack.PLAYSTATE_PLAYING)track.pause()}finally{track.release()}}
}
