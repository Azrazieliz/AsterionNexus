package com.azrael.pixivdumpsync

import android.app.Activity
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.util.LruCache
import android.widget.ImageView
import java.net.URL
import java.net.HttpURLConnection
import com.openlocal.office.core.FgDerivedPreviewCache

/** A publisher returning an HTTP 5xx/429 for its poster page should
 * not be hammered by dozens of cards in the same render. Keep this
 * independent from original-video downloads and direct poster URLs.
 */
internal object PosterHostCooldown {
    private val suspended=LinkedHashMap<String,Long>()
    private fun host(value:String)=runCatching{
        java.net.URI(value).host.orEmpty().lowercase(java.util.Locale.ROOT)
    }.getOrDefault("")
    @Synchronized fun allowed(page:String,now:Long=System.currentTimeMillis()):Boolean {
        val key=host(page)
        return key.isNotBlank() && (suspended[key]?:0L)<=now
    }
    @Synchronized fun record(page:String,error:Throwable,
                              now:Long=System.currentTimeMillis()):Boolean {
        val dnsFailure=generateSequence(error as Throwable?){it.cause}
            .take(5).any{it is java.net.UnknownHostException}
        val overloaded=Regex("""(?:HTTP[ :]\s*|poster_http_)(429|500|502|503|504)\b""",
            RegexOption.IGNORE_CASE).containsMatchIn(error.message.orEmpty())
        if(!dnsFailure && !overloaded)return false
        val key=host(page).takeIf{it.isNotBlank()}?:return false
        // DNS outages in the owner's diagnostics affected 30+ poster
        // requests across many sites in the same few milliseconds. Suppress
        // repeated requests to ONE failing host only, then retry after a
        // short bounded interval. Never suppress downloads or other hosts.
        suspended[key]=now+(if(dnsFailure)12_000L else 20_000L)
        while(suspended.size>128){
            val oldest=suspended.keys.iterator()
            if(oldest.hasNext()){oldest.next();oldest.remove()}else break
        }
        return true
    }
}

