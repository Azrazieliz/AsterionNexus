package com.asterion.nexus

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebResourceRequest
import com.azrael.pixivdumpsync.PixivApi
import com.azrael.pixivdumpsync.SessionStore
import com.asterion.videoflow.NetworkRoute
import java.io.IOException
import java.net.URI
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONTokener

/** Explicit account action through Pixiv's current profile UI. The
 * account-bound API independently verifies the exact target and outcome.
 * No assumed mutation endpoint, guessed success or local-only follow. */
internal class NexusDownloadV11PixivFollowSession(
    private val app:Context, private val account:String,private val api:PixivApi,
    private val stop:()->Boolean
):AutoCloseable {
    private val origin="https://www.pixiv.net"
    private val route=NetworkRoute.bindSystemAcquisition(app,origin,origin)
    private val webGuard=NexusDownloadLockedWebGuard(app,route)
    private val handler=Handler(Looper.getMainLooper())
    private var web:WebView?=null
    private var deadline=android.os.SystemClock.elapsedRealtime()+120_000L
    private fun active(){
        if(stop()||Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Pixiv follow stopped")
        if(android.os.SystemClock.elapsedRealtime()>deadline)throw IOException("Pixiv relationship change remains unconfirmed")
        webGuard.check()
        require(SessionStore.verifiedAccount(app)==account){"Connected Pixiv account changed"}
    }
    private fun <T> main(action:()->T):T{
        check(Looper.myLooper()!=Looper.getMainLooper())
        val result=AtomicReference<Result<T>>();val done=CountDownLatch(1)
        handler.post{result.set(runCatching{webGuard.check();action()});done.countDown()}
        while(!done.await(250,TimeUnit.MILLISECONDS))active()
        active();return result.get().getOrThrow()
    }
    private fun allowed(value:String):Boolean=runCatching{
        val u=URI(value)
        u.scheme=="https"&&u.host=="www.pixiv.net"&&u.userInfo==null&&u.port in setOf(-1,443)&&
            route.requireSameRoute(value).let{true}
    }.getOrDefault(false)
    private fun cookieAccount():String?=main{SessionStore.accountFromCookie(CookieManager.getInstance().getCookie(origin))}
    private fun evaluate(script:String):String{
        val response=AtomicReference<String>();val done=CountDownLatch(1)
        main{
            val w=checkNotNull(web)
            if(!allowed(w.url.orEmpty())){response.set("");done.countDown()}
            else w.evaluateJavascript(script){encoded->
                response.set(runCatching{JSONTokener(encoded).nextValue() as? String}.getOrNull().orEmpty());done.countDown()
            }
        }
        while(!done.await(250,TimeUnit.MILLISECONDS))active()
        active();return response.get().orEmpty()
    }
    fun change(id:String,desired:Boolean){
        require(id.matches(Regex("[1-9][0-9]*"))&&id!=account)
        active();require(api.currentUserId()==account)
        // No mutation is needed if independent current state already agrees.
        if(api.isFollowingExact(id)==desired)return
        require(cookieAccount()==account){"Connect the same Pixiv account in the native site session"}
        val address="$origin/en/users/$id?lang=en"
        require(allowed(address))
        main{
            NexusDownloadWorkerTraffic.install()
            val view=WebView(app.applicationContext);web=view
            view.settings.javaScriptEnabled=true;view.settings.domStorageEnabled=true
            view.settings.allowFileAccess=false;view.settings.allowContentAccess=false
            view.webViewClient=object:WebViewClient(){
                override fun shouldInterceptRequest(v:WebView,request:WebResourceRequest):android.webkit.WebResourceResponse?=
                    if(webGuard.current())null else NexusDownloadLockedWebGuard.blocked()
                override fun shouldOverrideUrlLoading(v:WebView,request:WebResourceRequest)=request.isForMainFrame&&!allowed(request.url.toString())
            }
            view.settings.blockNetworkLoads=true
        }
        try{webGuard.watch{handler.post{web?.let{it.settings.blockNetworkLoads=true;it.stopLoading();it.destroy()};web=null}}}
        catch(failure:Throwable){close();throw failure}
        main{checkNotNull(web).apply{webGuard.check();settings.blockNetworkLoads=false;loadUrl(address)}}
        // Require the exact profile route and an unambiguous currently
        // offered relationship control before clicking; avoid artwork rows,
        // recommendations and other people's controls. Unknown layouts
        // fail recoverably instead of trying selectors on arbitrary buttons.
        val expected=if(desired)"follow" else "following"
        val script="""(function(){
            if(!new RegExp('^/(?:en/)?users/$id/?$').test(location.pathname))return '';
            let area=document.querySelector('main')||document.querySelector('[role="main"]');
            if(!area)return '';
            let firstArtwork=area.querySelector('a[href*="/artworks/"]');
            let buttons=Array.from(area.querySelectorAll('button,[role="button"]')).filter(b=>{
                if(firstArtwork&&(firstArtwork.compareDocumentPosition(b)&Node.DOCUMENT_POSITION_FOLLOWING))return false;
                let label=(b.getAttribute('aria-label')||b.textContent||'').trim().toLowerCase();
                return label==='$expected'||('$expected'==='following'&&label==='unfollow');
            });
            if(buttons.length!==1||buttons[0].disabled||buttons[0].getAttribute('aria-disabled')==='true')return '';
            buttons[0].click();return 'clicked';
        })()"""
        var clicked=false
        while(!clicked){
            active();require(cookieAccount()==account)
            clicked=evaluate(script)=="clicked"
            if(!clicked)Thread.sleep(350)
        }
        var confirmed=false
        while(true){
            active();require(cookieAccount()==account)
            if(api.isFollowingExact(id)==desired)return
            if(!desired&&!confirmed){
                confirmed=evaluate("""(function(){
                    if(!new RegExp('^/(?:en/)?users/$id/?$').test(location.pathname))return '';
                    let buttons=Array.from(document.querySelectorAll('[role="dialog"] button')).filter(b=>
                        (b.textContent||'').trim().toLowerCase()==='unfollow');
                    if(buttons.length!==1)return '';buttons[0].click();return 'confirmed';
                })()""")=="confirmed"
            }
            Thread.sleep(1000)
        }
    }
    override fun close(){webGuard.close();handler.post{web?.let{it.settings.blockNetworkLoads=true;it.stopLoading();it.destroy()};web=null}}
}
