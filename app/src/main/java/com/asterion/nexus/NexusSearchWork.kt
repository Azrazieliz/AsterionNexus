package com.asterion.nexus

import java.io.Closeable
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.FutureTask
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withTimeoutOrNull

/** An explicitly requested search may outlive a native socket interruption.
 * Bound its worker and queue without making the visible coroutine join that
 * socket. A cancelled/timed-out attempt can never publish a late UI result.
 * Existing journals still own exact page identity and durable receipts. */
internal class NexusSearchWork(name:String,parallel:Int=2,queued:Int=4):Closeable{
    private val pending=ConcurrentHashMap.newKeySet<FutureTask<Unit>>()
    private val pool=ThreadPoolExecutor(parallel,parallel,20,TimeUnit.SECONDS,
        ArrayBlockingQueue<Runnable>(queued),java.util.concurrent.ThreadFactory{work->
            Thread(work,name).apply{isDaemon=true}
        }).apply{allowCoreThreadTimeOut(true)}

    suspend fun <T:Any> await(timeoutMs:Long,search:()->T):T?{
        require(timeoutMs>0L)
        return withTimeoutOrNull(timeoutMs){
            suspendCancellableCoroutine<T>{receiver->
                val task=object:FutureTask<Unit>({
                    val answer=runCatching(search)
                    if(receiver.isActive)receiver.resumeWith(answer)
                },Unit){
                    override fun done(){
                        pending.remove(this)
                        if(isCancelled&&receiver.isActive)receiver.cancel(CancellationException("Search stopped"))
                    }
                }
                pending.add(task)
                receiver.invokeOnCancellation{
                    task.cancel(true)
                    pool.remove(task)
                }
                if(receiver.isActive)try{
                    pool.execute(task)
                    if(task.isCancelled)pool.remove(task)
                }catch(rejected:RejectedExecutionException){
                    pending.remove(task)
                    if(receiver.isActive)receiver.resumeWith(Result.failure(rejected))
                    task.cancel(true)
                }else task.cancel(true)
            }
        }
    }

    override fun close(){
        pending.toList().forEach{it.cancel(true)}
        pool.shutdownNow()
    }
}

/** A blocked category must not consume the separate one-off Public web
 * path, nor the local catalogue/permission reader. No request is scheduled
 * merely by constructing these bounded executors. */
internal object NexusSearchTasks{
    val categories=NexusSearchWork("Nexus category search")
    val publicWeb=NexusSearchWork("Nexus public web search",1,1)
    val watched=NexusSearchWork("Nexus watched search",1,1)
}
