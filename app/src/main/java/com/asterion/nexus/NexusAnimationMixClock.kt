package com.asterion.nexus

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.os.SystemClock
import java.io.File
import java.io.RandomAccessFile
import kotlinx.coroutines.*

/** Preview follows the playback head of the actual retained stereo track.
 * If a route cannot start or stops advancing, fail rather than previewing
 * a muted sequence as synchronized sound. Not lip-sync or latency proof. */
internal class NexusAnimationMixClock(
    private val source:File,private val start:Long,
    private val rate:Int,private val length:Long
):java.io.Closeable {
    private val buffer=AudioTrack.getMinBufferSize(rate,AudioFormat.CHANNEL_OUT_STEREO,AudioFormat.ENCODING_PCM_16BIT)
        .also{require(it>0){"This device cannot play the retained mix at $rate Hz"}}
    private val track=AudioTrack.Builder()
        .setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE).build())
        .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setSampleRate(rate).setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).build())
        .setTransferMode(AudioTrack.MODE_STREAM).setBufferSizeInBytes(maxOf(buffer,16384)).build()
    suspend fun stream(){
        withContext(Dispatchers.IO){
            val bytes=ByteArray(16384)
            RandomAccessFile(source,"r").use{file->
                file.seek(start)
                var left=length*4
                while(left>0){
                    ensureActive()
                    val count=minOf(bytes.size.toLong(),left).toInt()
                    file.readFully(bytes,0,count)
                    var written=0
                    while(written<count){
                        ensureActive()
                        val size=track.write(bytes,written,count-written,AudioTrack.WRITE_NON_BLOCKING)
                        require(size>=0&&size%4==0){"Audio output stopped. Resume with a supported route."}
                        if(size==0)delay(3) else written+=size
                    }
                    left-=count
                }
            }
        }
    }
    fun play(){require(track.state==AudioTrack.STATE_INITIALIZED);track.play()}
    suspend fun await(sample:Long):Long{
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
    suspend fun finish(){await(length)}
    override fun close(){try{if(track.playState==AudioTrack.PLAYSTATE_PLAYING)track.pause()}finally{track.release()}}
}
