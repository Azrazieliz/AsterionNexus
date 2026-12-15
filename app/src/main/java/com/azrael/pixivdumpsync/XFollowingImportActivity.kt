package com.azrael.pixivdumpsync

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebResourceRequest
import android.widget.LinearLayout
import android.widget.TextView
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import org.json.JSONObject
import java.security.MessageDigest
import java.util.concurrent.Executors

/** Import the authenticated account's real Following pages without scanning
 * rendered cells or scrolling. Preserve every committed subscription on stop,
 * retry, navigation, account change and process recreation. */
class XFollowingImportActivity:Activity(){
    private val ui=NocturneDesign
    private val handler=Handler(Looper.getMainLooper())
    private val writer=Executors.newSingleThreadExecutor()
    private lateinit var browser:WebView
    private lateinit var status:TextView
    private lateinit var retry:TextView
    private lateinit var stop:TextView
    private var active=false
    private var stopped=false
    private var writing=false
    private var evaluating=false
    private var finished=false
    @Volatile private var generation=0L
    private var owner=""
    private var account=""
    private var requested=""
    private var firstDigest=""
    private var observed=0
    private var newlySaved=0
    private var sentNext=false
    private var script:androidx.webkit.ScriptHandler?=null

    private fun allowed(value:String):Boolean{
        val uri=Uri.parse(value)
        return uri.scheme=="https"&&uri.userInfo==null&&
            uri.host.orEmpty().lowercase(java.util.Locale.ROOT) in
            setOf("x.com","www.x.com","twitter.com","www.twitter.com")&&
            uri.port in setOf(-1,443)
    }
    private fun validHandle(value:String)=XFollowingImportPolicy.isFollowedAccount(value,true)
    private fun canonical(value:String)=value.lowercase(java.util.Locale.ROOT)
    private fun hash(value:String)=MessageDigest.getInstance("SHA-256")
        .digest(value.toByteArray(Charsets.UTF_8)).joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun label(message:String){if(!isDestroyed&&!isFinishing)status.text=message}

