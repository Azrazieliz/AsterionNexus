package com.azrael.pixivdumpsync

import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.ThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** An event-driven abort for the one in-flight phone upload body, not a
 * new scheduler or authority. A queued cancellation retains only the
 * connection it observed; it never follows a retry or a different row. */
internal class NduPhoneBodyCancellation(private val dispatch:(Runnable)->Unit){
    data class Owner(val account:String,val uri:String,val obligation:String,val authority:Long)
    private val active=AtomicReference<Attempt?>()

    inner class Attempt internal constructor(val owner:Owner,private val disconnect:()->Unit){
        private val phase=AtomicInteger(WRITING)
        internal fun revoke(){
            if(!phase.compareAndSet(WRITING,REVOKED))return
            dispatch(Runnable{
                if(active.get()===this&&phase.get()==REVOKED)runCatching(disconnect)
            })
        }
        /** A revoked body must never advance to parsing its reply or
         * acknowledging a part, even if its last write had already returned. */
        fun finish():Boolean{
            val revoked=phase.getAndSet(FINISHED)==REVOKED
            active.compareAndSet(this,null)
            return revoked
        }
    }

    fun bind(owner:Owner,disconnect:()->Unit):Attempt?=
        Attempt(owner,disconnect).takeIf{active.compareAndSet(null,it)}

    fun revoke(owner:Owner){active.get()?.takeIf{it.owner==owner}?.revoke()}
    fun powerOff(){active.get()?.revoke()}

    companion object{
        private const val WRITING=0
        private const val REVOKED=1
        private const val FINISHED=2
        private val closer=ThreadPoolExecutor(1,1,0L,TimeUnit.MILLISECONDS,ArrayBlockingQueue(1),
            {task->Thread(task,"nexus-upload-body-abort").apply{isDaemon=true}},
            ThreadPoolExecutor.DiscardOldestPolicy())
        val live=NduPhoneBodyCancellation(closer::execute)
    }
}
