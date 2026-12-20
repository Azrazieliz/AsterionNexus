package com.asterion.nexus

import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgProviderRateGate
import java.io.InterruptedIOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.channels.ClosedByInterruptException

/** A verification retries the same admitted original from byte zero. No
 * partial hashes, alternate sources, or provider responses are retained. */
internal object NexusCorpusVerificationRetry {
    private const val MAX_TRANSPORT_FAILURES=8
    private const val MIN_DELAY=30_000L
    private const val MAX_DELAY=15L*60_000L

    data class Decision(val state:String,val error:String,val attempts:Int,val retryAt:Long)

    fun after(failure:Exception,stopped:Boolean,previous:Int,now:Long):Decision {
        val attempts=previous.coerceIn(0,MAX_TRANSPORT_FAILURES)
        if(stopped||failure is InterruptedException||failure is ClosedByInterruptException||
            failure is android.os.OperationCanceledException||
            failure is InterruptedIOException&&failure !is SocketTimeoutException)
            return Decision("PENDING","",attempts,0L)
        if(failure is FgProviderRateGate.RateLimitedException)
            return Decision("PENDING","UNAVAILABLE",attempts,maxOf(now+MIN_DELAY,failure.retryAtMs))
        val transient=failure is SocketTimeoutException||failure is SocketException||
            failure is UnknownHostException||failure is NexusCloudReadback.Incomplete||
            failure is FgCloudRevision.IncompleteInitialRange
        if(transient&&attempts<MAX_TRANSPORT_FAILURES)
            return Decision("PENDING","UNAVAILABLE",attempts+1,now+minOf(MAX_DELAY,MIN_DELAY shl attempts))
        return Decision("FAILED",(failure as? NexusCorpusProtocol.Denied)?.code
            ?:if(failure is NexusCloudReadback.ChecksumMismatch)"INTEGRITY" else "UNAVAILABLE",0,0L)
    }
}