    override fun onCreate(state:Bundle?){
        super.onCreate(state)
        val root=LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL
            setBackgroundColor(ui.background)
        }
        val pad=ui.px(this,12)
        androidx.core.view.WindowCompat.setDecorFitsSystemWindows(window,false)
        androidx.core.view.ViewCompat.setOnApplyWindowInsetsListener(root){view,insets->
            val bars=insets.getInsets(androidx.core.view.WindowInsetsCompat.Type.systemBars() or
                androidx.core.view.WindowInsetsCompat.Type.displayCutout() or androidx.core.view.WindowInsetsCompat.Type.ime())
            view.setPadding(bars.left+pad,bars.top+pad,bars.right+pad,bars.bottom+pad)
            insets
        }
        root.addView(ui.text(this,"Import X Following",20f,ui.white,true))
        status=ui.text(this,"Checking the signed-in X account",13f,ui.secondary)
        root.addView(status,ui.lp(this,8))
        browser=WebView(this).apply{
            settings.javaScriptEnabled=true
            settings.domStorageEnabled=true
            settings.allowFileAccess=false
            settings.allowContentAccess=false
            android.webkit.CookieManager.getInstance().setAcceptCookie(true)
            webViewClient=object:WebViewClient(){
                override fun shouldOverrideUrlLoading(v:WebView,request:WebResourceRequest):Boolean{
                    return !allowed(request.url.toString())
                }
                override fun onPageStarted(v:WebView,url:String?,favicon:android.graphics.Bitmap?){
                    // Ignore obsolete callbacks when a real login/profile page
                    // replaces the document. Already committed rows remain.
                    generation++
                    evaluating=false
                    if(!writing){
                        account="";requested="";firstDigest=""
                        observed=0;newlySaved=0;sentNext=false
                    }
                }
            }
        }
        root.addView(browser,LinearLayout.LayoutParams(-1,0,1f))
        val footer=ui.row(this)
        retry=ui.action(this,"Retry import",false){restart()}
        stop=ui.action(this,"Stop & return",true){returnAfterWrites()}
        footer.addView(retry,LinearLayout.LayoutParams(0,-2,1f))
        footer.addView(stop,LinearLayout.LayoutParams(0,-2,1f))
        root.addView(footer,ui.lp(this,5))
        setContentView(root)
        androidx.core.view.ViewCompat.requestApplyInsets(root)
        if(WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)){
            val source=assets.open("nexus-x-following.js").bufferedReader().use{it.readText()}
            script=WebViewCompat.addDocumentStartJavaScript(browser,source,
                setOf("https://x.com","https://www.x.com","https://twitter.com","https://www.twitter.com"))
            browser.loadUrl("https://x.com/home")
        }else{
            stopped=true
            retry.isEnabled=false
            label("Update Android System WebView to use authenticated page import. Saved accounts are unchanged.")
        }
    }

    private fun restart(){
        if(writing||isDestroyed||isFinishing||script==null)return
        generation++
        finished=false;stopped=false;evaluating=false
        owner="";account="";requested="";firstDigest=""
        observed=0;newlySaved=0;sentNext=false
        browser.stopLoading()
        label("Checking the signed-in X account")
        browser.loadUrl("https://x.com/home")
        handler.removeCallbacks(poll)
        if(active)handler.post(poll)
    }

    private fun returnAfterWrites(){
        if(stopped&&isFinishing)return
        stopped=true
        handler.removeCallbacks(poll)
        browser.evaluateJavascript("window.__nexusFollowingReader?.stop()",null)
        stop.isEnabled=false;retry.isEnabled=false
        label("Saving verified accounts before returning")
        writer.execute{
            runOnUiThread{
                if(!isDestroyed&&!isFinishing){
                    setResult(RESULT_OK)
                    finish()
                }
            }
        }
    }

    private fun fail(message:String){
        stopped=true
        browser.evaluateJavascript("window.__nexusFollowingReader?.stop()",null)
        label(message+" · "+observed+" accounts observed in this import. Committed subscriptions remain saved. Retry to continue.")
        retry.isEnabled=true
    }

    private val poll=object:Runnable{
        override fun run(){
            if(!active||stopped||finished||isDestroyed||isFinishing)return
            if(!evaluating&&!writing&&allowed(browser.url.orEmpty())){
                val token=generation
                evaluating=true
                browser.evaluateJavascript(
                    "window.__nexusFollowingReader?.status("+JSONObject.quote(requested)+") || ''"
                ){encoded->
                    if(token!=generation||isFinishing||isDestroyed)return@evaluateJavascript
                    evaluating=false
                    if(stopped||!active||finished)return@evaluateJavascript
                    val packet=runCatching{
                        val decoded=org.json.JSONTokener(encoded).nextValue() as String
                        JSONObject(decoded)
                    }.getOrNull()
                    if(packet!=null)acceptStatus(packet)
                }
            }
            handler.postDelayed(this,450L)
        }
    }

    private fun acceptStatus(packet:JSONObject){
        val href=packet.optString("profile")
        val verified=href.trim('/').takeIf{validHandle(it)}
        val path=packet.optString("path")
        if(verified==null){
            label("Sign in to X. Import starts when the account profile is verified.")
            return
        }
        if(!XFollowingImportPolicy.isAuthenticatedOwnFollowingPage(path,verified,href)){
            // Use the site's authenticated Profile navigation identity, not
            // an empty field or a username copied from another user's list.
            if(owner!=verified){
                owner=verified
                label("Opening @"+owner+"'s Following list")
                val origin=Uri.parse(browser.url.orEmpty()).let{it.scheme+"://"+it.authority}
                browser.loadUrl(origin+"/"+owner+"/following")
            }else if(!path.endsWith("/following",true)){
                label("Open your signed-in account's Following list, or retry.")
            }
            return
        }
        if(owner.isNotBlank()&&!owner.equals(verified,true)){
            fail("Signed-in account changed")
            return
        }
        owner=verified
        val page=packet.optJSONObject("page")
        if(page==null){
            val problem=packet.optString("problem")
            if(problem.isNotBlank()){
                fail(problem);return
            }
            if(requested.isNotEmpty()&&!packet.optBoolean("pending")){
                if(!sentNext)requestNext(requested)
                else fail("Following continuation returned no verified page")
            }
            if(observed==0&&!stopped)label("Reading verified Following list for @"+owner)
            return
        }
        acceptPage(page)
    }

    private fun requestNext(cursor:String){
        if(stopped||finished||!active||cursor.isEmpty())return
        sentNext=true
        browser.evaluateJavascript("window.__nexusFollowingReader?.next("+JSONObject.quote(cursor)+")",null)
    }

    private fun acceptPage(page:JSONObject){
        if(writing||stopped||finished)return
        val id=page.optString("account")
        val pageOwner=page.optString("owner")
        if(!XFollowIdentityStore.validId(id)||(account.isNotEmpty()&&account!=id)||
            !pageOwner.equals(owner,true)||
            !XFollowingImportPolicy.isOwnFollowingPage(page.optString("path"),owner)||
            page.optString("cursor")!=requested){
            fail("Following page identity changed");return
        }
        val users=runCatching{
            val array=page.getJSONArray("users")
            require(array.length()<=2048)
            (0 until array.length()).map{i->
                val user=array.getJSONObject(i)
                XFollowedIdentity(user.getString("id"),canonical(user.getString("handle")))
            }.also{list->require(list.map{it.id}.distinct().size==list.size&&list.all{
                XFollowIdentityStore.validId(it.id)&&it.id!=id&&validHandle(it.handle)&&!it.handle.equals(pageOwner,true)
            })}
        }.getOrElse{fail("Following page contains invalid account identities");return}
        account=id
        val next=page.optString("next")
        val terminal=page.optBoolean("terminal",false)
        val count=page.optInt("total",-1).takeIf{it>=0}
        if(requested.isEmpty())firstDigest=hash(account+"|"+canonical(owner)+"|"+
            users.joinToString(","){it.id+":"+it.handle}+"|"+next+"|"+terminal+"|"+count)
        writing=true
        retry.isEnabled=false
        val token=generation
        val pageCursor=requested
        val sessionOwner=owner
        val sessionAccount=account
        val signature=firstDigest
        val app=applicationContext
        writer.execute{
            val result=runCatching{
                XPhotoQueue(app).use{queue->queue.commitFollowingPage(sessionAccount,sessionOwner,
                    signature,pageCursor,users,next,terminal,count){
                        // The verified page may finish during Stop & return,
                        // never after another document has replaced it.
                        check(token==generation){"Following page changed"}
                    }}
            }
            runOnUiThread{
                writing=false
                if(isDestroyed||isFinishing)return@runOnUiThread
                retry.isEnabled=true
                if(token!=generation){fail("Following page changed");return@runOnUiThread}
                result.onFailure{fail(it.message?:"Could not save accounts")}
                    .onSuccess{receipt->
                        observed=receipt.count;newlySaved=receipt.added
                        browser.evaluateJavascript("window.__nexusFollowingReader?.acknowledge("+JSONObject.quote(pageCursor)+")",null)
                        if(stopped)return@onSuccess
                        if(receipt.exhausted){
                            if(receipt.complete){
                                finished=true
                                label("Imported "+observed+" followed accounts · "+newlySaved+" new")
                                stop.text="Done"
                            }else fail(if(receipt.total==null)"Following count unavailable; observed accounts retained without a completeness claim" else "Following ended before its reported account count")
                        }else{
                            requested=receipt.next;sentNext=false
                            label("Saved "+observed+(receipt.total?.let{" / "+it}?:"")+" followed accounts · "+newlySaved+" new")
                            requestNext(requested)
                        }
                    }
            }
        }
    }

    override fun onResume(){
        super.onResume()
        active=true
        handler.removeCallbacks(poll)
        if(!stopped&&!finished)handler.post(poll)
    }
    override fun onPause(){
        active=false
        handler.removeCallbacks(poll)
        super.onPause()
    }
    override fun onDestroy(){
        generation++
        stopped=true;handler.removeCallbacksAndMessages(null)
        script?.remove();script=null
        if(::browser.isInitialized){browser.stopLoading();browser.destroy()}
        writer.shutdown()
        super.onDestroy()
    }
}