/** Bounded 3-thread video-result thumbnail loader; never blocks the UI. */
object VideoSearchPreviews {
    // A screen may queue 120 video cards. The previous queue held 72 and
    // DiscardOldestPolicy silently removed the FIRST cards before loading.
    // Keep a bounded first-visible-first queue without UI-thread network work.
    private val workers=PreviewLoadExecutor.create(3)
    // Display-scaled pixels are bounded in RAM. The full verified poster
    // remains in the persistent shared WebP store.
    private val memory=object:LruCache<String,Bitmap>(12*1024*1024){
        override fun sizeOf(key:String,value:Bitmap):Int=value.allocationByteCount
    }
    private val lock=Any()
    // Missing/blocked poster pages were fetched again on every card repaint,
    // saturating all three thumbnail lanes and delaying newer visible cards.
    // Expire negatives quickly so a signed poster or restored DNS can recover.
    private val unavailableUntil=LinkedHashMap<String,Long>()
    private const val POSTER_FAILURE_RECHECK_MS=90_000L
    fun display(a:Activity,image:ImageView,url:String?,referer:String?=null,
                requestedPx:Int=0,onState:((RemotePreviewState)->Unit)?=null) {
        image.setImageResource(R.drawable.ic_source_video)
        image.scaleType=ImageView.ScaleType.CENTER_INSIDE
        image.contentDescription="Video preview unavailable"
        // A recycled view can previously retain the preceding video's tag
        // when this result has no poster. That let a stale async callback
        // overwrite the honest placeholder with ANOTHER video's image.
        image.tag=null
        val validUrl=url?.takeIf{SearchRanking.validUrl(it)}
        // A genuine Rule34Video download can exist without a catalog poster.
        // Obtain only the exact selected page's publisher-attested OG/poster
        // metadata; never fabricate a thumbnail from an unrelated video.
        val rule34Page=referer?.takeIf{
            com.asterion.videoflow.Rule34VideoOriginalSource.videoId(it)!=null
        }
        val selectedPage=referer?.takeIf{
            it.startsWith("https://") && SearchRanking.validUrl(it) &&
                (SearchRanking.isVideoUrl(it) ||
                    com.asterion.videoflow.VideoSiteProfiles.isVideoPage(it))
        }
        // OnScreens listing cards have repeatedly attributed a shared
        // thumbnail to different recordings. The genuine selected article
        // owns its preview: key by exact recording URL, not shared listing
        // cover URL, and verify its first-party OG/poster independently.
        val exactOnScreens=selectedPage?.takeIf{
            SiteControls.key(it)=="onscreens.me"
        }
        val source=selectedPage?:validUrl?:run{
            onState?.invoke(RemotePreviewState.UNAVAILABLE)
            return
        }
        val key=FgDerivedPreviewCache.identity("selected-poster",source,validUrl.orEmpty(),referer.orEmpty())
        val targetPx=RemotePreviewSize.bucket(maxOf(requestedPx,image.width,image.height,
            image.layoutParams?.width?:0,image.layoutParams?.height?:0))
        // Tag before any asynchronous work. Exact selection identity also
        // prevents one shared listing poster from masquerading as another.
        image.tag=key
        onState?.invoke(RemotePreviewState.LOADING)
        // Downloads re-renders lightweight temporary card trees to update
        // text/progress in place. Those throwaway image views must NOT enqueue
        // network reads or retain 2 MB response buffers in the poster pool.
        // A real attached view starts its fetch once; detached snapshots
        // remain placeholders, with the same stable poster identity tag.
        if(!image.isAttachedToWindow){
            image.addOnAttachStateChangeListener(
                object:android.view.View.OnAttachStateChangeListener{
                    override fun onViewAttachedToWindow(v:android.view.View){
                        image.removeOnAttachStateChangeListener(this)
                        if(!a.isFinishing && !a.isDestroyed && image.tag==key)
                            display(a,image,url,referer,requestedPx,onState)
                    }
                    override fun onViewDetachedFromWindow(v:android.view.View){}
                })
            return
        }
        val app=a.applicationContext
        val view=java.lang.ref.WeakReference(image)
        fun unavailable(){
            view.get()?.post{
                if(view.get()?.let{it.tag==key&&it.isAttachedToWindow}==true)
                    onState?.invoke(RemotePreviewState.UNAVAILABLE)
            }
        }
        // Do not retain Activity/ImageView references in the unbounded
        // thumbnail network queue after the app enters the background.
        try{workers.execute{
            if(view.get()?.let{it.tag==key&&it.isAttachedToWindow}!=true)return@execute
            val access=runCatching{AcquisitionPreviewCache.access(app,validUrl?:source,referer)}.getOrNull()
                ?:run{unavailable();return@execute}
            val identity=AcquisitionPreviewCache.identity("video-poster",key,referer,access)
            val displayKey=identity+":"+targetPx
            var failure:String?=null
            val full=runCatching{
                synchronized(lock){memory.get(displayKey)}?:FgDerivedPreviewCache.loadCached(app,identity)
            }.getOrNull()
            val ready=if(full!=null)full else {
                val skip=synchronized(lock){
                    val expiry=unavailableUntil[identity]
                    if(expiry!=null&&expiry>System.currentTimeMillis())true
                    else{unavailableUntil.remove(identity);false}
                }
                if(skip){unavailable();return@execute}
                runCatching{
                    FgDerivedPreviewCache.load(app,identity,{
                        var bitmap:Bitmap?=null
            // Fallback is lazy: existing verified poster URLs load first.
            // Only a failed/missing Rule34Video poster triggers an additional
            // selected-page request. All work remains off the UI thread.
            val candidates=sequence<String>{
                if(exactOnScreens!=null){
                    // Never reuse a possibly duplicated listing cover. The
                    // selected OnScreens recording must actually publish its
                    // own OG-image/poster. Otherwise show the honest icon.
                    runCatching{
                        PublisherSearchPoster.fetch(app,exactOnScreens)
                    }.getOrNull()?.let{yield(it)}
                }else validUrl?.let{verifiedPoster->
                    yieldAll(PublisherPreviewFallback.candidates(verifiedPoster,referer))
                }
                rule34Page?.let{source->
                    val poster=if(!PosterHostCooldown.allowed(source))null else
                        runCatching{
                            Rule34PosterEvidence.readPoster(app,source)
                        }.onFailure{problem->
                            PosterHostCooldown.record(source,problem)
                            failure="selected_page_"+problem.javaClass.simpleName+
                                ": "+problem.message.orEmpty().take(80)
                        }.getOrNull()
                    if(poster!=null && poster!=validUrl)yield(poster)
                }
                selectedPage?.takeIf{
                    it!=rule34Page && it!=exactOnScreens
                }?.let{source->
                    val poster=if(!PosterHostCooldown.allowed(source))null else
                        runCatching{
                            PublisherSearchPoster.fetch(app,source)
                        }.onFailure{problem->
                            PosterHostCooldown.record(source,problem)
                            failure="publisher_poster_"+problem.javaClass.simpleName+
                                ": "+problem.message.orEmpty().take(80)
                        }.getOrNull()
                    if(poster!=null && poster!=validUrl)yield(poster)
                }
            }
            for(candidateUrl in candidates){
                // A single CDN's DNS failure must not occupy every preview
                // worker with repeated 6s connection waits from many cards.
                if(!PosterHostCooldown.allowed(candidateUrl))continue
                bitmap=runCatching{
                    downloadPoster(app,candidateUrl,referer)
                }.onFailure{problem->
                    PosterHostCooldown.record(candidateUrl,problem)
                    failure=problem.javaClass.simpleName+": "+
                        problem.message.orEmpty().take(100)
                }.getOrNull()
                if(bitmap!=null)break
            }
                        val pixels=bitmap?:run{
                            failure=failure?:"selected_page_did_not_publish_poster"
                            throw java.io.IOException("No attributable publisher poster")
                        }
                        if(!AcquisitionPreviewCache.stillCurrent(app,validUrl?:source,referer,access)){
                            pixels.recycle()
                            throw java.io.IOException("Preview account changed")
                        }
                        FgDerivedPreviewCache.Produced(pixels,true)
                    },true)
                }.getOrNull()
            }
            if(!AcquisitionPreviewCache.stillCurrent(app,validUrl?:source,referer,access)){
                unavailable()
                return@execute
            }
            if(ready==null){
                // Storage pressure, account changes and cache failures are
                // not publisher failures. Journal only an actual source miss.
                if(failure!=null&&selectedPage!=null)
                    ThumbnailFailureJournal.record(app,selectedPage,failure!!)
                if(failure!=null)synchronized(lock){
                    unavailableUntil[identity]=System.currentTimeMillis()+POSTER_FAILURE_RECHECK_MS
                    while(unavailableUntil.size>400){
                        val old=unavailableUntil.keys.iterator()
                        if(old.hasNext()){old.next();old.remove()}else break
                    }
                }
                unavailable()
                return@execute
            }
            val (width,height)=RemotePreviewSize.fit(ready.width,ready.height,targetPx)
            val display=if(width==ready.width&&height==ready.height)ready
                else Bitmap.createScaledBitmap(ready,width,height,true)
            synchronized(lock){
                unavailableUntil.remove(identity)
                memory.put(displayKey,display)
            }
            view.get()?.post{
                val target=view.get()
                if(target!=null&&target.tag==key&&target.isAttachedToWindow){
                    target.scaleType=ImageView.ScaleType.FIT_CENTER
                    target.setImageBitmap(display)
                    target.contentDescription="Video thumbnail"
                    onState?.invoke(RemotePreviewState.READY)
                }
            }
        }}catch(_:java.util.concurrent.RejectedExecutionException){unavailable()}
    }

