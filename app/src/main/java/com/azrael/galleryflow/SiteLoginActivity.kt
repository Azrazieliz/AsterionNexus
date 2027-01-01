package com.azrael.galleryflow

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebChromeClient
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import com.asterion.nexus.NexusDownloadWebviewGuard
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import com.azrael.pixivdumpsync.NocturneDesign
import com.azrael.pixivdumpsync.SearchRanking

/**
 * A source-owned browser session. No passwords or raw cookies are copied into
 * settings or app databases; the WebView cookie jar owns its session data.
 */
object SiteSession {
    private const val PREFS="asterion_site_connections"
    fun validLoginUrl(url:String):Boolean =
        SearchRanking.validUrl(url) && Uri.parse(url).scheme.equals("https",true)
    fun cookie(url:String):String? {
        if(!validLoginUrl(url))return null
        return runCatching{CookieManager.getInstance().getCookie(url)}
            .getOrNull()?.takeIf{it.isNotBlank()}
    }
    /**
     * Prefer the owner's main-process cookie jar. Android requires isolated
     * WebView directories for VideoFlow's two services, so calling the local
     * CookieManager from those services would silently lose the login.
     */
    fun cookie(context:Context,url:String):String? {
        if(!validLoginUrl(url))return null
        val process=if(android.os.Build.VERSION.SDK_INT>=28)
            android.app.Application.getProcessName() else context.packageName
        if(process==context.packageName)return cookie(url)
        if(!bound(context,url))return null
        val fromMain=runCatching {
            val provider=Uri.parse("content://"+context.packageName+".session-cookies")
            context.contentResolver.call(
                provider,"read_site_cookie",url,null)?.getString("cookie")
        }.getOrNull()
        return fromMain?.takeIf{it.isNotBlank()}?:cookie(url)
    }

    private fun host(url:String):String = Uri.parse(url).host.orEmpty()
        .lowercase(java.util.Locale.ROOT).removePrefix("www.")
    fun bound(context:Context,url:String):Boolean{
        if(!validLoginUrl(url))return false
        // SharedPreferences are not synchronously coherent across Android
        // processes. Ask the main process, which owns the user's connection,
        // rather than rejecting a legitimate session from a stale agent cache.
        if(android.os.Build.VERSION.SDK_INT>=28 &&
            android.app.Application.getProcessName()!=context.packageName){
            return runCatching {
                val authority=Uri.parse(
                    "content://"+context.packageName+".session-cookies")
                context.contentResolver.call(
                    authority,"is_site_connected",url,null)
                    ?.getBoolean("connected")==true
            }.getOrDefault(false)
        }
        val key=host(url)
        if(!context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
            .getBoolean(key,false))return false
        return if(key=="x.com"||key=="twitter.com")
            cookie(url)?.split(';')?.any{it.trim().startsWith("auth_token=")}==true
        else true // Accessible browser session saved; cookies are optional.
    }
    /** Affirmative local evidence for the narrow public direct-file lane.
     * A failed remote-process read is not "no session". Never read or copy
     * cookies when deciding whether this request is anonymous. */
    internal fun mayUseAnonymousDirect(context:Context,url:String):Boolean{
        require(validLoginUrl(url))
        if(android.os.Build.VERSION.SDK_INT>=28&&android.app.Application.getProcessName()!=context.packageName){
            val result=context.contentResolver.call(
                Uri.parse("content://"+context.packageName+".session-cookies"),
                "is_direct_anonymous",url,null)
            check(result?.containsKey("eligible")==true){"Publisher session state is unavailable"}
            return result.getBoolean("eligible")
        }
        val state=context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).all
        val key=host(url)
        return state[key]!=true&&state["disconnected:"+key]!=true
    }
    /** Explicit revocation differs from an anonymous/never-connected site.
     * Keep the owner's browser cookies untouched, but prevent a revoked
     * source's preview request from reusing those credentials. */
    fun explicitlyDisconnected(context:Context,url:String):Boolean{
        if(!validLoginUrl(url))return false
        if(android.app.Application.getProcessName()!=context.packageName){
            return context.contentResolver.call(
                Uri.parse("content://"+context.packageName+".session-cookies"),
                "is_site_disconnected",url,null)?.getBoolean("disconnected")
                ?:throw IllegalStateException("Session authority unavailable")
        }
        return context.getSharedPreferences(PREFS,Context.MODE_PRIVATE)
            .getBoolean("disconnected:"+host(url),false)
    }
    fun save(context:Context,url:String){
        require(validLoginUrl(url))
        check(context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit()
            .putBoolean(host(url),true).remove("disconnected:"+host(url)).commit()){
            "Website connection could not be saved"
        }
        com.azrael.pixivdumpsync.DownloadStateSignals.previewAccessChanged(context)
    }
    fun disconnect(context:Context,url:String) {
        require(validLoginUrl(url))
        check(context.getSharedPreferences(PREFS,Context.MODE_PRIVATE).edit()
            .remove(host(url)).putBoolean("disconnected:"+host(url),true).commit()){
            "Website connection could not be revoked"
        }
        com.azrael.pixivdumpsync.DownloadStateSignals.previewAccessChanged(context)
    }
}

