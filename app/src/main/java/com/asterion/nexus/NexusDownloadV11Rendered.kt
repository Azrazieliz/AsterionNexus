package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.os.Handler
import android.os.Looper
import android.webkit.CookieManager
import android.webkit.WebResourceRequest
import android.webkit.WebResourceResponse
import android.webkit.WebView
import android.webkit.WebViewClient
import com.asterion.videoflow.NetworkRoute
import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.SiteSession
import com.azrael.pixivdumpsync.RenderedCatalogueEvidence
import org.json.JSONTokener
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.ByteArrayInputStream
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Read-only observation of a positively selected, already connected
 * publisher page. This is not a player automation, verification solver,
 * generic URL proxy, or new acquisition system. Only inert DOM evidence
 * enters the same catalogue adapter. */
internal object NexusDownloadV11Rendered {
    private const val BUDGET=2*1024*1024
    private const val TIMEOUT=40_000L
    private fun active(stop:()->Boolean){
        if(stop()||Thread.currentThread().isInterrupted)throw InterruptedIOException("Publisher observation paused")
    }
    internal fun positiveEvidence(doc:Document):Boolean{
        val candidate=doc.select("a[rel~=bookmark],article a[href],main .card a[href],main .media-item a[href],a[download],a[rel~=original],video[src],video source[src],audio[src],audio source[src],[data-original-url],[data-download-url],[data-file-url]")
            .any{it.closest("nav,header,footer,aside,.related,.recommendations,.preview,.trailer,.advertisement,.ads,[data-ad],.carousel,[hidden]")==null}
        if(candidate)return true
        return doc.select("script[type=application/ld+json]").any{script->
            val content=script.data()
            listOf("itemListElement","contentUrl","associatedMedia","hasPart","numberOfItems").any{field->content.contains("\"$field\"")}
        }
    }
    private fun blockedResponse()=WebResourceResponse("text/plain","UTF-8",403,"Not admitted",emptyMap(),
        ByteArrayInputStream(ByteArray(0)))

    /** Retain structural wrappers for source selectors, actual links and
     * media element parentage, but no scripts (except the existing inert
     * JSON-LD projection), event handlers, forms, or arbitrary DOM values. */
    internal fun projection():String="""
        (function(){
            const esc=v=>String(v||'').replace(/&/g,'&amp;').replace(/</g,'&lt;')
                .replace(/>/g,'&gt;').replace(/"/g,'&quot;');
            const catalogue=${RenderedCatalogueEvidence.projection()};
            if(!catalogue||catalogue.invalid)return '${RenderedCatalogueEvidence.UNREADABLE}';
            const allowed=new Set(['MAIN','ARTICLE','SECTION','DIV','NAV','HEADER','FOOTER','ASIDE','UL','OL','LI','A','LINK','H1','H2','H3','H4','H5',
                'SPAN','P','FIGURE','FIGCAPTION','IMG','VIDEO','AUDIO','SOURCE','TRACK','BUTTON','META','TIME',
                'TABLE','THEAD','TBODY','TR','TH','TD','DL','DT','DD']);
            const keys=['id','class','rel','href','src','type','itemprop','content','name','title','alt','download',
                'aria-label','aria-current','aria-disabled','role','lang','srclang','kind','poster','width','height','itemtype','itemscope','datetime',
                'data-width','data-height','data-bitrate','data-kind','data-role','data-duration','data-bytes',
                'data-sha256','data-original-id','data-original-url','data-download-url','data-file-url',
                'data-relative-path','data-volume-number','data-position','data-work-kind','data-video-count','data-photo-count',
                'data-number-of-items','data-next-url','data-next-page','data-has-more','data-next-cursor','data-load-more',
                'data-infinite-scroll','data-next','data-full-src','data-full','data-highres','data-original','data-orig-file','data-zoom-image',
                'data-torrent-id','data-torrent-url','data-total-torrents','data-chapter-number','data-chapter-list',
                'data-chapter-count','data-total-chapters','data-complete-inventory','data-all-chapters',
                'data-book-format','data-revision','data-updated','data-last-modified'];
            const rejected='script,style,noscript,form,input,textarea,select,iframe,object,embed,[contenteditable]';
            const voids=new Set(['IMG','SOURCE','TRACK','LINK','META']);
            let count=0,length=0,invalid=false;
            const append=s=>{length+=s.length;if(length>$BUDGET)invalid=true;return s;};
            function walk(node,depth){
                if(invalid||depth>80){invalid=true;return '';}
                if(node.nodeType===3){
                    const parent=node.parentElement;
                    if(!parent||!parent.closest('a,button,h1,h2,h3,h4,h5,figcaption,[itemprop=name]'))return '';
                    return append(esc(node.nodeValue||''));
                }
                if(node.nodeType!==1||node.matches(rejected))return '';
                if(++count>25000){invalid=true;return '';}
                const name=node.tagName;
                if(name==='OPTION')return '';
                const keep=allowed.has(name);
                let out='';
                if(keep){
                    const attributes=keys.filter(k=>node.hasAttribute(k)).map(k=>{
                        const raw=node.getAttribute(k)||'';
                        const value=k==='data-next-cursor'?(raw.trim()?'present':''):raw;
                        return ' '+k+'="'+esc(value)+'"';
                    }).join('');
                    out+=append('<'+name.toLowerCase()+attributes+(node.hasAttribute('disabled')?' disabled':'')+
                        (node.hasAttribute('hidden')?' hidden':'')+'>');
                }
                if(!voids.has(name))for(const child of node.childNodes)out+=walk(child,depth+1);
                if(keep&&!voids.has(name))out+=append('</'+name.toLowerCase()+'>');
                return out;
            }
            const html='<html><head><title>'+esc(document.title)+'</title>'+catalogue.extra+
                '</head><body>'+walk(document.body,0)+'</body></html>';
            if(invalid||html.length>$BUDGET)return '${RenderedCatalogueEvidence.TOO_LARGE}';
            return html;
        })()
    """.trimIndent()

