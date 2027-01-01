package com.azrael.pixivdumpsync

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebView
import android.webkit.WebViewClient
import android.util.Base64
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.asterion.nexus.NexusDownloadBlocked
import com.asterion.nexus.NexusDownloadLockedWebGuard
import com.asterion.nexus.NexusDownloadRequirement
import com.asterion.nexus.NexusDownloadWorkerTraffic
import com.asterion.nexus.NexusPhoneBudget
import com.asterion.videoflow.NetworkRoute
import com.azrael.galleryflow.AdaptiveProviderUrl
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import java.util.concurrent.atomic.AtomicReference

/**
 * Authorized browser-media fallback for a selected original. No canvas or
 * image re-encoding, no arbitrary JS bridge open to other frames, no ordinary
 * network fallback. The page reads its same-origin original as a stream with
 * one acknowledged private chunk at a time; physical disk admission, route
 * custody and network inactivity determine progress, not an image-size cap.
 */
object BrowserImageFetch {
    private const val CHUNK_BYTES=24*1024
    fun download(context:Context,url:String,referer:String,target:File) {
        require(com.azrael.galleryflow.SiteSession.bound(context,referer)) {
            "Connect this comic website in its browser before retrying media."
        }
        check(Looper.myLooper()!=Looper.getMainLooper()) {
            "Browser media requests must not run on the UI thread."
        }
        val selected=checkNotNull(AdaptiveProviderUrl.parse(url))
        val origin="https://"+selected.host
        val route=NetworkRoute.bindSystemAcquisition(context,referer,url)
        val guard=NexusDownloadLockedWebGuard(context,route)
        val main=Handler(Looper.getMainLooper())
        val latch=CountDownLatch(1)
        val error=AtomicReference<Throwable?>()
        val instance=AtomicReference<WebView?>()
        val progress=AtomicLong(SystemClock.elapsedRealtime())
        val inFlight=AtomicBoolean(false)
        val finished=AtomicBoolean(false)
        val started=AtomicBoolean(false)
        val writer=Executors.newSingleThreadExecutor()
        val output=FileOutputStream(target)
        val disk=checkNotNull(target.absoluteFile.parentFile)
        val lock=Any()
        var size=0L
        fun fail(problem:Throwable){
            error.compareAndSet(null,problem)
            finished.set(true);latch.countDown()
        }
        fun checkRoute(){
            guard.check()
            if(!com.azrael.galleryflow.SiteSession.bound(context,referer))
                throw NexusDownloadBlocked(NexusDownloadRequirement.ACCOUNT)
        }
        main.post{
            try{
                if(finished.get())return@post
                checkRoute()
                require(WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER)){"Secure browser streaming unavailable on this WebView"}
                NexusDownloadWorkerTraffic.install()
                val web=WebView(context);instance.set(web)
                web.settings.javaScriptEnabled=true
                web.settings.domStorageEnabled=true
                web.settings.allowFileAccess=false
                web.settings.allowContentAccess=false
                CookieManager.getInstance().setAcceptCookie(true)
                WebViewCompat.addWebMessageListener(web,"AsterionMediaChunk",setOf(origin)){view,message,sourceOrigin,isMainFrame,reply->
                    if(finished.get())return@addWebMessageListener
                    if(!isMainFrame||sourceOrigin.toString().removeSuffix("/")!=origin||
                        !AdaptiveProviderUrl.sameSelection(url,view.url)||!started.get()||!inFlight.compareAndSet(false,true)){
                        fail(IOException("Browser image message lost its exact source authority"));return@addWebMessageListener
                    }
                    val packet=message.data.orEmpty()
                    if(packet.length>CHUNK_BYTES*4/3+64){
                        fail(IOException("Browser image transfer chunk exceeded the streaming protocol"));return@addWebMessageListener
                    }
                    try{
                        writer.execute{
                            try{
                                checkRoute()
                                if(finished.get())return@execute
                                when{
                                    packet.startsWith("chunk:")->{
                                        val bytes=Base64.decode(packet.substringAfter(':'),Base64.DEFAULT)
                                        require(bytes.isNotEmpty()&&bytes.size<=CHUNK_BYTES)
                                        require(NexusPhoneBudget.spendable(disk)>=bytes.size.toLong()){"Private image staging awaits working space"}
                                        synchronized(lock){if(finished.get())return@synchronized;output.write(bytes);size=Math.addExact(size,bytes.size.toLong())}
                                        progress.set(SystemClock.elapsedRealtime())
                                        main.post{
                                            inFlight.set(false)
                                            if(!finished.get()&&guard.current())reply.postMessage("ok")
                                        }
                                    }
                                    packet.startsWith("done:")->{
                                        val count=packet.substringAfter(':').toLongOrNull()?:throw IOException("Browser image byte extent unavailable")
                                        synchronized(lock){
                                            require(size>=128L&&count==size){"Browser image incomplete"}
                                            checkRoute();output.fd.sync()
                                        }
                                        finished.set(true);latch.countDown()
                                    }
                                    else->throw IOException("Browser image request failed")
                                }
                            }catch(problem:Throwable){fail(problem)}
                        }
                    }catch(problem:Throwable){fail(problem)}
                }
                web.webViewClient=object:WebViewClient(){
                    override fun shouldInterceptRequest(v:WebView,request:WebResourceRequest)=
                        if(guard.current())null else NexusDownloadLockedWebGuard.blocked()
                    override fun shouldOverrideUrlLoading(v:WebView,request:WebResourceRequest)=
                        !guard.current()||request.isForMainFrame&&!AdaptiveProviderUrl.sameSelection(url,request.url.toString())
                    override fun onPageFinished(v:WebView,finishedUrl:String){
                        if(finished.get()||!guard.current())return
                        if(!AdaptiveProviderUrl.sameSelection(url,finishedUrl)){
                            fail(IOException("Publisher changed the selected original"));return
                        }
                        if(!started.compareAndSet(false,true))return
                        v.evaluateJavascript("""(async function(){
                            try {
                                if(!/^image\//i.test(document.contentType||'')&&!/octet-stream/i.test(document.contentType||''))
                                    throw new Error('not original media');
                                const channel=window.AsterionMediaChunk;
                                const send=packet=>new Promise((resolve,reject)=>{
                                    channel.onmessage=e=>e.data==='ok'?resolve():reject(new Error('staging interrupted'));
                                    channel.postMessage(packet);
                                });
                                const response=await fetch(window.location.href,{credentials:'include',cache:'no-store',redirect:'error'});
                                const contentType=response.headers.get('content-type')||'';
                                if(!response.ok||(!/^image\//i.test(contentType)&&!/octet-stream/i.test(contentType))||!response.body)
                                    throw new Error('original unavailable');
                                const reader=response.body.getReader();
                                let total=0n;
                                while(true){
                                    const result=await reader.read();
                                    if(result.done)break;
                                    const bytes=result.value;
                                    for(let i=0;i<bytes.length;i+=$CHUNK_BYTES){
                                        const part=bytes.subarray(i,i+$CHUNK_BYTES);
                                        let binary='';
                                        for(let j=0;j<part.length;j++)binary+=String.fromCharCode(part[j]);
                                        await send('chunk:'+btoa(binary));
                                        total+=BigInt(part.length);
                                    }
                                }
                                channel.postMessage('done:'+total.toString());
                            }catch(err){
                                window.AsterionMediaChunk?.postMessage('error');
                            }
                        })()""",null)
                    }
                }
                guard.watch{
                    fail(NexusDownloadBlocked(NexusDownloadRequirement.WEBVIEW_ROUTE))
                    main.post{instance.get()?.let{v->runCatching{v.settings.blockNetworkLoads=true;v.stopLoading()}}}
                }
                checkRoute();web.loadUrl(url,mapOf("Referer" to referer))
            }catch(problem:Throwable){fail(problem)}
        }
        try{
            while(!latch.await(500L,TimeUnit.MILLISECONDS)){
                checkRoute()
                if(SystemClock.elapsedRealtime()-progress.get()>80_000L)throw IOException("Selected browser image transfer stalled")
            }
            error.get()?.let{throw it}
            checkRoute()
        }catch(problem:Throwable){
            fail(problem);throw problem
        }finally{
            finished.set(true);guard.close()
            main.post{instance.getAndSet(null)?.apply{
                settings.blockNetworkLoads=true;stopLoading()
                runCatching{WebViewCompat.removeWebMessageListener(this,"AsterionMediaChunk")}
                destroy()
            }}
            writer.shutdownNow()
            synchronized(lock){runCatching{output.close()}}
            if(error.get()!=null)target.delete()
        }
    }
}
