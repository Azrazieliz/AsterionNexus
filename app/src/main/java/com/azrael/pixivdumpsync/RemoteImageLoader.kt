package com.azrael.pixivdumpsync

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.util.LruCache
import android.widget.ImageView
import java.io.File
import java.net.HttpURLConnection
import java.net.URL
import java.security.MessageDigest
import java.util.concurrent.RejectedExecutionException

/**
 * The cache contains re-fetchable *previews only*, never original downloaded
 * media. Prune by last use; files recently created by concurrent preview
 * requests are retained to avoid interfering with active writes. No other
 * application directory or resumable transfer is ever touched.
 */
/** Refuse oversized preview payloads before they fill private storage.
 * Downloads are separate and are never subject to this thumbnail limit.
 */
internal object ThumbnailPayloadLimit {
    fun requireComplete(status:Int,expected:Long,received:Long){
        if(status!=200||received<=0L||(expected>=0L&&received!=expected))
            throw java.io.IOException("Incomplete preview response")
    }
    fun copy(input:java.io.InputStream,output:java.io.OutputStream,
             maxBytes:Long):Long {
        require(maxBytes>0)
        val chunk=ByteArray(64*1024)
        var total=0L
        while(true){
            val n=input.read(chunk,0,minOf(chunk.size,
                (maxBytes-total+1).coerceAtMost(chunk.size.toLong()).toInt()))
            if(n<0)return total
            if(n==0)continue
            total+=n
            if(total>maxBytes)
                throw java.io.IOException("Thumbnail exceeds private cache limit")
            output.write(chunk,0,n)
        }
    }
}

internal object ThumbnailCacheRetention {
    private val hashedName=Regex("^[a-f0-9]{64}$")
    private val pendingName=Regex("^[a-f0-9]{64}\\.part$")
    fun prune(dir:File,protected:File,maxBytes:Long=256L*1024*1024,
              maxEntries:Int=2500,now:Long=System.currentTimeMillis()):Int {
        if(!dir.isDirectory)return 0
        val files=dir.listFiles()?:return 0
        // Only abandoned thumbnail temporary files are eligible. A live
        // writer is allowed a full ten minutes; never touch downloaded
        // originals, transfer parts, or any other cache directory.
        var removed=0
        for(entry in files){
            if(entry.isFile && pendingName.matches(entry.name) &&
                entry.absolutePath!=protected.absolutePath &&
                now-entry.lastModified()>600_000L && entry.delete())
                removed++
        }
        val entries=files.filter{
            it.isFile && hashedName.matches(it.name)
        }.sortedWith(compareBy<File>{it.lastModified()}.thenBy{it.name})
        var total=entries.sumOf{it.length().coerceAtLeast(0L)}
        var count=entries.size
        for(entry in entries){
            if(total<=maxBytes && count<=maxEntries)break
            if(entry.absolutePath==protected.absolutePath ||
                now-entry.lastModified()<120_000L)continue
            val size=entry.length().coerceAtLeast(0L)
            if(entry.delete()){
                total=(total-size).coerceAtLeast(0L)
                count--
                removed++
            }
        }
        return removed
    }
}

/** Match decoded pixels to the actual card, not a universal tiny raster.
 * Bucketed memory entries reuse the same bounded disk response. */
internal object RemotePreviewSize {
    fun bucket(requested:Int,preserveOriginal:Boolean=false):Int{
        val target=maxOf(if(preserveOriginal)1024 else 256,
            if(requested>0)requested else if(preserveOriginal)1024 else 512)
        val maximum=if(preserveOriginal)1536 else 1024
        return listOf(256,384,512,768,1024,1536)
            .firstOrNull{it>=target.coerceAtMost(maximum)}?:maximum
    }
    fun fit(width:Int,height:Int,target:Int):Pair<Int,Int>{
        require(width in 1..100_000&&height in 1..100_000&&target in 1..1536)
        val longest=maxOf(width,height)
        if(longest<=target)return width to height
        return maxOf(1,(width.toLong()*target/longest).toInt()) to
            maxOf(1,(height.toLong()*target/longest).toInt())
    }
}
enum class RemotePreviewState{LOADING,READY,UNAVAILABLE}

