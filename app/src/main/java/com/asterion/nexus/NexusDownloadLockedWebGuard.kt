package com.asterion.nexus

import android.content.Context
import android.net.Network
import android.webkit.WebResourceResponse
import com.asterion.videoflow.NetworkRoute
import java.io.ByteArrayInputStream
import java.io.Closeable
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/** Chromium's own network stack cannot bind each authenticated site POST,
 * service-worker request or redirect to a Network.openConnection instance.
 * Require actual Control-attested Android lockdown and exact route authority
 * before WebView construction, watch it throughout, and block when it is
 * lost. Ordinary independently bound acquisition does not need lockdown. */
internal class NexusDownloadLockedWebGuard(
    private val app:Context,private val route:NetworkRoute.AcquisitionBinding
):Closeable{
    private val network:Network=route.systemNetwork()
    private val valid=AtomicBoolean(true)
    private var task:java.util.concurrent.ScheduledFuture<*>?=null
    init{NexusControlRouteObservation.requireLockedWebView(app,network)}
    fun check(){
        if(!valid.get())throw NexusDownloadBlocked(NexusDownloadRequirement.WEBVIEW_ROUTE)
        route.checkCurrent()
        NexusControlRouteObservation.requireLockedWebView(app,network)
    }
    fun current():Boolean=try{check();true}catch(_:Exception){false}
    @Synchronized fun watch(abort:()->Unit){
        check()
        if(task!=null)return
        task=executor.scheduleWithFixedDelay({
            if(!current()&&valid.compareAndSet(true,false)){
                runCatching{abort()}
                synchronized(this){task?.cancel(false);task=null}
            }
        },250,250,TimeUnit.MILLISECONDS)
    }
    override fun close(){valid.set(false);synchronized(this){task?.cancel(false);task=null}}
    companion object{
        private val executor=ScheduledThreadPoolExecutor(1){r->Thread(r,"nexus-authenticated-web-route").apply{isDaemon=true}}
            .apply{removeOnCancelPolicy=true}
        fun blocked()=WebResourceResponse("text/plain","UTF-8",403,"Protected route unavailable",emptyMap(),
            ByteArrayInputStream(ByteArray(0)))
    }
}
