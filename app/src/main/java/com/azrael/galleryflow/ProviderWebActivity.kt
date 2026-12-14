package com.azrael.galleryflow

import android.app.Activity
import android.content.Context
import android.content.Intent
import com.asterion.nexus.NexusViewRoles
import com.azrael.pixivdumpsync.NocturneDesign as Design
import android.net.Uri
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.DownloadListener
import android.webkit.URLUtil
import android.webkit.WebChromeClient
import android.webkit.WebView
import android.webkit.WebViewClient
import android.webkit.WebResourceRequest
import com.azrael.pixivdumpsync.ResourceDownloads
import com.azrael.pixivdumpsync.NovelEpubParser
import android.view.View
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import java.net.URI
import java.util.Locale

class ProviderWebActivity : Activity() {
    private lateinit var webView: WebView
    private lateinit var status: TextView

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)

        val url = intent.getStringExtra(EXTRA_URL)?.takeIf { it.startsWith("http") }
            ?: run {
                finish()
                return
            }

        if (shouldUseExternalBrowser(url)) {
            android.app.AlertDialog.Builder(this)
                .setTitle("External browser required")
                .setMessage("This account provider requires a separate browser. "+
                    "Open it explicitly, or remain in Asterion.")
                .setPositiveButton("OPEN EXTERNAL BROWSER"){_,_->
                    runCatching{
                        startActivity(Intent(Intent.ACTION_VIEW,Uri.parse(url)))
                    }.onFailure{
                        Toast.makeText(this,it.message?:"Browser unavailable",
                            Toast.LENGTH_LONG).show()
                    }
                    finish()
                }
                .setNegativeButton("CANCEL"){_,_->finish()}
                .setOnCancelListener{finish()}
                .show()
            return
        }

        window.statusBarColor = NexusViewRoles.CANVAS
        window.navigationBarColor = NexusViewRoles.CANVAS

        status = TextView(this).apply {
            setTextColor(NexusViewRoles.TEXT)
            maxLines=2
            ellipsize=android.text.TextUtils.TruncateAt.END
            accessibilityLiveRegion=View.ACCESSIBILITY_LIVE_REGION_POLITE
            textSize = 13f
            setPadding(dp(12), dp(10), dp(12), dp(10))
            text = "Provider page"
        }

        webView = WebView(this).apply {
            settings.javaScriptEnabled = true
            settings.domStorageEnabled = true
            settings.databaseEnabled = true
            settings.userAgentString = HttpClient.USER_AGENT
            webViewClient = object : WebViewClient() {
                override fun shouldOverrideUrlLoading(view: WebView, request: WebResourceRequest): Boolean {
                    val link=request.url.toString()
                    val folder=intent.getStringExtra(EXTRA_FOLDER).orEmpty()
                    // Universal site browsing: magnet and torrent links work
                    // regardless of the source module from which browsing began.
                    val torrent=link.startsWith("magnet:?xt=urn:btih:",true) ||
                        (link.startsWith("https://",true) && runCatching{
                            URI(link).path.orEmpty().endsWith(".torrent",true)
                        }.getOrDefault(false))
                    if(torrent){
                        val target=folder.takeIf{it in setOf(
                            "Games","Adult","Books","Videos","Files")} ?: "Files"
                        ResourceDownloads.route(this@ProviderWebActivity,link,target)
                        return true
                    }
                    return false
                }
                override fun onPageFinished(view: WebView?, pageUrl: String?) {
                    CookieManager.getInstance().flush()
                    // Do not echo account fragments or temporary download links into chrome.
                    status.text = pageUrl?.let { Uri.parse(it).host } ?: "Provider page"
                }
            }
            webChromeClient = WebChromeClient()
            setDownloadListener(providerDownloadListener())
        }

        CookieManager.getInstance().apply {
            setAcceptCookie(true)
            setAcceptThirdPartyCookies(webView, true)
        }

        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(NexusViewRoles.CANVAS)
        }
        val tools = Design.row(this)
        tools.addView(status,LinearLayout.LayoutParams(0,-2,1f))
        tools.addView(Design.action(this,"Page actions"){ showActions(tools,url) })
        root.addView(tools,LinearLayout.LayoutParams(-1,-2))
        root.addView(webView, LinearLayout.LayoutParams(-1, 0, 1f))
        NexusViewRoles.install(this,root)
        webView.loadUrl(url)
    }

    /** Preserve the browser viewport at high font scale. Context operations
     * apply only to the page that was visible when the menu was opened. */
    private fun showActions(anchor:View,initial:String){
        val page=webView.url
        val menu=android.widget.PopupMenu(this,anchor,android.view.Gravity.END)
        menu.menu.add("Save media loaded on this page").setOnMenuItemClickListener {
            if(page!=null&&webView.url==page)collectVisibleMedia()
            else status.text="Wait for the page to load and try again"
            true
        }
        if(page!=null&&NovelEpubParser.supportedSeries(page)){
            menu.menu.add("Archive all chapters · ZIP / EPUB").setOnMenuItemClickListener {
                if(page==webView.url&&NovelEpubParser.supportedSeries(page))
                    ResourceDownloads.route(this,page,"Books")
                else status.text="Return to the novel series before saving chapters"
                true
            }
        }
        menu.menu.add("Connect or change website account").setOnMenuItemClickListener {
            val site=page?.takeIf{it.startsWith("https://")}?:initial
            if(webView.url!=page)status.text="Page changed. Choose the account action again."
            else startActivity(Intent(this,SiteLoginActivity::class.java)
                .putExtra(SiteLoginActivity.EXTRA_URL,site))
            true
        }
        menu.menu.add("Read page status").setOnMenuItemClickListener {
            android.app.AlertDialog.Builder(this).setTitle("Provider page")
                .setMessage(status.text).setPositiveButton("Done",null).show()
            true
        }
        menu.show()
    }

    override fun onBackPressed() {
        if (::webView.isInitialized && webView.canGoBack()) webView.goBack()
        else super.onBackPressed()
    }

    override fun onDestroy() {
        if (::webView.isInitialized) {
            CookieManager.getInstance().flush()
            webView.stopLoading()
            webView.destroy()
        }
        super.onDestroy()
    }

    private fun shouldUseExternalBrowser(url: String): Boolean {
        val host = runCatching { URI(url).host?.lowercase(Locale.ROOT).orEmpty() }.getOrDefault("")
        // Ordinary storage and creator sites remain inside Asterion. Google
        // OAuth forbids embedded WebViews and must explicitly use a browser.
        return host == "accounts.google.com"
    }

    /** Browser DOM scan only. Media absent from the signed-in page is not
     * fabricated or obtained from undocumented account APIs.
     */
    private fun collectVisibleMedia() {
        val page=webView.url.orEmpty()
        status.text="Finding media already loaded in the browser…"
        webView.evaluateJavascript("""(function(){
            const found=[];const seen=new Set();
            const add=(raw,kind,name)=>{
                if(!raw || found.length>=150)return;
                try {
                    const u=new URL(raw,location.href);
                    if(u.protocol!=='https:'||seen.has(u.href))return;
                    seen.add(u.href);
                    found.push({url:u.href,kind:kind,filename:name||''});
                }catch(e){}
            };
            const container=document.querySelector('main')||document.body;
            if(!container)return JSON.stringify([]);
            const fileExt=/\.(?:jpg|jpeg|png|gif|webp|avif|mp4|m4v|mov|webm|mp3|flac|m4a|wav|ogg|opus|zip|7z|rar|epub|apk|blend|fbx|glb|gltf|stl|pmx|pmd)(?:$|[?#])/i;
            for(const a of container.querySelectorAll('a[href]')){
                if(a.hasAttribute('download')||fileExt.test(a.href))
                    add(a.href,'file',a.getAttribute('download')||'');
            }
            for(const v of container.querySelectorAll('video')){
                add(v.currentSrc||v.src,'video','');
                for(const x of v.querySelectorAll('source[src]'))
                    add(x.src,'video','');
            }
            for(const img of container.querySelectorAll('img')){
                if(img.naturalWidth<850||img.naturalHeight<500)continue;
                const original=img.getAttribute('data-original')||
                    img.getAttribute('data-full')||img.currentSrc||img.src;
                add(original,'image','');
            }
            return JSON.stringify(found);
        })()"""){raw->
            val parsed=runCatching{
                val wrapped=org.json.JSONTokener(raw).nextValue() as String
                val list=org.json.JSONArray(wrapped)
                (0 until minOf(list.length(),150)).mapNotNull{n->
                    val item=list.optJSONObject(n)?:return@mapNotNull null
                    com.azrael.pixivdumpsync.VisibleMedia(
                        item.optString("url"),item.optString("kind"),
                        item.optString("filename"))
                }.filter{com.azrael.pixivdumpsync.VisibleMediaSupport.accepted(page,it)}
            }
            parsed.onFailure{status.text="Could not inspect loaded media. Let the page finish loading and try again."}
            parsed.onSuccess{files->
                if(files.isEmpty()){
                    status.text="No direct media files are loaded. Scroll posts, sign in if required, and scan again."
                }else{
                    status.text=files.size.toString()+" media links found · queueing accessible files…"
                    kotlin.concurrent.thread(name="asterion-visible-media"){ 
                        val result=com.azrael.pixivdumpsync.VisibleMediaSupport.queue(
                            applicationContext,page,files,
                            intent.getStringExtra(EXTRA_FOLDER))
                        runOnUiThread{
                            if(!isFinishing && !isDestroyed)status.text=
                                "${result.queued} queued · ${result.already} already saved · "+
                                "${result.failed} unavailable/invalid. Provider authorization still applies."
                        }
                    }
                }
            }
        }
    }

    private fun providerDownloadListener() = DownloadListener { url, userAgent, contentDisposition, mimeType, _ ->
        val folder=intent.getStringExtra(EXTRA_FOLDER).orEmpty()
        if(url.startsWith("magnet:?xt=urn:btih:",true) ||
            (url.startsWith("https://",true) && runCatching{
                URI(url).path.endsWith(".torrent",true)
            }.getOrDefault(false))){
            ResourceDownloads.route(this,url,folder.ifBlank{"Files"})
            return@DownloadListener
        }
        runCatching {
            val uri = URI(url)
            require(uri.scheme == "https" && !uri.host.isNullOrBlank()) {
                "An accessible HTTPS original file URL is required"
            }
            val filename = URLUtil.guessFileName(url, contentDisposition, mimeType)
            val route = intent.getStringExtra(EXTRA_FOLDER)
                ?.takeIf { it in setOf("Artwork","Cosplay","Videos","Comics",
                    "Books","Games","Assets","References",
                    "Files","Audio","Adult","Creators") }
            com.azrael.pixivdumpsync.NexusDownloadStaging.enqueue(this,url,route?:"Files",
                safeFileName(filename),webView.url,
                CookieManager.getInstance().getCookie(url)?.takeIf{it.isNotBlank()},
                userAgent ?: HttpClient.USER_AGENT)
        }.onSuccess { id ->
            Toast.makeText(this,if(id!=null)"Original queued for TeraBox" else "This original is already tracked",
                Toast.LENGTH_LONG).show()
        }.onFailure {
            Toast.makeText(this, it.message ?: "Could not queue provider download", Toast.LENGTH_LONG).show()
        }
    }

    private fun safeFileName(value: String): String = value
        .replace(Regex("[\\\\/:*?\"<>|]"), "_")
        .take(160)
        .ifBlank { "download.bin" }

    private fun dp(value: Int): Int = (value * resources.displayMetrics.density).toInt()

    companion object {
        const val EXTRA_URL = "url"
        const val EXTRA_FOLDER = "aloha_section_folder"
    }
}
