package com.azrael.pixivdumpsync

import android.os.SystemClock
import java.io.Closeable

/** Separate optional display instrumentation from the legacy byte-position
 * callback. Neither local replay nor proof from an existing remote copy
 * may produce a wire sample or acknowledge a new part. */
internal interface NduUploadFeedback:(Long,Long)->Unit {
    val cancellationOwner:NduPhoneBodyCancellation.Owner
    fun acknowledged(bytes:Long,extent:Long)
    fun startWriting(accepted:Long,partBytes:Long,extent:Long):NduUploadWireMeter.Attempt?
}

/** The scheduler and its foreground uploader share one process and outer
 * upload lease. Keep one ephemeral sample and discard it between HTTP
 * attempts, on completion, on authority loss or when writes stop advancing.
 * The durable outbox remains the only source of accepted/verified evidence. */
internal class NduUploadWireMeter(private val clock:()->Long){
    data class Row(val id:Long,val revision:Long,val epoch:Long)
    data class Reading(val row:Row,val accepted:Long,val sent:Long,val partBytes:Long,
                       val extent:Long,val rate:Long?)
    inner class Attempt internal constructor(val row:Row,val accepted:Long,val partBytes:Long,val extent:Long,
                                             internal val current:()->Boolean):Closeable{
        fun wrote(bytes:Long)=observe(this,bytes)
        override fun close()=finish(this)
    }

    private data class Position(val attempt:Attempt,val bytes:Long,val at:Long,val rate:DownloadLiveRate.Sample)
    @Volatile private var position:Position?=null

    @Synchronized fun begin(row:Row,accepted:Long,partBytes:Long,extent:Long,current:()->Boolean):Attempt?{
        if(row.id<=0L||row.revision<0L||row.epoch<=0L||extent<=0L||
            partBytes<=0L||accepted<0L||accepted>=extent||partBytes>extent-accepted||!current())return null
        val now=clock()
        val attempt=Attempt(row,accepted,partBytes,extent,current)
        position=Position(attempt,0L,now,DownloadLiveRate.measure(null,0L,now))
        return attempt
    }

    @Synchronized private fun observe(attempt:Attempt,bytes:Long){
        val previous=position?:return
        if(previous.attempt!==attempt||bytes<=previous.bytes||bytes>attempt.partBytes)return
        val now=clock()
        if(now<previous.at||now-previous.at<500L&&bytes!=attempt.partBytes)return
        val sample=DownloadLiveRate.measure(previous.rate,bytes,now)
        position=Position(attempt,bytes,now,sample)
    }

    @Synchronized private fun finish(attempt:Attempt){
        if(position?.attempt===attempt)position=null
    }

    fun reading():Reading?{
        val seen=position?:return null
        val attempt=seen.attempt
        val now=clock()
        if(seen.bytes<=0L||now-seen.at !in 0L..2_500L||!attempt.current()||position?.attempt!==attempt)return null
        val rate=seen.rate.rateBytesPerSecond?.takeIf{now-seen.rate.rateMeasuredAtMs in 0L..2_500L}
        return Reading(attempt.row,attempt.accepted,seen.bytes,attempt.partBytes,attempt.extent,rate)
    }

    companion object{
        val live=NduUploadWireMeter(SystemClock::elapsedRealtime)
    }
}
