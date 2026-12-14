package com.azrael.pixivdumpsync

import android.app.Activity
import android.app.DownloadManager
import android.os.Bundle
import android.content.Context
import android.net.Uri
import android.webkit.CookieManager
import android.webkit.URLUtil
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebResourceRequest
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.net.URI
import java.security.MessageDigest

/**
 * Gumroad original-file download browser. A real HTTPS attachment exposed by the
 * current page is sent to Android DownloadManager with same-host session cookies.
 * No purchase, paid content, DRM, or absent file is unlocked by this activity.
 */
class AssetMarketplaceActivity:Activity(){
    companion object {
        const val EXTRA_URL="asterion_marketplace_url"
        private const val HOME="https://gumroad.com/discover?query=3d%20model"
        private fun trustedGumroad(url:String):Boolean=runCatching{
            val u=URI(url)
            val host=u.host?.lowercase().orEmpty()
            u.scheme=="https" &&
                (host=="gumroad.com" || host.endsWith(".gumroad.com"))
        }.getOrDefault(false)
        internal fun safeDownloadUrl(url:String):Boolean=runCatching{
            val u=URI(url)
            val host=u.host?.lowercase().orEmpty()
            if(u.scheme!="https" || host.isEmpty() ||
                host=="localhost" || host.endsWith(".local") ||
                host.contains(":") || u.userInfo!=null)return@runCatching false
            if(Regex("^[0-9.]+$").matches(host)){
                val p=host.split('.').mapNotNull{it.toIntOrNull()}
                if(p.size!=4 || p.any{it>255})return@runCatching false
                if(p[0] in listOf(0,10,127) ||
                    p[0]==192&&p[1]==168 || p[0]==172&&p[1] in 16..31 ||
                    p[0]==169&&p[1]==254)return@runCatching false
            }
            true
        }.getOrDefault(false)
    }
    private lateinit var browser:WebView
    private lateinit var status:TextView
    private val session=System.currentTimeMillis().toString()
    private fun warn(message:String){
        status.text=message
        Toast.makeText(this,message,Toast.LENGTH_LONG).show()
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val ui=NocturneDesign
        val body=LinearLayout(this).apply{
            orientation=LinearLayout.VERTICAL
            setBackgroundColor(ui.background)
            setPadding(ui.px(this@AssetMarketplaceActivity,8),ui.px(this@AssetMarketplaceActivity,7),
                ui.px(this@AssetMarketplaceActivity,8),ui.px(this@AssetMarketplaceActivity,7))
        }
        status=ui.text(this,"Browse products or sign in. Tap an accessible original file to download it.",
            12f,ui.secondary)
        val searchRow=ui.row(this)
        val address=EditText(this).apply{
            hint="Product URL, artist or model name"
            setSingleLine(true);setTextColor(ui.white);setHintTextColor(ui.secondary)
        }
        address.minHeight=ui.px(this,48)
        address.imeOptions=android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH
        searchRow.addView(address,LinearLayout.LayoutParams(0,-2,1f))
        val submit=ui.action(this,"Open",true){
            val query=address.text.toString().trim()
            if(query.isBlank())address.error="Enter a product URL, artist or model"
            else {
                val target=if(query.startsWith("https://"))query
                    else "https://gumroad.com/discover?query="+Uri.encode(query)
                if(trustedGumroad(target))browser.loadUrl(target)
                else warn("Only secure Gumroad product/store pages can open here")
            }
        }
        submit.contentDescription="Open a product or search Gumroad"
        address.setOnEditorActionListener { _,action,_ ->
            action==android.view.inputmethod.EditorInfo.IME_ACTION_SEARCH&&submit.performClick()
        }
        searchRow.addView(submit)
        body.addView(searchRow)
        body.addView(status,ui.lp(this,6,6))
        browser=WebView(this).apply{
            settings.javaScriptEnabled=true
            settings.domStorageEnabled=true
            settings.allowFileAccess=false
            settings.allowContentAccess=false
            CookieManager.getInstance().setAcceptCookie(true)
            CookieManager.getInstance().setAcceptThirdPartyCookies(this,true)
            webViewClient=object:WebViewClient(){
                override fun shouldOverrideUrlLoading(view:WebView,request:WebResourceRequest):Boolean{
                    val url=request.url.toString()
                    if(trustedGumroad(url))return false
                    // Keep unrelated websites outside the credentialed Gumroad browser.
                    if(safeDownloadUrl(url) &&
                        (url.endsWith(".zip",true) || url.endsWith(".blend",true) ||
                         url.endsWith(".fbx",true) || url.endsWith(".7z",true))){
                        enqueue(url,null,null,view.url)
                        return true
                    }
                    if(url.startsWith("https://"))runCatching{
                        startActivity(android.content.Intent(android.content.Intent.ACTION_VIEW,Uri.parse(url)))
                    }
                    return true
                }
                override fun onPageFinished(view:WebView,url:String){
                    super.onPageFinished(view,url)
                    status.text="Gumroad · tap the product's accessible original download"
                }
            }
            setDownloadListener{url,userAgent,disposition,mime,length->
                enqueue(url,disposition,mime,this.url)
            }
        }
        body.addView(browser,LinearLayout.LayoutParams(-1,0,1f))
        com.asterion.nexus.NexusViewRoles.install(this,body)
        val launch=intent.getStringExtra(EXTRA_URL).orEmpty()
        browser.loadUrl(if(trustedGumroad(launch))launch else HOME)
    }
    private fun enqueue(url:String,disposition:String?,mime:String?,referer:String?){
        if(!safeDownloadUrl(url)){warn("Refused an unsafe original-file URL");return}
        val name=URLUtil.guessFileName(url,disposition,mime)
            .substringAfterLast('/').substringAfterLast('\\')
            .replace(Regex("[^\\p{L}\\p{N}._ +()-]"),"_")
            .take(120).ifBlank{"original_asset"}
        val token=MessageDigest.getInstance("SHA-256").digest(url.toByteArray())
            .joinToString(""){"%02x".format(it)}
        val prefs=getSharedPreferences("asterion_marketplace_downloads",Context.MODE_PRIVATE)
        val dm=getSystemService(DownloadManager::class.java)
        val old=prefs.getLong(token,-1L)
        if(old>0L){
            val isActive=runCatching{
                dm.query(DownloadManager.Query().setFilterById(old))?.use{c->
                    if(!c.moveToFirst())false else {
                        val state=c.getInt(c.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))
                        state in listOf(DownloadManager.STATUS_PENDING,DownloadManager.STATUS_RUNNING,
                            DownloadManager.STATUS_PAUSED,DownloadManager.STATUS_SUCCESSFUL)
                    }
                }==true
            }.getOrDefault(false)
            if(isActive){warn("Already queued or saved: "+name);return}
        }
        runCatching{
            NexusDownloadStaging.enqueue(this,url,"Assets",name,referer?.takeIf{trustedGumroad(it)},
                CookieManager.getInstance().getCookie(url)?.takeIf{it.isNotBlank()})
        }.onSuccess{id->
            if(id!=null)prefs.edit().putLong(token,id).apply()
            warn(if(id!=null)"Original queued for TeraBox" else "This original is already tracked")
        }.onFailure{warn("Original file could not be queued")}
    }
    override fun onDestroy(){
        if(::browser.isInitialized){browser.stopLoading();browser.destroy()}
        super.onDestroy()
    }
}