    fun page(context:Context,publisher:String,address:String,stop:()->Boolean,ready:(Document)->Boolean={positiveEvidence(it)}):Document?{
        active(stop)
        val app=context.applicationContext
        if(!AdaptiveProviderUrl.samePublisher(publisher,address)||!SiteSession.bound(app,address)||
            SiteSession.explicitlyDisconnected(app,address))return null
        // Ordinary V11 agents operate in the owner process. Never silently
        // open a separate cookie jar or hand an uncancellable Binder request
        // to an unrelated process.
        if(android.os.Build.VERSION.SDK_INT>=28&&android.app.Application.getProcessName()!=app.packageName)
            throw IOException("Connected publisher observation requires the owner browser process")
        check(Looper.myLooper()!=Looper.getMainLooper())
        val route=NetworkRoute.bindSystemAcquisition(app,publisher,address)
        val network=route.systemNetwork()
        val initial=AdaptiveProviderUrl.parse(address)?:throw IOException("Invalid selected publisher page")
        val verifiedHosts=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        fun admit(url:String,mainFrame:Boolean):Boolean{
            val target=AdaptiveProviderUrl.parse(url)?:return false
            if(mainFrame&&!AdaptiveProviderUrl.sameSelection(address,target.toString()))return false
            if(!AdaptiveProviderUrl.sameProvider(publisher,target.toString()))return false
            return runCatching{
                route.checkCurrent();route.requireSameRoute(target.toString())
                if(target.host !in verifiedHosts){
                    val ips=network.getAllByName(target.host)
                    if(ips.isEmpty()||ips.any{!AdaptiveProviderUrl.isPublicAddress(it)})return@runCatching false
                    verifiedHosts.add(target.host)
                }
                true
            }.getOrDefault(false)
        }
        require(admit(initial.toString(),true)){"Selected publisher origin is not available on the configured network"}
        val result=AtomicReference<String?>()
        val snapshot=AtomicReference<String?>()
        val failure=AtomicReference<String?>()
        val view=AtomicReference<WebView?>()
        val done=CountDownLatch(1)
        val main=Handler(Looper.getMainLooper())
        fun fail(reason:String){failure.compareAndSet(null,reason);done.countDown()}
        main.post{
            if(done.count==0L)return@post
            try{
                val browser=WebView(app);view.set(browser)
                browser.settings.javaScriptEnabled=true
                browser.settings.domStorageEnabled=true
                browser.settings.mediaPlaybackRequiresUserGesture=true
                browser.settings.allowFileAccess=false
                browser.settings.allowContentAccess=false
                browser.settings.loadsImagesAutomatically=false
                browser.settings.setSupportMultipleWindows(false)
                CookieManager.getInstance().setAcceptThirdPartyCookies(browser,false)
                browser.webViewClient=object:WebViewClient(){
                    var scheduled=false
                    fun observe(v:WebView){
                        if(done.count==0L)return
                        if(!AdaptiveProviderUrl.sameSelection(address,v.url)){fail("Publisher changed the selected page");return}
                        v.evaluateJavascript(projection()){raw->
                            if(done.count==0L)return@evaluateJavascript
                            if(!AdaptiveProviderUrl.sameSelection(address,v.url)){fail("Publisher changed the selected page");return@evaluateJavascript}
                            val text=runCatching{JSONTokener(raw).nextValue() as? String}.getOrNull()
                            if(text==RenderedCatalogueEvidence.TOO_LARGE||text==RenderedCatalogueEvidence.UNREADABLE){
                                fail("Publisher rendered metadata exceeded observation resources or is ambiguous");return@evaluateJavascript
                            }
                            if(text!=null&&text.length<=BUDGET)snapshot.set(text)
                            main.postDelayed({observe(v)},650L)
                        }
                    }
                    override fun onPageFinished(v:WebView,url:String){
                        if(!AdaptiveProviderUrl.sameSelection(address,url)){fail("Publisher redirected to another page");return}
                        if(!scheduled){scheduled=true;main.postDelayed({observe(v)},700L)}
                    }
                    override fun onPageStarted(v:WebView,url:String?,favicon:Bitmap?){
                        if(url!=null&&!AdaptiveProviderUrl.sameSelection(address,url))fail("Publisher redirected to another page")
                    }
                    override fun shouldOverrideUrlLoading(v:WebView,request:WebResourceRequest):Boolean{
                        // No background navigation to a different item or
                        // cross-origin subframe. The next exact publisher
                        // page is independently selected by catalogue logic.
                        val allowed=request.isForMainFrame&&AdaptiveProviderUrl.sameSelection(address,request.url.toString())
                        if(!allowed&&request.isForMainFrame)fail("Publisher requested a different page")
                        return !allowed
                    }
                    override fun shouldInterceptRequest(v:WebView,request:WebResourceRequest):WebResourceResponse?{
                        if(done.count==0L||request.method!="GET"||!admit(request.url.toString(),request.isForMainFrame))
                            return blockedResponse()
                        // Catalogue observation never needs media payloads.
                        val path=request.url.path.orEmpty().lowercase(java.util.Locale.ROOT)
                        val accept=request.requestHeaders.entries.firstOrNull{it.key.equals("Accept",true)}?.value.orEmpty()
                        if(!request.isForMainFrame&&(request.requestHeaders.keys.any{it.equals("Range",true)}||
                            accept.startsWith("video/")||accept.startsWith("audio/")||
                            path.substringAfterLast('.', "") in setOf("mp4","m4a","mp3","webm","mkv","m4s","ts","flac","wav","mpd","m3u8")))
                            return blockedResponse()
                        return null
                    }
                    override fun onReceivedHttpError(v:WebView,request:WebResourceRequest,response:WebResourceResponse){
                        if(request.isForMainFrame)fail("Publisher browser HTTP "+response.statusCode)
                    }
                    override fun onReceivedError(v:WebView,request:WebResourceRequest,error:android.webkit.WebResourceError){
                        if(request.isForMainFrame)fail("Publisher browser network error "+error.errorCode)
                    }
                    override fun onRenderProcessGone(v:WebView,detail:android.webkit.RenderProcessGoneDetail):Boolean{
                        fail("Publisher browser renderer exited")
                        if(view.compareAndSet(v,null))v.destroy()
                        return true
                    }
                }
                browser.loadUrl(address)
            }catch(e:Throwable){fail("Publisher browser initialization failed: "+e.javaClass.simpleName)}
        }
        try{
            val end=android.os.SystemClock.elapsedRealtime()+TIMEOUT
            var previous:String?=null
            var matched=0
            var firstMatch=0L
            while(done.count>0L){
                active(stop)
                if(android.os.SystemClock.elapsedRealtime()>=end)throw IOException("Publisher rendered catalogue did not expose a stable selected page")
                done.await(250,TimeUnit.MILLISECONDS)
                val text=snapshot.getAndSet(null)?:continue
                val doc=Jsoup.parse(text,address)
                if(com.asterion.videoflow.WebDiscovery.accessChallenge(doc))
                    throw IOException("Publisher browser requires verification; reconnect only through its authorized interface")
                // Parsing and custom selector evaluation stay off the UI
                // thread. Navigation/login shells never qualify as a
                // publisher catalogue merely because they contain links.
                if(!ready(doc)){previous=null;matched=0;continue}
                if(previous==text){matched++}else{previous=text;matched=1;firstMatch=android.os.SystemClock.elapsedRealtime()}
                if(matched>=2&&android.os.SystemClock.elapsedRealtime()-firstMatch>=650L){
                    result.set(text);done.countDown()
                }
            }
            active(stop);route.checkCurrent()
            if(!SiteSession.bound(app,address)||SiteSession.explicitlyDisconnected(app,address))
                throw IOException("Publisher session was disconnected during catalogue observation")
            return result.get()?.let{Jsoup.parse(it,address)}?:throw IOException(failure.get()?:"Publisher browser returned no observed catalogue")
        }finally{
            done.countDown()
            main.post{runCatching{view.getAndSet(null)?.apply{stopLoading();destroy()}}}
        }
    }
}
