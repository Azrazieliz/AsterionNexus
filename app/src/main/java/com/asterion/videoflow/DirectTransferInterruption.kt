package com.asterion.videoflow

import java.io.IOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketTimeoutException
import java.util.concurrent.CancellationException
import javax.net.ssl.SSLException

/** WorkManager may retry a transport interruption, not provider refusal,
 * bad bytes, expired authorization, or inability to validate an origin. */
internal object DirectTransferInterruption {
    /** The publisher ended a previously admitted HTTP body before its extent. */
    class IncompleteBody:IOException("Original response ended before the declared range")

    class Resume(cause:Exception):IOException("Original transfer interrupted",cause)

    fun canResume(error:Throwable, attempt:Int):Boolean {
        if(attempt !in 0..2)return false
        var item:Throwable?=error
        var interrupted=false
        repeat(8){
            val current=item?:return interrupted
            when(current){
                is SecurityException,is SSLException,is CancellationException,is InterruptedException,
                is IllegalStateException,is IllegalArgumentException->return false
                is IncompleteBody,is SocketTimeoutException,is ConnectException,is NoRouteToHostException->interrupted=true
            }
            item=current.cause
        }
        return item==null&&interrupted
    }
}