object RemoteImageLoader {
    private val trimLock=Any()
    @Volatile private var lastTrimAt:Long=0L
    private fun trimPreviewCache(dir:File,active:File){
        val now=android.os.SystemClock.elapsedRealtime()
        synchronized(trimLock){
            if(lastTrimAt!=0L && now-lastTrimAt<90_000L)return
            lastTrimAt=now
            runCatching{ThumbnailCacheRetention.prune(dir,active)}
        }
    }
    // Creator/gallery screens also present more than 96 cards. Never evict
    // the earliest visible thumbnails merely because later rows are queued.
    private val executor = PreviewLoadExecutor.create(4).apply{
        rejectedExecutionHandler=java.util.concurrent.ThreadPoolExecutor.AbortPolicy()
    }

    private val memory = object : LruCache<String, Bitmap>(
        minOf(
            16 * 1024,
            (Runtime.getRuntime().maxMemory() / 1024L / 16L).toInt().coerceAtLeast(4 * 1024)
        )
    ) {
        override fun sizeOf(key: String, value: Bitmap): Int =
            (value.allocationByteCount / 1024).coerceAtLeast(1)
    }

    fun load(
        context: Context,
        imageView: ImageView,
        url: String?,
        referer: String = "https://www.pixiv.net/",
        preserveOriginal: Boolean = false,
        requestedPx:Int=0,
        onState:((RemotePreviewState)->Unit)?=null
    ) {
        if (url.isNullOrBlank()) {
            // Reused artist cards must never retain a previous artist's image.
            if (imageView.tag != null) {
                imageView.tag = null
                imageView.setImageDrawable(null)
            }
            onState?.invoke(RemotePreviewState.UNAVAILABLE)
            return
        }
        val measured=maxOf(imageView.width,imageView.height,
            imageView.layoutParams?.width?:0,imageView.layoutParams?.height?:0)
        val targetPx=RemotePreviewSize.bucket(maxOf(requestedPx,measured),preserveOriginal)
        val imageKey=(if(preserveOriginal)"original-card:" else "preview:")+targetPx+":"+url
        if (imageView.tag != null && imageView.tag != imageKey)
            imageView.setImageDrawable(null)
        imageView.tag = imageKey
        val app=context.applicationContext
        val target=java.lang.ref.WeakReference(imageView)

        memory.get(imageKey)?.let {
            imageView.setImageBitmap(it)
            onState?.invoke(RemotePreviewState.READY)
            return
        }
        onState?.invoke(RemotePreviewState.LOADING)

        fun schedule(){
            if(target.get()?.tag!=imageKey)return
            try{executor.execute {
            // A list refresh can rebind this view to another artist while a
            // request waits in the executor. Never fetch or paint stale work.
            if (target.get()?.let{it.tag==imageKey&&it.isAttachedToWindow}!=true) return@execute
            // The same thumbnail may occur on multiple cards in a refresh.
            // Coalesce cache writes by URL without serializing all thumbnails.
            // Both full-proportion and compact cards share the same disk file.
            // Serialize by URL so they cannot race over its .part cache file.
            val bitmap = FileSaveLockPolicy.forFilename("thumbnail:"+url) {
                memory.get(imageKey) ?: runCatching {
                val dir = File(app.cacheDir, "kuroha_images").apply { mkdirs() }
                val file = File(dir, sha256(url))

                if (!file.exists() || file.length() <= 0L) {
                    NetworkCookies.install(app)
                    val proxy=com.asterion.videoflow.NetworkRoute.javaProxy(
                        app,referer)
                        ?:com.asterion.videoflow.NetworkRoute.javaProxy(app,url)
                    val conn=(if(proxy!=null)URL(url).openConnection(proxy)
                        else URL(url).openConnection()) as HttpURLConnection
                    try {
                        conn.instanceFollowRedirects = true
                        conn.connectTimeout = 8_000
                        conn.readTimeout = 14_000
                        val mediaHost=runCatching{URL(url).host.lowercase()}.getOrDefault("")
                        conn.setRequestProperty("User-Agent",
                            if(mediaHost.endsWith(".pximg.net")) PixivApi.USER_AGENT
                            else "Mozilla/5.0 (Linux; Android 17; Mobile) AppleWebKit/537.36 Chrome/125.0.0.0 Mobile Safari/537.36")
                        val resolvedReferer=when{
                            mediaHost=="pbs.twimg.com" || mediaHost.endsWith(".twimg.com") ->
                                "https://x.com/"
                            mediaHost=="i.pximg.net" || mediaHost.endsWith(".pximg.net") ->
                                "https://www.pixiv.net/"
                            (mediaHost=="mitaku.net" ||
                                mediaHost.endsWith(".mitaku.net")) &&
                                SiteControls.key(referer)=="kiutaku.com" ->
                                // Verified: image CDN returns HTTP 403 with
                                // kiutaku.com Referer and HTTP 200 with its
                                // own publishing host. Do not send unrelated
                                // site cookies; only correct the public header.
                                "https://mitaku.net/"
                            else->referer
                        }
                        conn.setRequestProperty("Referer", resolvedReferer)
                        conn.setRequestProperty(
                            "Accept",
                            "image/avif,image/webp,image/apng,image/*,*/*;q=0.8"
                        )

                        conn.setRequestProperty("Accept-Encoding","identity")
                        val code = conn.responseCode
                        if (code != 200 ||
                            !conn.contentType.orEmpty().startsWith("image/",true)) {
                            return@runCatching null
                        }

                        // Cache only a bounded, fully received preview.
                        // The old unbounded copyTo could cache a huge image or
                        // leave a partial hashed file after a network failure.
                        val maxPreviewBytes=if(preserveOriginal)
                            64L*1024*1024 else 24L*1024*1024
                        if(conn.contentLengthLong>maxPreviewBytes)
                            return@runCatching null
                        val temporary=File(dir,file.name+".part")
                        try{
                            val received=temporary.outputStream().buffered().use { output ->
                                conn.inputStream.use { input ->
                                    ThumbnailPayloadLimit.copy(input,output,maxPreviewBytes)
                                }
                            }
                            ThumbnailPayloadLimit.requireComplete(code,conn.contentLengthLong,received)
                            if(!temporary.renameTo(file)){
                                throw java.io.IOException("Cannot commit preview cache")
                            }
                        }finally{
                            temporary.delete()
                        }
                    } finally {
                        runCatching { conn.disconnect() }
                    }
                }

                decodeSampled(file,targetPx)
                    .also { decoded ->
                        if(decoded==null)file.delete()
                        else{
                            file.setLastModified(System.currentTimeMillis())
                            trimPreviewCache(dir,file)
                        }
                    }
                }.getOrNull().also { ready ->
                    // Publish the successful bitmap before releasing the
                    // per-URL lock so other cards never redownload it.
                    if (ready != null) memory.put(imageKey, ready)
                }
            }

            target.get()?.post{
                val current=target.get()
                if(current!=null&&current.tag==imageKey&&current.isAttachedToWindow){
                    if(bitmap!=null){
                        current.setImageBitmap(bitmap)
                        onState?.invoke(RemotePreviewState.READY)
                    }else onState?.invoke(RemotePreviewState.UNAVAILABLE)
                }
            }
            }}catch(_:RejectedExecutionException){
                if(target.get()?.tag==imageKey)onState?.invoke(RemotePreviewState.UNAVAILABLE)
            }
        }
        // Detached temporary cards and discarded Compose factories should
        // not fill the network queue. Rebinding invalidates their tag.
        if(imageView.isAttachedToWindow)schedule()
        else imageView.addOnAttachStateChangeListener(object:android.view.View.OnAttachStateChangeListener{
            override fun onViewAttachedToWindow(v:android.view.View){
                v.removeOnAttachStateChangeListener(this)
                schedule()
            }
            override fun onViewDetachedFromWindow(v:android.view.View)=Unit
        })
    }

    private fun decodeSampled(file:File,targetPx:Int):Bitmap?=try{
        ImageDecoder.decodeBitmap(ImageDecoder.createSource(file)){decoder,info,_->
            val (width,height)=RemotePreviewSize.fit(info.size.width,info.size.height,targetPx)
            decoder.setTargetSize(width,height)
            decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
            decoder.setOnPartialImageListener{false}
        }
    }catch(_:Exception){null}

    private fun sha256(value: String): String =
        MessageDigest.getInstance("SHA-256")
            .digest(value.toByteArray(Charsets.UTF_8))
            .joinToString("") { "%02x".format(it) }
}
