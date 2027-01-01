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
    private val route=com.asterion.videoflow.NetworkRoute.bindSystemAcquisition(app,"https://x.com","https://x.com")
    private val webGuard=NexusDownloadLockedWebGuard(app,route)
    private var view:WebView?=null
    private var deadline=android.os.SystemClock.elapsedRealtime()+120_000L
    private fun active(){if(stop()||Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("X discovery stopped")
        if(android.os.SystemClock.elapsedRealtime()>deadline)throw IOException("X authenticated metadata response did not arrive");webGuard.check()}
    private fun <T> main(block:()->T):T{
        check(Looper.myLooper()!=Looper.getMainLooper())
        val result=AtomicReference<Result<T>>()
        val latch=CountDownLatch(1)
        handler.post{result.set(runCatching{webGuard.check();block()});latch.countDown()}
        while(!latch.await(250,TimeUnit.MILLISECONDS))active()
        active();return result.get().getOrThrow()
    }
    private fun allowed(value:String):Boolean=runCatching{URI(value).let{u->u.scheme=="https"&&u.userInfo==null&&u.port in setOf(-1,443)&&
        u.host in setOf("x.com","www.x.com","twitter.com","www.twitter.com")&&route.requireSameRoute(value).let{true}}}.getOrDefault(false)
    init{
        require(WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)){"Android WebView cannot observe authenticated X catalogue metadata"}
        main{
            NexusDownloadWorkerTraffic.install()
            CookieManager.getInstance().setAcceptCookie(true)
            val web=WebView(app.applicationContext)
            view=web
            web.settings.javaScriptEnabled=true;web.settings.domStorageEnabled=true
            web.settings.allowFileAccess=false;web.settings.allowContentAccess=false
            web.webViewClient=object:WebViewClient(){
                override fun shouldInterceptRequest(v:WebView,request:WebResourceRequest):android.webkit.WebResourceResponse?=
                    if(webGuard.current())null else NexusDownloadLockedWebGuard.blocked()
                override fun shouldOverrideUrlLoading(v:WebView,request:WebResourceRequest):Boolean=
                    request.isForMainFrame&&!allowed(request.url.toString())
            }
            val origins=setOf("https://x.com","https://www.x.com","https://twitter.com","https://www.twitter.com")
            for(asset in listOf("nexus-x-following.js","nexus-x-acquisition.js")){
                val script=app.assets.open(asset).bufferedReader().use{it.readText()}
                WebViewCompat.addDocumentStartJavaScript(web,script,origins)
            }
        }
        try{webGuard.watch{handler.post{view?.let{it.settings.blockNetworkLoads=true;it.stopLoading();it.destroy()};view=null}}}
        catch(failure:Throwable){close();throw failure}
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
    fun followingPage(cursor:String?,expectedOwner:String?=null,expectedAccount:String?=null):FollowingPage{
        if(expectedOwner==null)load("https://x.com/home")
        val owner=expectedOwner?:waitPacket("window.__nexusFollowingReader?.status('') || ''"){it.optString("profile").matches(Regex("/[A-Za-z0-9_]{1,15}"))}
            .getString("profile").trim('/')
        load("https://x.com/$owner/following")
        val first=waitPacket("window.__nexusFollowingReader?.status('') || ''"){p->
            if(p.optString("problem").isNotBlank())throw IOException(p.getString("problem"))
            val actual=p.optString("profile").trim('/')
            if(expectedOwner!=null&&actual.matches(Regex("[A-Za-z0-9_]{1,15}"))&&!actual.equals(owner,true))throw AccountChanged()
            actual.equals(owner,true)&&p.optJSONObject("page")!=null
        }.getJSONObject("page")
        val requested=cursor.orEmpty()
        val packet=if(requested.isBlank())first else{
            val q=JSONObject.quote(requested)
            evaluate("window.__nexusFollowingReader?.next($q); ''")
            waitPacket("window.__nexusFollowingReader?.status($q) || ''"){p->
                if(p.optString("problem").isNotBlank()){
                    if(p.optString("failedCursor")==requested&&p.optInt("statusCode") in setOf(400,404,410))
                        throw ContinuationRejected("Following")
                    throw IOException(p.getString("problem"))
                }
                p.optString("profile").trim('/').equals(owner,true)&&p.optJSONObject("page")!=null
            }.getJSONObject("page")
        }
        val account=packet.getString("account")
        if(expectedAccount!=null&&account!=expectedAccount)throw AccountChanged()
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
    class ContinuationRejected(val kind:String):IOException("X $kind continuation expired; restart its discovery frontier")
    class AccountChanged:IOException("X authenticated account changed during pagination")
    private fun account(owner:String):String{
        val value=main{CookieManager.getInstance().getCookie("https://x.com")}.orEmpty()
        val raw=value.split(';').map{it.trim()}.firstOrNull{it.startsWith("twid=")}?.substringAfter('=')
        val numeric=raw?.let{runCatching{java.net.URLDecoder.decode(it,"UTF-8")}.getOrNull()}
            ?.let{Regex("u=([1-9][0-9]*)").matchEntire(it.trim('"'))?.groupValues?.get(1)}
        return numeric?.let{"x:$it"}?:"handle:"+owner.lowercase()
    }
    /** Deliberate user action on the actual connected account. Do not copy
     * mutation endpoints, treat local tracking as a remote follow, or infer
     * successful state from the click. Require the exact numeric profile. */
    fun setFollowing(handle:String,id:String,desired:Boolean,expectedAccount:String){
        require(handle.matches(Regex("[A-Za-z0-9_]{1,15}"))&&id.matches(Regex("[1-9][0-9]*")))
        require(expectedAccount.matches(Regex("[1-9][0-9]*")))
        val own=followingPage(null,expectedAccount=expectedAccount)
        fun checkAccount(){if(account(own.owner)!="x:$expectedAccount")throw AccountChanged()}
        checkAccount()
        load("https://x.com/$handle")
        val profile=JSONObject.quote("/"+handle.lowercase(java.util.Locale.ROOT))
        val exact=JSONObject.quote(id)
        val stateScript="""(function(){
            if(location.pathname.toLowerCase()!==$profile)return '';
            let col=document.querySelector('[data-testid="primaryColumn"]');
            if(!col)return '';
            let a=col.querySelectorAll('[data-testid="'+$exact+'-follow"],[data-testid="'+$exact+'-unfollow"]');
            if(a.length!==1)return '';
            return JSON.stringify({state:a[0].getAttribute('data-testid').endsWith('-unfollow')});
        })()"""
        val before=waitPacket(stateScript){it.has("state")}.getBoolean("state")
        checkAccount()
        if(before==desired)return
        val oldSuffix=if(desired)"follow" else "unfollow"
        val clickScript="""(function(){
            if(location.pathname.toLowerCase()!==$profile)return '';
            let a=document.querySelectorAll('[data-testid="primaryColumn"] [data-testid="'+$exact+'-$oldSuffix"]');
            if(a.length!==1||a[0].disabled)return '';
            a[0].click();return 'clicked';
        })()"""
        require(evaluate(clickScript)=="clicked"){"The exact X profile action is no longer available"}
        var confirmed=false
        waitPacket("""(function(){
            let dialog=document.querySelector('[role="dialog"] [data-testid="confirmationSheetConfirm"]');
            if(dialog)return JSON.stringify({confirm:true});
            return $stateScript;
        })()"""){packet->
            checkAccount()
            if(!desired&&packet.optBoolean("confirm")&&!confirmed){
                confirmed=evaluate("""(function(){
                    if(location.pathname.toLowerCase()!==$profile)return '';
                    let buttons=document.querySelectorAll('[role="dialog"] [data-testid="confirmationSheetConfirm"]');
                    if(buttons.length!==1)return '';
                    buttons[0].click();return 'confirmed';
                })()""")=="confirmed"
            }
            packet.has("state")&&packet.getBoolean("state")==desired
        }
        checkAccount()
        // Reobserve the exact profile independently after the mutation.
        load("https://x.com/$handle")
        val after=waitPacket(stateScript){it.has("state")}
        checkAccount();require(after.getBoolean("state")==desired){"X Following change was not confirmed"}
    }
    fun timeline(search:String?,cursor:String?,following:Boolean=false,expectedAccount:String?=null):JSONObject{
        val kind=if(search!=null)"SearchTimeline" else if(following)"HomeLatestTimeline" else "HomeTimeline"
        val url=if(search==null)"https://x.com/home" else "https://x.com/search?q="+URLEncoder.encode(search,"UTF-8")+"&src=typed_query&f=live"
        return readTimeline(url,kind,cursor,expectedAccount,if(search==null)if(following)"following" else "for you" else null)
            .also{if(search!=null)require(it.getString("query")==search){"X search returned a different query"}}
    }
    fun artistTimeline(handle:String,id:String,cursor:String?,expectedAccount:String?=null):JSONObject{
        require(handle.matches(Regex("[A-Za-z0-9_]{1,15}"))&&id.matches(Regex("[1-9][0-9]*")))
        return readTimeline("https://x.com/$handle/with_replies","UserTweetsAndReplies",cursor,expectedAccount,null)
            .also{require(it.getString("subject")==id){"X artist identity differs from requested numeric owner"}}
    }
    fun post(id:String):JSONObject{
        require(id.matches(Regex("[1-9][0-9]*")))
        return readTimeline("https://x.com/i/web/status/$id","TweetDetail",null,null,null)
            .also{require(it.getString("subject")==id)}
    }
    private fun readTimeline(url:String,kind:String,cursor:String?,expectedAccount:String?,tab:String?):JSONObject{
        load(url)
        var requested=false
        var attemptedTab=false
        var boundAccount:String?=null
        val quoted=JSONObject.quote(cursor.orEmpty());val operation=JSONObject.quote(kind)
        val status=waitPacket("window.__nexusArtworks?.status($operation,$quoted) || ''"){p->
            if(p.optString("problem").isNotBlank()){
                if(!cursor.isNullOrEmpty()&&p.optString("failedCursor")==cursor&&p.optInt("statusCode") in setOf(400,404,410))
                    throw ContinuationRejected(kind)
                throw IOException(p.getString("problem"))
            }
            val owner=p.optString("owner")
            if(!owner.matches(Regex("[A-Za-z0-9_]{1,15}")))false
            else{
                val actual=account(owner)
                if(expectedAccount!=null&&actual!=expectedAccount||boundAccount!=null&&actual!=boundAccount)throw AccountChanged()
                boundAccount=actual
                if(p.optJSONObject("page")!=null)true
                else{
                    if(tab!=null&&!p.optBoolean("first")&&!attemptedTab){
                        val label=JSONObject.quote(tab)
                        attemptedTab=evaluate("""(function(){
                            const tab=Array.from(document.querySelectorAll('[role="tab"]')).find(x=>x.textContent.trim().toLowerCase()===$label);
                            if(!tab)return '';if(tab.getAttribute('aria-selected')!=='true')tab.click();return 'selected';
                        })()""")=="selected"
                    }
                    if(!cursor.isNullOrEmpty()&&p.optBoolean("first")&&!requested&&!p.optBoolean("pending")){
                        evaluate("window.__nexusArtworks?.next($operation,$quoted); ''");requested=true
                    }
                    false
                }
            }
        }
        val page=status.getJSONObject("page")
        require(page.getString("kind")==kind&&page.getString("cursor")==cursor.orEmpty())
        val actual=account(page.getString("owner"))
        if(actual!=boundAccount)throw AccountChanged()
        return page.put("account",actual)
    }
    override fun close(){
        webGuard.close()
        handler.post{view?.let{web->runCatching{
            web.evaluateJavascript("window.__nexusFollowingReader?.stop();window.__nexusArtworks?.stop()",null)
            web.stopLoading();web.destroy()
        }};view=null}
    }
}
