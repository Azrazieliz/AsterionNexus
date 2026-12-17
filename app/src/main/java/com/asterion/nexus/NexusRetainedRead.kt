package com.asterion.nexus

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/**
 * Local, read-only work only. runInterruptible can interrupt a thread but
 * its parent still joins an uncooperative SQLite open or donor monitor.
 * Do not keep that worker in the UI job tree: a cancelled continuation
 * cannot publish a later result. Bound both running and queued reads.
 */
internal object NexusRetainedRead {
    private val pool=ThreadPoolExecutor(2,2,20,TimeUnit.SECONDS,ArrayBlockingQueue<Runnable>(2),
        java.util.concurrent.ThreadFactory { work ->
            Thread(work,"Nexus retained lookup").apply{isDaemon=true}
        }).apply{allowCoreThreadTimeOut(true)}

    suspend fun <T:Any> await(timeoutMs:Long,stop:()->Unit={},read:()->T):T?=
        withTimeoutOrNull(timeoutMs){
            suspendCancellableCoroutine<T>{receiver->
                val task=FutureTask<Unit>({
                    val answer=runCatching(read)
                    if(receiver.isActive)receiver.resumeWith(answer)
                },Unit)
                receiver.invokeOnCancellation {
                    task.cancel(true)
                    pool.remove(task)
                    stop()
                }
                if(receiver.isActive)try{
                    pool.execute(task)
                    if(task.isCancelled)pool.remove(task)
                }catch(e:RejectedExecutionException){
                    receiver.resumeWith(Result.failure(e))
                }
            }
        }
}
