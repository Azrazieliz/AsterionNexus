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
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature
import com.asterion.videoflow.NetworkRoute
import com.azrael.galleryflow.AdaptiveCatalogueResources
import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.SiteSession
import com.azrael.pixivdumpsync.RenderedCatalogueEvidence
import org.json.JSONTokener
import org.json.JSONObject
import org.jsoup.Jsoup
import org.jsoup.nodes.Document
import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference

/** Read-only observation of a positively selected publisher page, with an
 * isolated anonymous browser profile unless the owner explicitly connected
 * the publisher account. This is not a player automation, verification solver,
 * generic URL proxy, or new acquisition system. Only inert DOM evidence
 * enters the same catalogue adapter. */
internal object NexusDownloadV11Rendered {
    private const val CHUNK_CHARS=32*1024
    private val observed=java.util.WeakHashMap<Document,Boolean>()
    private val observedWritten=java.util.WeakHashMap<Document,Boolean>()
    internal fun liveEvidence(doc:Document)=synchronized(observed){observed.containsKey(doc)}
    internal fun liveWrittenEvidence(doc:Document)=synchronized(observedWritten){observedWritten.containsKey(doc)}
    internal fun liveWrittenPages(doc:Document)=synchronized(observedWritten){observedWritten[doc]==true}
    private const val TIMEOUT=40_000L
    data class Viewport(val top:Long,val extent:Long,val height:Long,val root:String="document",
                        val more:Boolean=false,val explicitMore:Boolean=false,val end:Boolean=false)
    private const val SCROLL_EXCLUDED="aside,.related,.recommended,.recommendations,.preview,.trailer,.ads,.advertisement,[data-ad],.carousel,.slider,[hidden]"
    private fun selectedScrollMarker(element:org.jsoup.nodes.Element):Boolean=element.closest(SCROLL_EXCLUDED)==null&&
        (element.closest("main,[role=main],.pagination,.pager,[data-pagination]")!=null||element.hasAttr("data-infinite-scroll"))
    internal fun explicitMore(doc:Document):Boolean=doc.select("[data-has-more],[data-next-cursor]").any{e->
        selectedScrollMarker(e)&&(e.attr("data-has-more").lowercase() in setOf("true","1")||e.attr("data-next-cursor").isNotBlank())
    }
    internal fun scrollRequested(doc:Document):Boolean=!scrollEnd(doc)&&(explicitMore(doc)||doc.select("[data-infinite-scroll]").any{e->
        selectedScrollMarker(e)&&e.attr("data-infinite-scroll").lowercase() !in setOf("false","0")
    })
    internal fun scrollEnd(doc:Document):Boolean=!explicitMore(doc)&&doc.select("[data-has-more]").any{e->
        e.closest(SCROLL_EXCLUDED)==null&&e.attr("data-has-more").lowercase() in setOf("false","0")&&
            (e.`is`("main,[role=main],.pagination,.pager,[data-pagination],[data-infinite-scroll]")||e.closest(".pagination,.pager,[data-pagination]")!=null)
    }
    /** Only a unique physically scrollable ancestor of positive catalogue
     * continuation markers is eligible. A normal document remains the
     * fallback, but sibling/multiple roots, hidden panels, recommended
     * shelves and unrelated carousels are never selected by heuristic.
     * The identity is purely structural and is recomputed before movement;
     * no saved selector, click, synthetic event or private API is used. */
    internal fun scrollSelection():String="""
        (function(){
            const doc=document.scrollingElement;if(!doc||!document.body)return null;
            const excluded='header,nav,footer,aside,.related,.recommended,.recommendations,.preview,.trailer,.ads,.advertisement,[data-ad],.carousel,.slider,[hidden],[aria-hidden=true],[inert],iframe';
            const available=e=>{
                if(!e||e.closest(excluded)||!e.getClientRects().length)return false;
                const c=getComputedStyle(e);
                return c.display!=='none'&&c.visibility!=='hidden'&&c.visibility!=='collapse';
            };
            const usable=e=>{
                if(!available(e))return false;
                const r=e.getBoundingClientRect();return r.width>0&&r.height>0;
            };
            const hasRows=e=>{
                for(const n of e.querySelectorAll('a[href],a[download],[data-original-url],[data-download-url],[data-file-url],video[src],audio[src],video source[src],audio source[src]')){
                    if((usable(n)||n.tagName==='SOURCE'&&usable(n.parentElement))&&(n.hasAttribute('data-original-url')||n.hasAttribute('data-download-url')||n.hasAttribute('data-file-url')||
                        (n.tagName==='A'&&/^https:\/\//i.test(n.href)&&!String(n.getAttribute('href')||'').startsWith('#'))||
                        ['VIDEO','AUDIO','SOURCE'].includes(n.tagName)&&n.hasAttribute('src')))return true;
                }
                return false;
            };
            const scrollable=e=>{
                if(!usable(e)||e.clientHeight<=0||e.scrollHeight<=e.clientHeight)return false;
                const c=getComputedStyle(e),r=e.getBoundingClientRect();
                return ['auto','scroll','overlay'].includes(c.overflowY)&&r.bottom>0&&r.top<window.innerHeight&&
                    r.right>0&&r.left<window.innerWidth;
            };
            let selected=null,explicitMore=false,endMarker=false,infinite=false;
            for(const marker of document.querySelectorAll('[data-has-more],[data-next-cursor],[data-infinite-scroll]')){
                if(!available(marker)||!(marker.closest('main,[role=main],.pagination,.pager,[data-pagination]')||
                    marker.hasAttribute('data-infinite-scroll')))continue;
                let owner=doc;
                for(let e=marker;e&&e!==doc&&e!==document.body;e=e.parentElement){
                    if(!scrollable(e))continue;
                    // A scrollable loading/status widget is not a catalogue.
                    // Do not guess an alternate owner when its own rows are
                    // absent; this scope cannot yet be safely advanced.
                    if(e!==selected&&!hasRows(e))return null;
                    owner=e;break;
                }
                if(selected!==null&&selected!==owner)return null;
                selected=owner;
                const hasMore=(marker.getAttribute('data-has-more')||'').toLowerCase();
                explicitMore=explicitMore||['true','1'].includes(hasMore)||(marker.getAttribute('data-next-cursor')||'').trim()!=='';
                endMarker=endMarker||['false','0'].includes(hasMore)&&
                    !!(marker.matches('main,[role=main],.pagination,.pager,[data-pagination],[data-infinite-scroll]')||marker.closest('.pagination,.pager,[data-pagination]'));
                infinite=infinite||marker.hasAttribute('data-infinite-scroll')&&
                    !['false','0'].includes((marker.getAttribute('data-infinite-scroll')||'').toLowerCase());
            }
            selected=selected||doc;
            let key='document';
            if(selected!==doc){
                const path=[];
                for(let node=selected;node&&node!==document.body;node=node.parentElement){
                    const parent=node.parentElement;if(!parent)return null;
                    const index=Array.prototype.indexOf.call(parent.children,node);if(index<0)return null;
                    path.push(node.tagName+':'+index);
                }
                key='nested:'+path.reverse().join('/');
            }
            const end=!explicitMore&&endMarker;
            const more=!end&&(explicitMore||infinite);
            return {element:selected,root:key,top:Math.max(0,Math.floor(selected.scrollTop)),
                extent:Math.floor(selected.scrollHeight),height:Math.floor(selected.clientHeight),more:more,explicitMore:explicitMore,end:end};
        })()
    """.trimIndent()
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
    internal fun projection(maximum:Long=AdaptiveCatalogueResources.projectionCharacters(),written:Boolean=false,memberScroll:Boolean=false):String="""
        (function(){
            const esc=v=>String(v||'').replace(/&/g,'&amp;').replace(/</g,'&lt;')
                .replace(/>/g,'&gt;').replace(/"/g,'&quot;');
            const written=$written,memberScroll=$memberScroll;
            const memberPhysical=memberScroll?${scrollSelection()}:null;
            if(memberScroll&&!memberPhysical)return '${RenderedCatalogueEvidence.UNREADABLE}';
            let memberRoot=memberPhysical&&memberPhysical.element;
            if(memberScroll&&memberPhysical.root==='document'){
                // A document can contain several unrelated lazy panels.
                // Keep one actual selected logical work scope only.
                const marks=[...document.querySelectorAll('[data-has-more],[data-next-cursor],[data-infinite-scroll]')].filter(e=>
                    !e.closest('header,nav,footer,aside,.related,.recommended,.recommendations,.preview,.trailer,.ads,.advertisement,[data-ad],.carousel,.slider,[hidden],[aria-hidden=true],[inert],iframe')&&
                    e.getClientRects().length&&getComputedStyle(e).visibility!=='hidden');
                const roots=[...new Set(marks.map(e=>e.closest('main,[role=main],article')||
                    (e===document.body||e===document.scrollingElement?document.body:null)))];
                if(roots.length!==1||!roots[0])return '${RenderedCatalogueEvidence.UNREADABLE}';
                memberRoot=roots[0];
            }
            const readerSelector=${JSONObject.quote(NexusDownloadV11WrittenChapter.READER_SELECTOR)};
            const catalogue=${RenderedCatalogueEvidence.projection(maximum,written)};
            if(!catalogue||catalogue.invalid)return '${RenderedCatalogueEvidence.UNREADABLE}';
            const allowed=new Set(['MAIN','ARTICLE','SECTION','DIV','NAV','HEADER','FOOTER','ASIDE','UL','OL','LI','A','LINK','H1','H2','H3','H4','H5',
                'SPAN','P','FIGURE','FIGCAPTION','IMG','VIDEO','AUDIO','SOURCE','TRACK','BUTTON','META','TIME',
                'TABLE','THEAD','TBODY','TR','TH','TD','DL','DT','DD']);
            const keys=['id','class','rel','href','src','type','itemprop','content','name','title','alt','download',
                 'aria-label','aria-current','aria-disabled','role','lang','hreflang','srclang','kind','poster','width','height','itemtype','itemscope','datetime','http-equiv','data-href','data-url',
                'data-width','data-height','data-bitrate','data-kind','data-role','data-duration','data-bytes',
                'data-sha256','data-original-id','data-original-url','data-download-url','data-file-url',
                'data-relative-path','data-required-relative-path','data-resource-identity','data-version','data-volume-number','data-position','data-work-kind','data-video-count','data-photo-count',
                'data-number-of-items','data-next-url','data-next-page','data-has-more','data-next-cursor','data-load-more',
                'data-infinite-scroll','data-next','data-full-src','data-full','data-highres','data-original','data-orig-file','data-zoom-image',
                'data-torrent-id','data-torrent-url','data-total-torrents','data-chapter-number','data-chapter-list',
                'data-chapter-count','data-total-chapters','data-complete-inventory','data-all-chapters',
                'data-book-format','data-revision','data-updated','data-last-modified'];
            if(written){
                for(const name of ['H6','BR','HR','EM','STRONG','B','I','U','S','SUP','SUB','RUBY','RT','RP','PRE','CODE','BLOCKQUOTE','PICTURE'])allowed.add(name);
                keys.push('xml:lang','dir','colspan','rowspan','start','value','data-src',
                    'data-complete-chapter','data-chapter-complete','data-all-pages','data-page-count',
                    'data-chapter-page-count','data-loaded-page-count','data-image-count','data-illustration-count','aria-busy',
                    'data-loading','data-hydration-pending','data-reader-state','data-chapter-page-number','data-page-number',
                    'data-current-page','data-total-pages','data-complete-page','data-page-complete','data-chapter-url',
                    'data-canonical-chapter','data-reader-chapter-url','data-chapter-id','data-chapter-revision','data-chapter-next-page');
            }
            const rejected='script,style,noscript,form,input,textarea,select,iframe,object,embed,[contenteditable]';
            const unsupported=new Set(['AUDIO','VIDEO','OBJECT','EMBED','CANVAS','SVG','IFRAME','MATH']);
            const voids=new Set(['IMG','SOURCE','TRACK','LINK','META','BR','HR']);
            const hidden=e=>{
                if(e.closest('[hidden],[aria-hidden=true],[inert]'))return true;
                const style=getComputedStyle(e);
                return style.display==='none'||style.visibility==='hidden'||style.visibility==='collapse';
            };
            const visibleReader=e=>e.matches(readerSelector)&&!hidden(e)&&e.getClientRects().length>0&&
                e.getBoundingClientRect().width>0&&e.getBoundingClientRect().height>0;
            const parts=[];
            let length=0,invalid=false;
            const append=s=>{if(!s)return;length+=s.length;if(length>$maximum){invalid=true;return;}parts.push(s);};
            append('<html><head><title>'+esc(document.title)+'</title>'+catalogue.extra+'</head><body>');
            // Iterative exact document order with only a path stack, not
            // recursive concatenation or an arbitrary node/depth count.
            const stack=[];
            let node=document.body;
            while(node&&!invalid){
                let descend=false,closing='';
                if(node.nodeType===3){
                    const parent=node.parentElement;
                    if(parent&&(parent.closest('a,button,h1,h2,h3,h4,h5,figcaption,[itemprop=name]')||
                        written&&parent.closest(readerSelector)))append(esc(node.nodeValue||''));
                }else if(node.nodeType===1){
                    const name=node.tagName.toUpperCase(),inReader=written&&node.closest(readerSelector);
                    const memberScopeRoot=memberScroll&&node===memberRoot;
                    if(inReader&&unsupported.has(name)){
                        // Keep only an inert witness that this source has
                        // unsupported embedded content. Never acquire it
                        // here or silently flatten it into text.
                        append('<'+name.toLowerCase()+' data-nexus-reader-unsupported="1"></'+name.toLowerCase()+'>');
                    }else if(!node.matches(rejected)&&name!=='OPTION'&&
                        (!memberScroll||node.contains(memberRoot)||memberRoot.contains(node)&&!hidden(node))){
                        const concealed=inReader&&hidden(node);
                        const readerRoot=written&&node.matches(readerSelector);
                        const keep=allowed.has(name)||concealed||readerRoot||memberScopeRoot;
                        const outputName=allowed.has(name)?name.toLowerCase():(readerRoot||memberScopeRoot)?'div':'span';
                        if(keep){
                            const attributes=keys.filter(k=>node.hasAttribute(k)).map(k=>{
                                const raw=node.getAttribute(k)||'';
                                const value=k==='data-next-cursor'?(raw.trim()?'present':''):raw;
                                return ' '+k+'="'+esc(value)+'"';
                            }).join('');
                            const observed=written&&visibleReader(node)?' data-nexus-reader-visible="1"':'';
                            const hiddenProof=concealed?' data-nexus-reader-hidden="1"':'';
                            const memberProof=memberScopeRoot?' data-nexus-member-scroll-root="'+esc(memberPhysical.root)+'"':'';
                            append('<'+outputName+attributes+observed+hiddenProof+memberProof+(node.hasAttribute('disabled')?' disabled':'')+
                                (node.hasAttribute('hidden')?' hidden':'')+'>');
                        }
                        if(!voids.has(name)){
                            if(keep)closing='</'+outputName+'>';
                            descend=node.firstChild!=null;
                        }
                    }
                }
                if(descend){stack.push({next:node===document.body?null:node.nextSibling,closing});node=node.firstChild;continue;}
                append(closing);
                let next=node===document.body?null:node.nextSibling;
                while(!next&&stack.length&&!invalid){const parent=stack.pop();append(parent.closing);next=parent.next;}
                node=next;
            }
            append('</body></html>');
            if(invalid)return '${RenderedCatalogueEvidence.TOO_LARGE}';
            return parts.join('');
        })()
    """.trimIndent()

