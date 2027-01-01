package com.asterion.nexus

import android.content.Context
import android.net.Network
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.NetworkCapabilities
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
    private val manager=checkNotNull(app.getSystemService(ConnectivityManager::class.java))
    private var registered=false
    private var workerLease:Closeable?=null
    private var abort:()->Unit={}
    private val callback=object:ConnectivityManager.NetworkCallback(){
        override fun onLost(n:Network){if(n==network)invalidate()}
        override fun onAvailable(n:Network){if(n!=network||!current())invalidate()}
        override fun onCapabilitiesChanged(n:Network,caps:NetworkCapabilities){if(n==network&&!current())invalidate()}
        override fun onLinkPropertiesChanged(n:Network,properties:LinkProperties){if(n==network&&!current())invalidate()}
    }
    init{NexusControlRouteObservation.requireLockedWebView(app,network)}
    private fun invalidate(){
        if(valid.compareAndSet(true,false)){
            val action=synchronized(this){task?.cancel(false);task=null;workerLease?.close();workerLease=null;abort}
            runCatching{action()}
        }
    }
    fun check(){
        if(!valid.get())throw NexusDownloadBlocked(NexusDownloadRequirement.WEBVIEW_ROUTE)
        try{
            route.checkCurrent()
            NexusControlRouteObservation.requireLockedWebView(app,network)
        }catch(failure:Exception){invalidate();throw failure}
    }
    fun current():Boolean=try{check();true}catch(_:Exception){false}
    @Synchronized fun watch(abort:()->Unit){
        check()
        if(task!=null)return
        this.abort=abort
        try{
            manager.registerDefaultNetworkCallback(callback)
            registered=true
            check()
            workerLease=NexusDownloadWorkerTraffic.acquire(::current)
            task=executor.scheduleWithFixedDelay({if(!current())invalidate()},0,250,TimeUnit.MILLISECONDS)
        }catch(failure:Throwable){invalidate();close();throw failure}
    }
    @Synchronized override fun close(){
        valid.set(false);task?.cancel(false);task=null;workerLease?.close();workerLease=null
        if(registered){registered=false;runCatching{manager.unregisterNetworkCallback(callback)}}
        abort={}
    }
    companion object{
        private val executor=ScheduledThreadPoolExecutor(1){r->Thread(r,"nexus-authenticated-web-route").apply{isDaemon=true}}
            .apply{removeOnCancelPolicy=true}
        fun blocked()=WebResourceResponse("text/plain","UTF-8",403,"Protected route unavailable",emptyMap(),
            ByteArrayInputStream(ByteArray(0)))
    }
}