    /** Fetch only the publisher-advertised poster. The source response is
     * temporary; the shared cache publishes a verified high-quality WebP. */
    private fun downloadPoster(app:android.content.Context,initial:String,referer:String?):Bitmap{
        var address=initial
        repeat(5){
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Preview cancelled")
            val uri=java.net.URI(address)
            require(SearchRanking.validUrl(address)&&uri.userInfo==null){"Invalid poster address"}
            val proxy=if(!referer.isNullOrBlank())
                com.asterion.videoflow.NetworkRoute.javaProxyForSelected(app,referer,address)
                else com.asterion.videoflow.NetworkRoute.javaProxy(app,address)
            val conn=(if(proxy!=null)URL(address).openConnection(proxy)
                else URL(address).openConnection()) as HttpURLConnection
            try{
                conn.instanceFollowRedirects=false
                conn.connectTimeout=6000
                conn.readTimeout=8000
                conn.setRequestProperty("User-Agent",com.asterion.videoflow.NativeMediaDownloader.USER_AGENT)
                conn.setRequestProperty("Accept","image/avif,image/webp,image/apng,image/*,*/*;q=0.8")
                conn.setRequestProperty("Accept-Encoding","identity")
                if(!referer.isNullOrBlank()&&SearchRanking.validUrl(referer)){
                    conn.setRequestProperty("Referer",referer)
                    val publisher=java.net.URI(referer)
                    if(uri.scheme.equals("https",true)&&uri.host.equals(publisher.host,true)&&uri.port==publisher.port)
                        com.azrael.galleryflow.SiteSession.cookie(app,referer)
                            ?.takeIf{it.isNotBlank()}?.let{conn.setRequestProperty("Cookie",it)}
                }
                val status=conn.responseCode
                if(status in setOf(301,302,303,307,308)){
                    val next=uri.resolve(conn.getHeaderField("Location")?:throw java.io.IOException("Poster redirect missing"))
                    if(uri.scheme.equals("https",true)&&!next.scheme.equals("https",true))
                        throw java.io.IOException("Insecure poster redirect")
                    address=next.toString()
                    return@repeat
                }
                if(status!=200)throw java.io.IOException("poster_http_"+status)
                val limit=8L*1024*1024
                if(conn.contentLengthLong>limit)throw java.io.IOException("Poster payload exceeds limit")
                val bytes=conn.inputStream.use{input->
                    val out=java.io.ByteArrayOutputStream()
                    val received=ThumbnailPayloadLimit.copy(input,out,limit)
                    ThumbnailPayloadLimit.requireComplete(status,conn.contentLengthLong,received)
                    out.toByteArray()
                }
                val mime=conn.contentType.orEmpty().lowercase()
                require(mime.startsWith("image/")||bytes.take(2)==listOf(0xff.toByte(),0xd8.toByte())||
                    (bytes.size>=12&&String(bytes,0,4)=="RIFF"&&String(bytes,8,4)=="WEBP")||
                    (bytes.size>=8&&bytes[0]==0x89.toByte()&&bytes[1]==0x50.toByte())){
                    "Publisher returned non-image bytes"
                }
                return ImageDecoder.decodeBitmap(ImageDecoder.createSource(java.nio.ByteBuffer.wrap(bytes))){decoder,info,_->
                    require(info.size.width in 1..20_000&&info.size.height in 1..20_000)
                    val (width,height)=RemotePreviewSize.fit(info.size.width,info.size.height,1440)
                    decoder.setTargetSize(width,height)
                    decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setOnPartialImageListener{false}
                }
            }finally{conn.disconnect()}
        }
        throw java.io.IOException("Too many poster redirects")
    }
}
