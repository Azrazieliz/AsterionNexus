package com.asterion.videoflow

import java.io.Closeable
import java.util.concurrent.CancellationException
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicReference

internal typealias DirectRequestWatch = (abort:()->Unit)->Closeable

/** One WorkManager attempt, one in-flight transport. This never looks up a
 * job, retries it, or owns its files. A late stop cannot hit a new call. */
internal class DirectTransportStop(private val dispatch:(()->Unit)->Unit) {
    private class Call(val abort:()->Unit)
    private val current=AtomicReference<Call?>(null)
    private val stopped=AtomicBoolean(false)

    fun watch(abort:()->Unit):Closeable{
        val call=Call(abort)
        check(current.compareAndSet(null,call)){"A direct transport is still active"}
        if(stopped.get()){
            current.compareAndSet(call,null)
            throw CancellationException("Direct request stopped")
        }
        return Closeable{current.compareAndSet(call,null)}
    }

    fun stop(){
        if(!stopped.compareAndSet(false,true))return
        val call=current.get()?:return
        // Never wait for a socket lock on WorkManager's stop thread.
        runCatching{dispatch{
            if(current.compareAndSet(call,null))runCatching{call.abort()}
        }}
    }
}
