package com.ailm.android.runtime

import android.os.CancellationSignal
import java.io.IOException
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** A provider may ignore interruption. Detach the waiting UI on deadline,
 * discard the late result, and never spawn replacement threads unboundedly.
 * Keep saves and acquisition out of this read pool. */
object NexusMetadataRead {
    private val workers=ThreadPoolExecutor(3,3,20L,TimeUnit.SECONDS,ArrayBlockingQueue(6))
        .apply{allowCoreThreadTimeOut(true)}
    private class Value<T>(val data:T)

    suspend fun <T> read(timeoutMs:Long=10_000L,block:()->T):T=perform(timeoutMs,null,block)

    /** Android providers do not see a JVM thread interrupt on a descriptor
     * read. Send the cancellation to the selected provider as well. */
    suspend fun <T> readWithSignal(timeoutMs:Long=10_000L,block:(CancellationSignal)->T):T{
        val signal=CancellationSignal()
        return perform(timeoutMs,signal){signal.throwIfCanceled();block(signal)}
    }

    private suspend fun <T> perform(timeoutMs:Long,signal:CancellationSignal?,block:()->T):T{
        val result=withTimeoutOrNull(timeoutMs){
            suspendCancellableCoroutine<Value<T>>{waiting->
                val task=FutureTask<Unit>{
                    val value:Result<Value<T>> = try{Result.success(Value(block()))}
                    catch(oom:OutOfMemoryError){Result.failure(IOException("Not enough memory for metadata",oom))}
                    // This is a synchronous provider callback on a pool worker.
                    // A provider can cancel its own request while this screen is
                    // still active. Do not silently cancel the waiting UI job.
                    // Actual caller cancellation still interrupts the worker and
                    // suppresses delivery through waiting.isActive below.
                    catch(problem:java.util.concurrent.CancellationException){
                        Result.failure(IOException("Metadata request cancelled by the source. Retry.",problem))
                    }
                    catch(problem:Exception){Result.failure(problem)}
                    if(waiting.isActive)waiting.resumeWith(value)
                }
                waiting.invokeOnCancellation{
                    task.cancel(true)
                    workers.remove(task)
                    // This is a best-effort native cancellation, not a
                    // requirement for retiring the obsolete UI result.
                    try{signal?.cancel()}catch(_:RuntimeException){}
                }
                if(waiting.isActive)try{workers.execute(task)}
                catch(full:RejectedExecutionException){
                    waiting.resumeWith(Result.failure(IOException("Metadata busy. Retry shortly.",full)))
                }
            }
        }?:throw IOException("Metadata timed out. Retry or check the source connection.")
        return result.data
    }
}
