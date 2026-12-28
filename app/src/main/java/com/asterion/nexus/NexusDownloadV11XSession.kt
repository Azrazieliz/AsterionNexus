package com.asterion.nexus

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebResourceRequest
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import java.io.IOException
import java.net.URI
import java.net.URLEncoder
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import org.json.JSONObject
import org.json.JSONTokener

/** The actual signed-in site provides its request template in the web
 * context. No copied query ids, bearer credentials or off-origin cookie
 * forwarding. The common discovery call owns this disposable session. */
internal class NexusDownloadV11XSession(private val app:Context,private val stop:()->Boolean):AutoCloseable {
    private val handler=Handler(Looper.getMainLooper())
    private var view:WebView?=null
    private var deadline=android.os.SystemClock.elapsedRealtime()+120_000L
    private fun active(){if(stop()||Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("X discovery stopped")
        if(android.os.SystemClock.elapsedRealtime()>deadline)throw IOException("X authenticated metadata response did not arrive")}
    private fun <T> main(block:()->T):T{
        check(Looper.myLooper()!=Looper.getMainLooper())
        val result=AtomicReference<Result<T>>()
        val latch=CountDownLatch(1)
        handler.post{result.set(runCatching(block));latch.countDown()}
        while(!latch.await(250,TimeUnit.MILLISECONDS))active()
        active();return result.get().getOrThrow()
    }
    private fun allowed(value:String):Boolean=runCatching{URI(value).let{u->u.scheme=="https"&&u.userInfo==null&&u.port in setOf(-1,443)&&
        u.host in setOf("x.com","www.x.com","twitter.com","www.twitter.com")}}.getOrDefault(false)
    init{
        require(WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)){"Android WebView cannot observe authenticated X catalogue metadata"}
        main{
            CookieManager.getInstance().setAcceptCookie(true)
            val web=WebView(app.applicationContext)
            view=web
            web.settings.javaScriptEnabled=true;web.settings.domStorageEnabled=true
            web.settings.allowFileAccess=false;web.settings.allowContentAccess=false
            web.webViewClient=object:WebViewClient(){
                override fun shouldOverrideUrlLoading(v:WebView,request:WebResourceRequest):Boolean=
                    request.isForMainFrame&&!allowed(request.url.toString())
            }
            val origins=setOf("https://x.com","https://www.x.com","https://twitter.com","https://www.twitter.com")
            for(asset in listOf("nexus-x-following.js","nexus-x-acquisition.js")){
                val script=app.assets.open(asset).bufferedReader().use{it.readText()}
                WebViewCompat.addDocumentStartJavaScript(web,script,origins)
            }
        }
    }
    private fun load(url:String){require(allowed(url));main{checkNotNull(view).loadUrl(url)}}
    private fun evaluate(script:String):String{
        val value=AtomicReference<String>()
        val latch=CountDownLatch(1)
        main{
            val web=checkNotNull(view)
            if(!allowed(web.url.orEmpty())){value.set("");latch.countDown()}
            else web.evaluateJavascript(script){encoded->
                value.set(runCatching{JSONTokener(encoded).nextValue() as? String}.getOrNull().orEmpty());latch.countDown()
            }
        }
        while(!latch.await(250,TimeUnit.MILLISECONDS))active()
        return value.get().orEmpty()
    }
    private fun waitPacket(script:String,accept:(JSONObject)->Boolean):JSONObject{
        while(true){
            active()
            val raw=evaluate(script)
            val packet=runCatching{JSONObject(raw)}.getOrNull()
            if(packet!=null&&accept(packet)){deadline=android.os.SystemClock.elapsedRealtime()+120_000L;return packet}
            Thread.sleep(300)
        }
    }
    data class FollowingPage(val account:String,val owner:String,val artists:List<NexusDownloadV11ArtCatalogue.Artist>,
                             val cursor:String,val next:String?,val total:Int,val terminal:Boolean)
    fun followingPage(cursor:String?):FollowingPage{
        load("https://x.com/home")
        val owner=waitPacket("window.__nexusFollowingReader?.status('') || ''"){it.optString("profile").matches(Regex("/[A-Za-z0-9_]{1,15}"))}
            .getString("profile").trim('/')
        load("https://x.com/$owner/following")
        val first=waitPacket("window.__nexusFollowingReader?.status('') || ''"){p->
            if(p.optString("problem").isNotBlank())throw IOException(p.getString("problem"))
            p.optString("profile").trim('/').equals(owner,true)&&p.optJSONObject("page")!=null
        }.getJSONObject("page")
        val requested=cursor.orEmpty()
        val packet=if(requested.isBlank())first else{
            val q=JSONObject.quote(requested)
            evaluate("window.__nexusFollowingReader?.next($q); ''")
            waitPacket("window.__nexusFollowingReader?.status($q) || ''"){p->
                if(p.optString("problem").isNotBlank())throw IOException(p.getString("problem"))
                p.optString("profile").trim('/').equals(owner,true)&&p.optJSONObject("page")!=null
            }.getJSONObject("page")
        }
        val account=packet.getString("account")
        require(account==first.getString("account")&&account.matches(Regex("[1-9][0-9]*"))&&
            packet.getString("owner").equals(owner,true)&&packet.getString("cursor")==requested)
        require(!packet.isNull("total")&&!first.isNull("total")&&packet.getInt("total")==first.getInt("total")){"X Following total not independently established"}
        val users=packet.getJSONArray("users")
        val rows=(0 until users.length()).map{i->
            active();val u=users.getJSONObject(i);val id=u.getString("id");val handle=u.getString("handle")
            require(id.matches(Regex("[1-9][0-9]*"))&&handle.matches(Regex("[A-Za-z0-9_]{1,15}")))
            NexusDownloadV11ArtCatalogue.Artist(id,handle,JSONObject().put("profile","https://x.com/$handle"))
        }
        val terminal=packet.getBoolean("terminal");val next=packet.optString("next").ifBlank{null}
        require(terminal||next!=null&&next!=requested){"X Following continuation unavailable"}
        return FollowingPage(account,owner,rows,requested,next,packet.getInt("total"),terminal)
    }
    fun timeline(search:String?,cursor:String?):JSONObject{
        val kind=if(search==null)"HomeTimeline" else "SearchTimeline"
        load(if(search==null)"https://x.com/home" else "https://x.com/search?q="+URLEncoder.encode(search,"UTF-8")+"&src=typed_query&f=live")
        var requested=false
        var attemptedForYou=false
        val quoted=JSONObject.quote(cursor.orEmpty());val operation=JSONObject.quote(kind)
        return waitPacket("window.__nexusArtworks?.status($operation,$quoted) || ''"){p->
            if(p.optString("problem").isNotBlank())throw IOException(p.getString("problem"))
            val owner=p.optString("owner");if(!owner.matches(Regex("[A-Za-z0-9_]{1,15}")))false
            else if(p.optJSONObject("page")!=null)true
            else{
                if(search==null&&!p.optBoolean("first")&&!attemptedForYou){
                    attemptedForYou=evaluate("""(function(){
                        const tab=Array.from(document.querySelectorAll('[role="tab"]')).find(x=>x.textContent.trim().toLowerCase()==='for you');
                        if(!tab)return '';if(tab.getAttribute('aria-selected')!=='true')tab.click();return 'selected';
                    })()""")=="selected"
                }
                if(!cursor.isNullOrEmpty()&&p.optBoolean("first")&&!requested&&!p.optBoolean("pending")){
                evaluate("window.__nexusArtworks?.next($operation,$quoted); ''");requested=true
            };false}
        }.getJSONObject("page").also{page->
            require(page.getString("kind")==kind&&page.getString("cursor")==cursor.orEmpty())
            if(search!=null)require(page.getString("query")==search){"X search returned a different query"}
        }
    }
    override fun close(){
        handler.post{view?.let{web->runCatching{
            web.evaluateJavascript("window.__nexusFollowingReader?.stop();window.__nexusArtworks?.stop()",null)
            web.stopLoading();web.destroy()
        }};view=null}
    }
}