class SiteLoginActivity:Activity() {
    companion object {
        const val EXTRA_URL="site_login_url"
        const val EXTRA_RETRY_VIDEO_ID="site_login_retry_video_id"
    }
    private var browser:WebView?=null
    private var downloadGuard:NexusDownloadWebviewGuard?=null
    private fun allowedRoute()=downloadGuard?.permits()!=false
    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        val address=intent.getStringExtra(EXTRA_URL).orEmpty()
        if(!SiteSession.validLoginUrl(address)){
            Toast.makeText(this,"Choose a valid HTTPS site to sign in",Toast.LENGTH_LONG).show()
            finish();return
        }
        downloadGuard=try{NexusDownloadWebviewGuard.begin(this,acquisitionActivity=true)}
        catch(_:Exception){
            Toast.makeText(this,NexusDownloadWebviewGuard.UNAVAILABLE,Toast.LENGTH_LONG).show()
            finish();return
        }
        if(!allowedRoute()){finish();return}
        val ui=NocturneDesign
        val shell=LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL
            setBackgroundColor(ui.background)
        }
        val archivebate=Uri.parse(address).host.orEmpty().removePrefix("www.")=="archivebate.com"
        val mp4VerificationId=intent.getLongExtra(EXTRA_RETRY_VIDEO_ID,-1L)
        val mp4HentaiVerification=mp4VerificationId>0L &&
            com.asterion.videoflow.NetworkRoute.siteKey(address)=="mp4hentai.com" &&
            com.asterion.videoflow.VideoSiteProfiles.isVideoPage(address)
        val title=ui.text(this,if(archivebate)"Connect Archivebate listing" else
            "Connect website account",19f,ui.white,true)
        title.setPadding(ui.px(this,15),ui.px(this,14),ui.px(this,15),ui.px(this,4))
        shell.addView(title)
        shell.addView(ui.text(this,
            if(archivebate)
                "Use Archivebate's own Continue control to display real video cards, then SAVE CONNECTION. No account login is needed for publicly available recordings."
            else if(mp4HentaiVerification)
                "Follow this exact selected post's Mirror download link into its file host. Complete the host's own verification, then SAVE CONNECTION. Only this queued video will be retried; no CAPTCHA is bypassed."
            else "Log in on the website. Cookies stay in Android's browser storage; sign-in is not shared with other sites.",
            12f,ui.secondary).apply{
            setPadding(ui.px(this@SiteLoginActivity,15),0,
                ui.px(this@SiteLoginActivity,15),ui.px(this@SiteLoginActivity,10))
        })
        if(!allowedRoute()){finish();return}
        val web=WebView(this)
        browser=web
        if(downloadGuard?.attach(web)==false){finish();return}
        CookieManager.getInstance().setAcceptCookie(true)
        CookieManager.getInstance().setAcceptThirdPartyCookies(web,false)
        web.settings.javaScriptEnabled=true
        web.settings.domStorageEnabled=true
        web.settings.allowFileAccess=false
        web.settings.allowContentAccess=false
        web.webViewClient=object:WebViewClient(){
            override fun shouldOverrideUrlLoading(view:WebView,request:WebResourceRequest)=!allowedRoute()
            override fun shouldInterceptRequest(view:WebView,request:WebResourceRequest):WebResourceResponse?=
                downloadGuard?.blockedResponse()
        }
        web.webChromeClient=WebChromeClient()
        shell.addView(web,LinearLayout.LayoutParams(-1,0,1f))
        val actions=ui.row(this)
        actions.addView(ui.action(this,"BACK"){
            if(allowedRoute()&&web.canGoBack())web.goBack() else finish()
        },LinearLayout.LayoutParams(0,-2,1f))
        actions.addView(ui.action(this,"SAVE CONNECTION",true) save@{
            if(!allowedRoute())return@save
            val xSite=Uri.parse(address).host.orEmpty().removePrefix("www.") in
                setOf("x.com","twitter.com")
            web.evaluateJavascript("""(function(){
                const title=document.title||'';
                const body=(document.body?.innerText||'').slice(0,800);
                const visibleChallenge=[...document.querySelectorAll(
                    'form#file-captcha,input[name*=captcha],.cf-turnstile,'+
                    '.h-captcha,.g-recaptcha,[data-sitekey]')].some(el=>{
                    const rect=el.getBoundingClientRect();
                    return rect.width>0 && rect.height>0;
                });
                const good=document.readyState==='complete' &&
                    !visibleChallenge &&
                    !/just a moment|attention required|verify you are human|enable javascript and cookies|access denied|403 forbidden|rate limit/i.test(title+' '+body);
                const watchLinks=document.querySelectorAll(
                    'a[href*="/watch/"],video[src],video source[src]').length;
                // Do not mark a saved site as accessible merely because its
                // Cloudflare/403 shell returned HTTP 200. The actual publisher
                // must expose real first-party cards or a selected watch page.
                const sameHost=u=>{try{
                    return new URL(u,location.href).hostname.replace(/^www\./,'')===
                        location.hostname.replace(/^www\./,'');
                }catch(_){return false;}};
                const links=[...document.querySelectorAll('a[href]')]
                    .filter(el=>sameHost(el.href))
                    .map(el=>new URL(el.href,location.href).pathname);
                const javPosts=links.filter(p=>
                    /^\/[0-9]{4,10}\/[a-z0-9_-]{4,240}\/?$/i.test(p)).length;
                const torrentCards=links.filter(p=>
                    /^\/torrent\/[a-z0-9_-]{2,100}\/?$/i.test(p)).length;
                const isSelectedJavPost=
                    /^\/[0-9]{4,10}\/[a-z0-9_-]{4,240}\/?$/i.test(location.pathname);
                return JSON.stringify({good:good,host:location.hostname,
                    url:location.href,
                    watchLinks:watchLinks,javPosts:javPosts,
                    torrentCards:torrentCards,isSelectedJavPost:isSelectedJavPost});
            })()""") result@{value->
                if(isFinishing||isDestroyed||!allowedRoute())return@result
                val info=runCatching {
                    org.json.JSONObject(org.json.JSONTokener(value).nextValue() as String)
                }.getOrNull()
                val currentHost=info?.optString("host").orEmpty()
                    .lowercase(java.util.Locale.ROOT).removePrefix("www.")
                val expectedHost=Uri.parse(address).host.orEmpty()
                    .lowercase(java.util.Locale.ROOT).removePrefix("www.")
                val visibleUrl=info?.optString("url").orEmpty()
                val verifiedSelectedHoster=mp4HentaiVerification &&
                    com.asterion.videoflow.Mp4HentaiPublishedHost
                        .eligibleUserVerifiedHosterPage(address,visibleUrl)
                val pageOk=info?.optBoolean("good")==true &&
                    (currentHost==expectedHost || verifiedSelectedHoster) &&
                    (!mp4HentaiVerification || verifiedSelectedHoster)
                // Archivebate's empty age-gate shell previously passed this
                // test as a valid connection even with ZERO public videos.
                // A saved cookie alone is not proof that catalog data loaded.
                val archive=expectedHost=="archivebate.com"
                val jav=expectedHost=="jav.guru"
                val onejav=expectedHost=="onejav.com"
                val hasPublicVideos=info?.optInt("watchLinks",0)?:0
                val javAccess=(info?.optInt("javPosts",0)?:0)>0 ||
                    info?.optBoolean("isSelectedJavPost")==true
                val torrentAccess=(info?.optInt("torrentCards",0)?:0)>0
                val authenticated=pageOk &&
                    (!archive || hasPublicVideos>0) &&
                    (!jav || javAccess) && (!onejav || torrentAccess) &&
                    (!xSite || SiteSession.cookie(address)?.split(';')?.any{
                        it.trim().startsWith("auth_token=")}==true)
                if(authenticated){
                    if(!allowedRoute())return@result
                    CookieManager.getInstance().flush()
                    if(!allowedRoute())return@result
                    // In the selected MP4Hentai case the owner has navigated
                    // from the original article to one of its actual file
                    // hosters. Save only that host's same-origin browser
                    // connection, not a false login to the publisher.
                    SiteSession.save(this,if(verifiedSelectedHoster)
                        visibleUrl else address)
                    kotlin.concurrent.thread(name="download-v11-website-access",isDaemon=true){
                        runCatching{com.asterion.nexus.NexusDownloadV11Runtime.kick(applicationContext)}
                    }
                }
                Toast.makeText(this,if(authenticated)
                    "Browser session saved. Access to restricted media still depends on account entitlement."
                    else if(archive && pageOk)
                        "Archivebate loaded without any video cards. "+
                        "Use the site's own Continue control; no catalog access verified."
                    else if(jav && pageOk)
                        "Jav Guru did not expose a real video post. "+
                        "Complete the website's own verification before saving."
                    else if(onejav && pageOk)
                        "OneJAV exposed no torrent cards. Provider access is "+
                        "currently restricted; no account connection saved."
                    else if(mp4HentaiVerification)
                        "Open the exact selected download file host, complete its verification, then SAVE CONNECTION. No session was saved."
                    else "Website verification is incomplete. Connection not saved.",
                    Toast.LENGTH_LONG).show()
                if(authenticated){
                    setResult(RESULT_OK,Intent().putExtra(EXTRA_URL,address))
                    finish()
                }
            }
        },LinearLayout.LayoutParams(0,-2,1f))
        actions.setPadding(ui.px(this,12),ui.px(this,8),ui.px(this,12),ui.px(this,8))
        shell.addView(actions)
        com.asterion.nexus.NexusViewRoles.install(this,shell)
        if(allowedRoute())web.loadUrl(address) else finish()
    }
    override fun onDestroy(){
        downloadGuard?.close()
        browser?.apply{stopLoading();destroy()}
        browser=null
        super.onDestroy()
    }
    @Suppress("DEPRECATION")
    override fun onBackPressed(){
        val w=browser
        if(allowedRoute()&&w!=null&&w.canGoBack())w.goBack() else super.onBackPressed()
    }
}
