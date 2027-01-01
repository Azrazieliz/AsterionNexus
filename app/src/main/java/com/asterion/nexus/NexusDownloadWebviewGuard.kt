package com.asterion.nexus

import android.app.Activity
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.os.Handler
import android.os.Looper
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.widget.Toast
import com.openlocal.office.core.FgDownloadNetwork
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/**
 * A Download-owned interactive login must not begin on an ordinary route.
 * Capture one exact authenticated Control activation and permanently deny
 * that login attempt when it is lost, expired or revoked. Ordinary unrelated
 * sign-in entry paths do not acquire this requirement.
 *
 * WebView owns its internal POST/socket handling. Native Android WebView
 * cannot bind every such request to a Network from here. Require Control's
 * authenticated observation of Android always-on block-without-VPN policy
 * throughout the login, in addition to the current exact route.
 */
internal class NexusDownloadWebviewGuard private constructor(
    private val activity:Activity,
    private val manager:ConnectivityManager,
    private val network:Network,
    private val epoch:String
):AutoCloseable {
    private val main=Handler(Looper.getMainLooper())
    private val attempt=NexusDownloadWebviewAttempt({
        FgDownloadNetwork.checkControlEpoch(activity,network,epoch)
        NexusControlRouteObservation.requireLockedWebView(activity,network);true
    },::onLoss)
    @Volatile private var view:WebView?=null
    private var registered=false
    @Volatile private var workerLease:java.io.Closeable?=null
    private var watcher:java.util.concurrent.ScheduledFuture<*>?=null
    private val callback=object:ConnectivityManager.NetworkCallback(){
        override fun onLost(n:Network){if(n==network)attempt.invalidate()}
        override fun onAvailable(n:Network){if(n!=network)attempt.invalidate() else permits()}
        override fun onCapabilitiesChanged(n:Network,caps:NetworkCapabilities){if(n==network)permits()}
        override fun onLinkPropertiesChanged(n:Network,properties:LinkProperties){if(n==network)permits()}
    }

    private fun start(){
        try{
            manager.registerDefaultNetworkCallback(callback)
            registered=true
            if(!permits())throw IOException(UNAVAILABLE)
            workerLease=NexusDownloadWorkerTraffic.acquire(::permits)
            // Control receipts can expire without an Android callback.
            watcher=WATCH.scheduleWithFixedDelay({permits()},0,500,TimeUnit.MILLISECONDS)
        }catch(failure:Throwable){close();throw failure}
    }

    /** Call on the main thread immediately after creating the WebView, before
     * navigation. Loss between creation and attach cannot enable requests. */
    fun attach(web:WebView):Boolean{
        view=web
        if(permits())return true
        web.settings.blockNetworkLoads=true
        web.stopLoading()
        return false
    }

    /** Called before navigation, from WebView request interception, and
     * immediately before any persistent account/session commit. */
    fun permits():Boolean=attempt.permits()

    fun blockedResponse():WebResourceResponse?{
        if(permits())return null
        return WebResourceResponse("text/plain","UTF-8",503,"Route unavailable",
            mapOf("Cache-Control" to "no-store"),ByteArrayInputStream(ByteArray(0)))
    }

    private fun onLoss(){
        workerLease?.close();workerLease=null
        main.post{
            if(attempt.isClosed)return@post
            // Do not reload on a newer route. The user can retry a fresh
            // guarded session, while any earlier persisted accounts survive.
            view?.let{web->
                runCatching{web.settings.blockNetworkLoads=true}
                runCatching{web.stopLoading()}
            }
            if(!activity.isFinishing&&!activity.isDestroyed){
                activity.setResult(Activity.RESULT_CANCELED)
                Toast.makeText(activity,UNAVAILABLE,Toast.LENGTH_LONG).show()
                activity.finish()
            }
        }
    }

    override fun close(){
        if(!attempt.close())return
        watcher?.cancel(false);watcher=null
        workerLease?.close();workerLease=null
        if(registered){registered=false;runCatching{manager.unregisterNetworkCallback(callback)}}
        view=null
    }

    companion object{
        const val EXTRA_REQUIRED="nexus.download.authenticated_route_required"
        const val UNAVAILABLE="Download sign-in needs Control’s current authenticated route with Android block-without-VPN protection. Reopen this sign-in when protection returns."
        private val WATCH=ScheduledThreadPoolExecutor(1){task->Thread(task,"nexus-download-login-route").apply{isDaemon=true}}
            .apply{removeOnCancelPolicy=true}
        /** Null means an ordinary non-Download login, never a fallback for
         * a requested Download login whose route is unavailable. */
        fun begin(activity:Activity,acquisitionActivity:Boolean=false):NexusDownloadWebviewGuard?{
            if(!acquisitionActivity&&!activity.intent.getBooleanExtra(EXTRA_REQUIRED,false))return null
            val manager=activity.getSystemService(ConnectivityManager::class.java)?:throw IOException(UNAVAILABLE)
            val network=FgDownloadNetwork.requiredNetwork(activity)
            val epoch=FgDownloadNetwork.requireControlEpoch(activity,network)
            NexusControlRouteObservation.requireLockedWebView(activity,network)
            return NexusDownloadWebviewGuard(activity,manager,network,epoch).also{it.start()}
        }
    }
}