    fun page(context:Context,publisher:String,address:String,stop:()->Boolean,ready:(Document)->Boolean={positiveEvidence(it)}):Document?=
        observePage(context,publisher,address,stop,ready,null)
    fun scrollPage(context:Context,publisher:String,address:String,stop:()->Boolean,ready:(Document)->Boolean,
                   observeViewport:(Document,Viewport?)->Boolean):Document?=
        observePage(context,publisher,address,stop,ready,observeViewport)
    internal fun memberScrollPage(context:Context,publisher:String,address:String,stop:()->Boolean,ready:(Document)->Boolean,
                                  observeViewport:(Document,Viewport?)->Boolean):Document?=
        observePage(context,publisher,address,stop,ready,observeViewport,memberScroll=true)
    /** Acquire actual inert reader prose only through the already bound
     * browser's exact selected page. The caller must establish positive
     * completeness from the scoped publisher declarations; stable DOM
     * observation alone is not such a claim. */
    internal fun writtenChapter(context:Context,publisher:String,address:String,stop:()->Boolean,allowPage:Boolean=false,ready:(Document)->Boolean):Document?=
        observePage(context,publisher,address,stop,ready,null,written=true,writtenPages=allowPage)
    /** Only the explicit Blob receiver consumes this exact live browser.
     * Its bounded evaluator is not exposed as a general automation tool. */
    internal fun explicitBlob(context:Context,publisher:String,spec:NexusDownloadV11BrowserBlob.Spec,part:File,stop:()->Boolean){
        val result=observePage(context,publisher,spec.page,stop,{doc->NexusDownloadV11BrowserBlob.observe(doc).count{it.spec==spec}==1},null){
            doc,evaluate,live->NexusDownloadV11BrowserBlob.consumeLive(spec,doc,part,stop,evaluate,live)
        }
        if(result==null)throw IOException("Selected browser attachment has no usable authorized browser context")
    }
    private fun observePage(context:Context,publisher:String,address:String,stop:()->Boolean,ready:(Document)->Boolean,
                            observeViewport:((Document,Viewport?)->Boolean)?,
                            written:Boolean=false,
                            writtenPages:Boolean=false,
                            memberScroll:Boolean=false,
                            consumeBlob:((Document,(String)->Any?,()->Unit)->Unit)?=null):Document?{
        active(stop)
        val app=context.applicationContext
        if(!AdaptiveProviderUrl.samePublisher(publisher,address)||SiteSession.explicitlyDisconnected(app,address))return null
        val connected=SiteSession.bound(app,address)
        // The default WebView profile holds owner-connected accounts. Never
        // open a public discovery page in that profile merely because a
        // site requires JavaScript. Reuse one non-owner browsing profile
        // for anonymous publisher state, not one persistent profile per page.
        val isolated=WebViewFeature.isFeatureSupported(WebViewFeature.MULTI_PROFILE)
        // Unsupported renderer protections defer this optional observation;
        // the static bound acquisition path remains available.
        if(!WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT))return null
        if(!connected&&(!isolated||!SiteSession.mayUseAnonymousDirect(app,address)))return null
        fun sessionCurrent()=if(connected)SiteSession.bound(app,address)&&!SiteSession.explicitlyDisconnected(app,address)
            else SiteSession.mayUseAnonymousDirect(app,address)
        // Ordinary V11 agents operate in the owner process. Never silently
        // open a separate cookie jar or hand an uncancellable Binder request
        // to an unrelated process.
        if(android.os.Build.VERSION.SDK_INT>=28&&android.app.Application.getProcessName()!=app.packageName)
            throw IOException("Connected publisher observation requires the owner browser process")
        check(Looper.myLooper()!=Looper.getMainLooper())
        val route=NetworkRoute.bindSystemAcquisition(app,publisher,address)
        val initial=AdaptiveProviderUrl.parse(address)?:throw IOException("Invalid selected publisher page")
        val verifiedHosts=java.util.concurrent.ConcurrentHashMap.newKeySet<String>()
        fun admit(url:String,mainFrame:Boolean):Boolean{
            val target=AdaptiveProviderUrl.parse(url)?:return false
            if(mainFrame&&!AdaptiveProviderUrl.sameSelection(address,target.toString()))return false
            if(!AdaptiveProviderUrl.sameProvider(publisher,target.toString()))return false
            return runCatching{
                route.checkCurrent();route.requireSameRoute(target.toString())
                if(!sessionCurrent())return@runCatching false
                if(target.host !in verifiedHosts){
                    route.resolvePublicHost(target.host)
                    verifiedHosts.add(target.host)
                }
                true
            }.getOrDefault(false)
        }
        require(admit(initial.toString(),true)){"Selected publisher origin is not available on the configured network"}
        val loaded=CountDownLatch(1)
        val failure=AtomicReference<String?>()
        val view=AtomicReference<WebView?>()
        val responses=java.util.concurrent.ConcurrentHashMap.newKeySet<okhttp3.Response>()
        val done=CountDownLatch(1)
        val main=Handler(Looper.getMainLooper())
        fun fail(reason:String){failure.compareAndSet(null,reason);done.countDown()}
        main.post{
            if(done.count==0L)return@post
            try{
                NexusDownloadWorkerTraffic.install()
                val browser=WebView(app);view.set(browser)
                if(!connected){
                    // Must precede even settings and WebViewClient assignment.
                    WebViewCompat.setProfile(browser,"nexus-download-public")
                    NexusDownloadWorkerTraffic.blockIsolated(WebViewCompat.getProfile(browser).serviceWorkerController)
                }
                // The WebView must never perform its own network loads.
                // All admitted HTTP resources are served by the bound
                // Network client in shouldInterceptRequest.
                browser.settings.blockNetworkLoads=true
                WebViewCompat.addDocumentStartJavaScript(browser,"""
                    (() => {
                        for(const key of ['WebSocket','RTCPeerConnection','webkitRTCPeerConnection','EventSource','Worker','SharedWorker']) {
                            try { Object.defineProperty(globalThis,key,{value:undefined,writable:false,configurable:false}); } catch (_) {}
                        }
                        try { Object.defineProperty(Navigator.prototype,'sendBeacon',{value:()=>false,writable:false,configurable:false}); } catch (_) {}
                        try { Object.defineProperty(Navigator.prototype,'serviceWorker',{value:undefined,writable:false,configurable:false}); } catch (_) {}
                    })();
                """.trimIndent(),setOf("*"))
                browser.settings.javaScriptEnabled=true
                browser.settings.domStorageEnabled=true
                browser.settings.mediaPlaybackRequiresUserGesture=true
                browser.settings.allowFileAccess=false
                browser.settings.allowContentAccess=false
                browser.settings.loadsImagesAutomatically=false
                browser.settings.setSupportMultipleWindows(false)
                if(observeViewport!=null||written){
                    // A detached read-only WebView still needs an actual
                    // measured viewport. Use the handset's current display
                    // geometry, never a fabricated infinite-height page.
                    val metrics=app.resources.displayMetrics
                    if(metrics.widthPixels>0&&metrics.heightPixels>0){
                        browser.measure(android.view.View.MeasureSpec.makeMeasureSpec(metrics.widthPixels,android.view.View.MeasureSpec.EXACTLY),
                            android.view.View.MeasureSpec.makeMeasureSpec(metrics.heightPixels,android.view.View.MeasureSpec.EXACTLY))
                        browser.layout(0,0,metrics.widthPixels,metrics.heightPixels)
                    }
                }
                val cookies=if(connected)CookieManager.getInstance() else WebViewCompat.getProfile(browser).cookieManager
                cookies.setAcceptThirdPartyCookies(browser,false)
                browser.webViewClient=object:WebViewClient(){
                    override fun onPageFinished(v:WebView,url:String){
                        if(!AdaptiveProviderUrl.sameSelection(address,url)){fail("Publisher redirected to another page");return}
                        loaded.countDown()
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
                        // Never return null for an admitted HTTP resource:
                        // null delegates the actual request to the renderer
                        // and can race a default VPN transition.
                        return try{
                            var target=request.url.toString()
                            var hops=0
                            while(true){
                                if(done.count==0L||!admit(target,request.isForMainFrame))return blockedResponse()
                                val headers=linkedMapOf<String,String>()
                                val allowed=setOf("accept","accept-language","user-agent","referer","origin","x-requested-with",
                                    "sec-fetch-site","sec-fetch-mode","sec-fetch-dest")
                                for((name,value) in request.requestHeaders){
                                    if(name.lowercase(java.util.Locale.ROOT) in allowed)headers[name]=value
                                    else if(connected&&name.equals("Authorization",true)&&
                                        NetworkRoute.exactMetadataOrigin(java.net.URI(address),java.net.URI(target)))headers[name]=value
                                }
                                // CookieManager is either the explicitly
                                // connected profile or its separate anonymous
                                // profile. Never use ambient HTTP cookies.
                                cookies.getCookie(target)?.takeIf{it.isNotBlank()}?.let{headers["Cookie"]=it}
                                val response=route.renderedResource(target,headers)
                                if(done.count==0L){response.close();return blockedResponse()}
                                response.headers.values("Set-Cookie").forEach{cookies.setCookie(target,it)}
                                if(response.code in 300..399){
                                    val redirected=response.header("Location")?.let{java.net.URI(target).resolve(it).toString()}
                                    response.close()
                                    // A network redirect is independently
                                    // admitted before following and cannot
                                    // carry a credential to an unrelated site.
                                    if(redirected==null||++hops>12||!admit(redirected,request.isForMainFrame))return blockedResponse()
                                    target=redirected;continue
                                }
                                val body=response.body
                                if(body==null){response.close();return blockedResponse()}
                                responses.add(response)
                                if(done.count==0L){responses.remove(response);response.close();return blockedResponse()}
                                val type=body.contentType()
                                val MIME=type?.let{it.type+"/"+it.subtype}?:"application/octet-stream"
                                val encoding=type?.charset()?.name()
                                val responseHeaders=linkedMapOf<String,String>()
                                for(name in response.headers.names()){
                                    if(name.lowercase(java.util.Locale.ROOT) !in setOf("set-cookie","content-length","content-encoding","transfer-encoding","connection"))
                                        responseHeaders[name]=response.headers.values(name).joinToString(", ")
                                }
                                val content=object:java.io.FilterInputStream(body.byteStream()){
                                    private fun live(){
                                        if(done.count==0L)throw IOException("Publisher observation ended")
                                        route.checkCurrent()
                                        if(!sessionCurrent())throw IOException("Publisher session changed")
                                    }
                                    override fun read():Int{live();return super.read()}
                                    override fun read(bytes:ByteArray,off:Int,len:Int):Int{live();return super.read(bytes,off,len)}
                                    override fun close(){responses.remove(response);response.close()}
                                }
                                return WebResourceResponse(MIME,encoding,response.code,response.message.ifBlank{"Response"},responseHeaders,content)
                            }
                            @Suppress("UNREACHABLE_CODE") blockedResponse()
                        }catch(e:Exception){
                            if(request.isForMainFrame)fail("Bound publisher resource unavailable")
                            blockedResponse()
                        }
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
        fun requireLive(){
            active(stop)
            if(done.count==0L)throw IOException(failure.get()?:"Publisher observation ended")
            route.checkCurrent()
            if(!sessionCurrent())throw IOException("Publisher session changed during observation")
        }
        fun evaluate(script:String):Any?{
            requireLive()
            val response=AtomicReference<String?>();val completed=CountDownLatch(1)
            main.post{
                if(done.count==0L){completed.countDown();return@post}
                val browser=view.get()
                if(browser==null||!AdaptiveProviderUrl.sameSelection(address,browser.url)){
                    fail("Publisher changed the selected page");completed.countDown();return@post
                }
                try{browser.evaluateJavascript(script){raw->
                    if(!AdaptiveProviderUrl.sameSelection(address,browser.url))fail("Publisher changed the selected page")
                    response.set(raw);completed.countDown()
                }}catch(_:Exception){fail("Publisher metadata projection failed");completed.countDown()}
            }
            val deadline=android.os.SystemClock.elapsedRealtime()+TIMEOUT
            while(!completed.await(250,TimeUnit.MILLISECONDS)){
                requireLive()
                if(android.os.SystemClock.elapsedRealtime()>=deadline)throw IOException("Publisher observation stopped responding")
            }
            requireLive()
            return response.get()?.let{JSONTokener(it).nextValue()}
        }
        val slot=JSONObject.quote("__nexus_catalogue_"+java.util.UUID.randomUUID().toString().replace("-",""))
        try{
            val loadingDeadline=android.os.SystemClock.elapsedRealtime()+TIMEOUT
            while(!loaded.await(250,TimeUnit.MILLISECONDS)){
                requireLive()
                if(android.os.SystemClock.elapsedRealtime()>=loadingDeadline)throw IOException("Publisher rendered catalogue did not load")
            }
            var previousDigest:String?=null
            var previous:Document?=null
            var stableDeadline=android.os.SystemClock.elapsedRealtime()+TIMEOUT
            while(true){
                requireLive()
                val maximum=AdaptiveCatalogueResources.projectionCharacters()
                if(maximum<=0L)throw IOException("Publisher metadata requires available memory")
                // Store one immutable inert snapshot in the renderer; only
                // small bounded IPC chunks cross WebView's Binder bridge.
                // The worker writes those exact UTF-16 ranges to a private
                // streamed UTF-8 file and independently parses complete EOF.
                val captured=evaluate("""(function(){const value=${projection(maximum,written,memberScroll)};
                    if(value==='${RenderedCatalogueEvidence.TOO_LARGE}'||value==='${RenderedCatalogueEvidence.UNREADABLE}')return value;
                    if(typeof value!=='string')return '${RenderedCatalogueEvidence.UNREADABLE}';
                    Object.defineProperty(window,$slot,{value:value,writable:false,enumerable:false,configurable:true});return value.length;})()""")
                if(captured==RenderedCatalogueEvidence.TOO_LARGE||captured==RenderedCatalogueEvidence.UNREADABLE)
                    throw IOException("Publisher rendered metadata needs more resources or is ambiguous")
                val length=(captured as? Number)?.toLong()?.takeIf{it>0L&&it<=maximum}
                    ?:throw IOException("Publisher rendered snapshot has no exact extent")
                val stage=File.createTempFile("publisher-rendered-",".html",app.cacheDir)
                try{
                    val digest=java.security.MessageDigest.getInstance("SHA-256")
                    var at=0L;var tags=0L
                    java.security.DigestOutputStream(stage.outputStream().buffered(),digest).writer(Charsets.UTF_8).use{out->
                        while(at<length){
                            requireLive()
                            val part=evaluate("""(function(){const text=window[$slot];if(typeof text!=='string'||text.length!==$length)return null;
                                let end=Math.min(text.length,$at+$CHUNK_CHARS);
                                if(end<text.length&&text.charCodeAt(end-1)>=0xd800&&text.charCodeAt(end-1)<=0xdbff)end--;
                                return text.slice($at,end);})()""") as? String?:throw IOException("Publisher rendered snapshot changed")
                            if(part.isEmpty()||part.length>CHUNK_CHARS||at+part.length>length)throw IOException("Publisher rendered snapshot has incomplete extent")
                            at+=part.length;tags+=part.count{it=='<'}.toLong()
                            AdaptiveCatalogueResources.check(Math.multiplyExact(at,2L),tags)
                            if(part.length.toLong()*4>stage.parentFile!!.usableSpace)throw IOException("Not enough temporary storage for publisher metadata")
                            out.write(part)
                        }
                    }
                    if(at!=length||stage.length()<=0L)throw IOException("Publisher rendered snapshot incomplete")
                    // Release renderer memory before the next observation.
                    evaluate("delete window[$slot]")
                    val seal=digest.digest().joinToString(""){"%02x".format(it)}
                    if(previousDigest==seal&&previous!=null){
                        requireLive();route.checkCurrent()
                        if(!sessionCurrent())
                            throw IOException("Publisher session changed during catalogue observation")
                        if(consumeBlob!=null){
                            fun bound(){
                                requireLive();route.checkCurrent();route.requireSameRoute(address)
                                if(!sessionCurrent())
                                    throw IOException("Selected publisher session changed during original transfer")
                            }
                            consumeBlob(checkNotNull(previous),::evaluate,::bound)
                            bound();return previous
                        }
                        if(observeViewport==null)return previous
                        val rawViewport=evaluate("""(function(){const s=${scrollSelection()};if(!s)return null;
                            return {root:s.root,top:s.top,extent:s.extent,height:s.height,more:s.more,explicitMore:s.explicitMore,end:s.end};})()""") as? JSONObject
                        val viewport=rawViewport?.let{v->Viewport(v.optLong("top",-1),v.optLong("extent",-1),v.optLong("height",-1),
                            v.optString("root"),v.optBoolean("more"),v.optBoolean("explicitMore"),v.optBoolean("end"))}
                            ?.takeIf{it.root.isNotBlank()&&it.top>=0L&&it.height>0L&&it.extent>=it.height&&it.top<=it.extent-it.height}
                        val stable=checkNotNull(previous)
                        if(!observeViewport(stable,viewport)||viewport==null)return stable
                        // Revalidate the actual physical root and extent in
                        // the same observation, then advance an overlapping
                        // viewport. No clicks, synthetic events, panel
                        // selection, navigation or arbitrary DOM action.
                        val moved=evaluate("""(function(){const s=${scrollSelection()};
                            if(!s||s.root!==${JSONObject.quote(viewport.root)}||s.top!==${viewport.top}||
                                s.extent!==${viewport.extent}||s.height!==${viewport.height})return false;
                            const e=s.element;e.scrollTop=Math.min(Math.max(0,e.scrollHeight-e.clientHeight),
                                e.scrollTop+Math.max(1,Math.floor(e.clientHeight*0.8)));return true;})()""")
                        if(moved!=true)return stable
                        previous=null;previousDigest=null;stableDeadline=android.os.SystemClock.elapsedRealtime()+TIMEOUT
                        if(done.await(650,TimeUnit.MILLISECONDS))requireLive()
                        continue
                    }
                    val hadPrevious=previous!=null
                    previous=null;previousDigest=null
                    val doc=AdaptiveCatalogueResources.withAdmission(maxOf(stage.length(),Math.multiplyExact(length,2L)),tags){Jsoup.parse(stage,"UTF-8",address)}
                    if(com.asterion.videoflow.WebDiscovery.accessChallenge(doc))
                        throw IOException("Publisher browser requires verification; reconnect only through its authorized interface")
                    synchronized(observed){observed[doc]=true}
                    if(written)synchronized(observedWritten){observedWritten[doc]=writtenPages}
                    if(ready(doc)){previousDigest=seal;previous=doc}else{previousDigest=null;previous=null}
                    if((hadPrevious||previous==null)&&android.os.SystemClock.elapsedRealtime()>=stableDeadline)
                        throw IOException("Publisher rendered catalogue did not expose a stable selected page")
                }finally{stage.delete()}
                // Keep the original quiet interval between complete
                // independent observations. Productive large IPC transfers
                // are governed by per-call inactivity, not total page size.
                if(done.await(650,TimeUnit.MILLISECONDS))requireLive()
            }
        }finally{
            done.countDown()
            for(response in responses)runCatching{response.close()}
            responses.clear()
            main.post{runCatching{view.getAndSet(null)?.apply{stopLoading();destroy()}}}
        }
    }
}
