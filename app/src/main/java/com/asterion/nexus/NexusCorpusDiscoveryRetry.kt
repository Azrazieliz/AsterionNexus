package com.asterion.nexus

import com.openlocal.office.core.FgProviderRateGate
import java.io.InterruptedIOException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import java.nio.channels.ClosedByInterruptException

/** Deadline policy for one still-authorized cloud directory page.
 * Deferring never advances the enumeration cursor or retries an account rejection. */
internal object NexusCorpusDiscoveryRetry {
    private const val MAX_FAILURES=8
    private const val FIRST_DELAY=30_000L
    private const val MAX_DELAY=15L*60_000L

    data class Deadline(val attempts:Int,val retryAt:Long)

    fun interrupted(error:Exception,stopped:Boolean):Boolean=
        stopped||error is InterruptedException||error is ClosedByInterruptException||
            error is android.os.OperationCanceledException||
            error is InterruptedIOException&&error !is SocketTimeoutException

    fun defer(error:Exception,attempts:Int,now:Long):Deadline?{
        val prior=attempts.coerceIn(0,MAX_FAILURES)
        fun after(delay:Long)=now.coerceAtMost(Long.MAX_VALUE-delay)+delay
        if(error is FgProviderRateGate.RateLimitedException)
            return Deadline(prior,maxOf(error.retryAtMs,after(FIRST_DELAY)))
        if(error !is SocketTimeoutException&&error !is SocketException&&error !is UnknownHostException)
            return null
        if(prior>=MAX_FAILURES)return null
        return Deadline(prior+1,after(minOf(MAX_DELAY,FIRST_DELAY shl prior)))
    }
}
