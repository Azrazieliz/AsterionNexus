package com.asterion.nexus

import java.util.concurrent.atomic.AtomicBoolean

/** One login attempt has monotonic authorization. Even a renewed route
 * cannot reauthorize a WebView previously invalidated by that route's loss. */
internal class NexusDownloadWebviewAttempt(private val verify:()->Boolean,private val lost:()->Unit){
    private val stopped=AtomicBoolean(false)
    private val closed=AtomicBoolean(false)
    val isClosed get()=closed.get()
    fun permits():Boolean{
        if(stopped.get()||closed.get())return false
        if(!runCatching{verify()}.getOrDefault(false)){invalidate();return false}
        return !stopped.get()&&!closed.get()
    }
    fun invalidate(){
        if(stopped.compareAndSet(false,true)&&!closed.get())lost()
    }
    fun close():Boolean=closed.compareAndSet(false,true)
}
