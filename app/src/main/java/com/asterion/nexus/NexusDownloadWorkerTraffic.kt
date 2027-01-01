package com.asterion.nexus

import android.webkit.ServiceWorkerClient
import android.webkit.ServiceWorkerController
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import java.io.ByteArrayInputStream
import java.io.Closeable

/** Chromium service workers outlive their WebView. They must never keep
 * downloading after a protected session ends or the Control lease is lost.
 * No global proxy or ordinary network fallback is installed. This is lazily
 * configured before the first external browser, not during Gallery startup. */
internal object NexusDownloadWorkerTraffic {
    private val leases=NexusProtectedWebLeaseSet()
    @Volatile private var installed=false
    private fun blocked()=WebResourceResponse("text/plain","UTF-8",503,"Protected route unavailable",
        mapOf("Cache-Control" to "no-store"),ByteArrayInputStream(ByteArray(0)))
    @Synchronized fun install(){
        if(installed)return
        val controller=ServiceWorkerController.getInstance()
        controller.serviceWorkerWebSettings.allowFileAccess=false
        controller.serviceWorkerWebSettings.allowContentAccess=false
        // Every actual worker network request independently rechecks a
        // current authenticated Android-lockdown session. With no valid
        // lease, there is no native Chromium network fall-through.
        controller.setServiceWorkerClient(object:ServiceWorkerClient(){
            override fun shouldInterceptRequest(request:WebResourceRequest):WebResourceResponse?{
                if(request.url.scheme!="https")return blocked()
                return if(leases.permits())null else blocked()
            }
        })
        installed=true
    }
    /** The isolated public catalogue profile never needs its own network
     * stack. A previously retained service worker must not be a back door
     * around the read-only renderer's individually bound GET path. */
    fun blockIsolated(controller:ServiceWorkerController){
        controller.serviceWorkerWebSettings.allowFileAccess=false
        controller.serviceWorkerWebSettings.allowContentAccess=false
        controller.serviceWorkerWebSettings.blockNetworkLoads=true
        controller.setServiceWorkerClient(object:ServiceWorkerClient(){
            override fun shouldInterceptRequest(request:WebResourceRequest)=blocked()
        })
    }
    fun acquire(permits:()->Boolean):Closeable{
        install()
        return leases.acquire(permits)
    }
}
