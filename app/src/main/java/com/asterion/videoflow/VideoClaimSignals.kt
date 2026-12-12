package com.asterion.videoflow

import java.security.MessageDigest
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Future
import java.util.concurrent.atomic.AtomicReference

/** The database lease is authoritative. The broadcast is only a wake-up
 * for the matching in-process task, never permission to write a row.
 * A recycled integer ID and an old lease must not stop another original. */
internal data class VideoClaimKey(val id:Long,val lease:Long,val identity:String){
    companion object {
        fun from(id:Long,lease:Long,url:String):VideoClaimKey {
            val digest=MessageDigest.getInstance("SHA-256").digest(url.toByteArray(Charsets.UTF_8))
            return VideoClaimKey(id,lease,digest.joinToString(""){(it.toInt() and 255).toString(16).padStart(2,'0')})
        }
    }
}

internal class VideoClaimSignals {
    class Attempt {
        private val active=AtomicReference<Future<*>?>(null)
        @Volatile var stopped=false
            private set
        fun attach(task:Future<*>){
            active.set(task)
            // Cancellation can arrive between two extractor stages.
            if(stopped)task.cancel(true)
        }
        fun detach(task:Future<*>) { active.compareAndSet(task,null) }
        fun stop(){
            stopped=true
            active.get()?.cancel(true)
        }
    }

    private val owners=ConcurrentHashMap<VideoClaimKey,Attempt>()
    fun begin(key:VideoClaimKey):Attempt=Attempt().also{check(owners.putIfAbsent(key,it)==null)}
    fun cancel(key:VideoClaimKey){owners[key]?.stop()}
    fun release(key:VideoClaimKey,owner:Attempt){owners.remove(key,owner)}
}
