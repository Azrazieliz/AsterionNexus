package com.ailm.android.runtime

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

    suspend fun <T> read(timeoutMs:Long=10_000L,block:()->T):T{
        val result=withTimeoutOrNull(timeoutMs){
            suspendCancellableCoroutine<Value<T>>{waiting->
                val task=FutureTask<Unit>{
                    val value:Result<Value<T>> = try{Result.success(Value(block()))}
                    catch(oom:OutOfMemoryError){Result.failure(IOException("Not enough memory for metadata",oom))}
                    catch(problem:Exception){Result.failure(problem)}
                    if(waiting.isActive)waiting.resumeWith(value)
                }
                waiting.invokeOnCancellation{task.cancel(true);workers.remove(task)}
                if(waiting.isActive)try{workers.execute(task)}
                catch(full:RejectedExecutionException){
                    waiting.resumeWith(Result.failure(IOException("Metadata busy. Retry shortly.",full)))
                }
            }
        }?:throw IOException("Metadata timed out. Retry or check the source connection.")
        return result.data
    }
}
