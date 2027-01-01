package com.asterion.nexus

import android.content.ContentValues
import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import com.asterion.videoflow.NetworkRoute
import com.azrael.galleryflow.AdaptiveProviderTransport
import com.azrael.galleryflow.AdaptiveProviderUrl
import com.azrael.galleryflow.GalleryListing
import com.azrael.pixivdumpsync.AcquisitionPreviewCache
import com.azrael.pixivdumpsync.CreatorCardPrivacy
import com.azrael.pixivdumpsync.NocturneDesign
import com.azrael.pixivdumpsync.RemotePreviewSize
import com.openlocal.office.core.FgDerivedPreviewCache
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import org.json.JSONObject
import java.io.Closeable
import java.io.File
import java.io.IOException
import java.util.concurrent.ScheduledThreadPoolExecutor
import java.util.concurrent.TimeUnit

/** The cache retains only existing private derived WebPs and metadata
 * hints. A Download cover never becomes an acquired original or ownership
 * receipt. Cache hits need no Control/network connection. */
internal object NexusDownloadPreviewCache {
    data class Ref(val url:String,val referer:String,val publisher:String)
    private val watch=ScheduledThreadPoolExecutor(1){task->Thread(task,"nexus-download-preview-route").apply{isDaemon=true}}
        .apply{removeOnCancelPolicy=true}
    private fun valid(address:String)=GalleryListing.retainable(address)
    private fun metadata(raw:String)=runCatching{JSONObject(raw)}.getOrDefault(JSONObject())
    private fun allowed(c:Context,ref:Ref)=!CreatorCardPrivacy.applies("","",ref.url,ref.referer)||NocturneDesign.showPreviews(c)
    fun raw(url:String?,referer:String):Ref?{
        val address=url?.takeIf(::valid)?:return null
        val source=referer.takeIf(::valid)?:return null
        return Ref(address,source,source)
    }
    fun ref(c:Context,store:NexusDownloadV11Store,work:NexusDownloadV11Contract.Work):Ref?{
        val meta=metadata(work.metadata)
        val platform=meta.optString("site")
        val owner=meta.optString("account").removePrefix("x:")
        if(work.module=="Artworks"&&platform in setOf("Pixiv","X")&&owner.isNotBlank()){
            val latest=NexusDownloadV11ArtCatalogue(c).use{it.latestAccount(work.sourceId)}
            // A former login's private preview cannot be fetched on the new
            // account. Actual verified Gallery copies are separate custody.
            if(latest!=owner||platform=="Pixiv"&&com.azrael.pixivdumpsync.SessionStore.verifiedAccount(c)!=owner)return null
        }
        val address=listOf("cover","preview","thumbnail","thumbnailUrl","coverUrl","poster","image")
            .asSequence().map{meta.optString(it)}.firstOrNull(::valid)?:return null
        val publisher=store.source(work.sourceId,work.module)?.url?.takeIf(::valid)
        val page=listOf("previewReferer","workUrl","url","page").asSequence().map{meta.optString(it)}.firstOrNull(::valid)
            ?:publisher?:return null
        val root=publisher?.takeIf{AdaptiveProviderUrl.sameProvider(it,page)}?:page
        return Ref(address,page,root)
    }
    private fun identity(c:Context,ref:Ref):Pair<String,AcquisitionPreviewCache.Access>{
        val access=AcquisitionPreviewCache.access(c,ref.url,ref.referer)
        return AcquisitionPreviewCache.identity("image",ref.url,ref.referer,access) to access
    }
    private fun cached(c:Context,ref:Ref):Bitmap?{
        if(!allowed(c,ref))return null
        val (key,scope)=runCatching{identity(c,ref)}.getOrNull()?:return null
        val bitmap=FgDerivedPreviewCache.loadCached(c,key)
        return bitmap?.takeIf{!it.isRecycled&&allowed(c,ref)&&AcquisitionPreviewCache.stillCurrent(c,ref.url,ref.referer,scope)}
    }
    private fun fetch(c:Context,ref:Ref):Bitmap?{
        val (key,access)=identity(c,ref)
        if(!allowed(c,ref))return null
        return FgDerivedPreviewCache.load(c,key,{
            // The same authenticated route authority and public DNS/redirect
            // checks used by actual Download discovery apply to thumbnail misses.
            // A loss while response headers/body are blocked cancels the exact
            // call; no URLConnection/ordinary Android network fallback exists.
            val binding=NetworkRoute.bindSystemAcquisition(c,ref.publisher,ref.url)
            val thread=Thread.currentThread()
            fun current() {
                if(thread.isInterrupted||!allowed(c,ref)||
                    !AcquisitionPreviewCache.stillCurrent(c,ref.url,ref.referer,access))
                    throw java.io.InterruptedIOException("Preview authority changed")
                binding.checkCurrent()
            }
            val directory=File(c.cacheDir,"nexus_preview_staging")
            if(!directory.isDirectory&&!directory.mkdirs()&&!directory.isDirectory)throw IOException("Preview staging unavailable")
            val temporary=File.createTempFile("download-preview-",".part",directory)
            try{
                current()
                val monitor:com.asterion.videoflow.DirectRequestWatch={abort->
                    val ticket=watch.scheduleWithFixedDelay({
                        try{current()}catch(_:Exception){runCatching{abort()}}
                    },0,1,TimeUnit.SECONDS)
                    Closeable{ticket.cancel(false)}
                }
                AdaptiveProviderTransport(c,ref.publisher,{!thread.isInterrupted},
                    watch=monitor,readOnlyCatalogue=true).copyPreview(ref.url,ref.referer,temporary)
                current()
                val pixels=ImageDecoder.decodeBitmap(ImageDecoder.createSource(temporary)){decoder,info,_->
                    val (width,height)=RemotePreviewSize.fit(info.size.width,info.size.height,1440)
                    decoder.setTargetSize(width,height)
                    decoder.allocator=ImageDecoder.ALLOCATOR_SOFTWARE
                    decoder.setOnPartialImageListener{false}
                }
                try{current()}catch(failure:Throwable){pixels.recycle();throw failure}
                FgDerivedPreviewCache.Produced(pixels,true)
            }finally{temporary.delete()}
        },true)?.takeIf{allowed(c,ref)&&AcquisitionPreviewCache.stillCurrent(c,ref.url,ref.referer,access)}
    }
    fun loadRaw(c:Context,ref:Ref,network:Boolean=true):Bitmap?{
        val old=cached(c,ref)
        if(old!=null)return old
        val thumbnail=ref.copy(url=NexusDownloadVisualPolicy.thumbnailAddress(ref.url))
        if(thumbnail!=ref)cached(c,thumbnail)?.let{return it}
        return if(network)fetch(c,thumbnail)else null
    }
    /** The actual verified source/member binding and current indexed object
     * are needed to open an already prepared Gallery derivative. Never
     * request original bytes or remote thumbnails from this path. */
    private fun saved(c:Context,store:NexusDownloadV11Store,workId:String,memberId:String?=null):Bitmap?{
        val db=store.readableDatabase
        db.rawQuery("""SELECT DISTINCT o.account,o.remote_id,o.bytes,o.checksum
             FROM bindings b JOIN members m ON m.work_id=b.work_id AND m.id=b.member_id AND m.version=b.version
             JOIN objects o ON o.id=b.object_id
             WHERE b.work_id=? AND m.active=1 AND m.removed=0 AND o.valid=1 AND b.verified_at>0 AND o.verified_at>0
             ${if(memberId==null)"" else "AND m.id=?"}
             ORDER BY m.ordinal,o.id""",if(memberId==null)arrayOf(workId) else arrayOf(workId,memberId)).use{r->
            while(r.moveToNext()){
                if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Preview cancelled")
                val account=r.getString(0);val pin=FgTeraboxSearchIndex.currentExactObjectLocation(c,account,r.getLong(1),r.getLong(2),r.getString(3))?:continue
                val uri=FgTeraboxDocumentsProvider.uriForAccountSelection(account,pin)
                NexusMediaPreviews.cachedCloudDisk(c,uri,NexusMediaPreviews.bookCover(pin.path),queueMissing=false)?.let{return it}
            }
        }
        return null
    }
    /** Member inspection cannot reuse a sibling's prepared derivative.
     * Publisher metadata and account validation remain bound to the exact
     * parent work; no raw-URL bypass and no original retrieval. */
    fun loadMember(c:Context,work:NexusDownloadV11Contract.Work,member:NexusDownloadV11Contract.Member,network:Boolean=true):Bitmap?{
        return NexusDownloadV11Store(c).use{store->
            saved(c,store,work.id,member.id)?.let{return@use it}
            val meta=metadata(member.metadata)
            val actual=listOf("preview","thumbnail","cover","thumbnailUrl","poster").asSequence()
                .map{meta.optString(it)}.firstOrNull{valid(it)&&it!=member.url}
            val source=if(actual!=null) {
                val parent=metadata(work.metadata)
                listOf("cover","preview","thumbnail","thumbnailUrl","coverUrl","poster","image").forEach{parent.remove(it)}
                parent.put("thumbnail",actual)
                ref(c,store,work.copy(metadata=parent.toString()))
            }else if(work.members.size==1)ref(c,store,work) else null
            val cached=source?.let{loadRaw(c,it,false)}
            if(cached!=null||!network||source==null)return@use cached
            val thumb=source.copy(url=NexusDownloadVisualPolicy.thumbnailAddress(source.url))
            val original=store.readableDatabase.rawQuery("SELECT 1 FROM members WHERE work_id=? AND active=1 AND url=? LIMIT 1",
                arrayOf(work.id,thumb.url)).use{it.moveToFirst()}
            if(original)null else fetch(c,thumb)
        }
    }
    fun loadWork(c:Context,work:NexusDownloadV11Contract.Work,network:Boolean=true):Bitmap? {
        return NexusDownloadV11Store(c).use{store->
            val source=ref(c,store,work)
            // Existing publisher and Gallery cache are both authoritative
            // visual derivatives. No network request on a prepared reopen.
            val bitmap=source?.let{loadRaw(c,it,false)}?:saved(c,store,work.id)?:if(network&&source!=null){
                val thumbnail=source.copy(url=NexusDownloadVisualPolicy.thumbnailAddress(source.url))
                val original=thumbnail==source&&store.readableDatabase.rawQuery("SELECT 1 FROM members WHERE work_id=? AND active=1 AND url=? LIMIT 1",
                    arrayOf(work.id,source.url)).use{it.moveToFirst()}
                // If a publisher offered only its exact original, let the
                // real acquisition and Gallery's preview worker own it.
                if(original)null else fetch(c,thumbnail)
            }else null
            if(bitmap!=null)NexusDownloadVisualStore(c).use{it.prepared(work)}
            bitmap
        }
    }
}

/** Only stable catalogue IDs and presentation receipts. Pixel bytes and
 * actual acquisition state remain in their original shared stores. */
internal class NexusDownloadVisualStore(context:Context):SQLiteOpenHelper(
    context.applicationContext,"nexus_download_visuals.sqlite",null,1){
    override fun onCreate(db:SQLiteDatabase){
        db.execSQL("CREATE TABLE prepared(module TEXT NOT NULL,work TEXT NOT NULL,ordering TEXT NOT NULL,PRIMARY KEY(module,work))")
        db.execSQL("CREATE INDEX prepared_order ON prepared(module,ordering,work)")
        db.execSQL("CREATE TABLE dismissed(k TEXT PRIMARY KEY NOT NULL)")
    }
    override fun onUpgrade(db:SQLiteDatabase,oldVersion:Int,newVersion:Int)=error("Unknown Download visual receipt schema")
    fun prepared(work:NexusDownloadV11Contract.Work){
        writableDatabase.insertWithOnConflict("prepared",null,ContentValues().apply{
            put("module",work.module);put("work",work.id);put("ordering",NexusDownloadVisualPolicy.key(work.id))
        },SQLiteDatabase.CONFLICT_IGNORE)
    }
    data class Hint(val id:String,val order:String)
    fun hints(module:String,after:String,limit:Int=32):List<Hint> = readableDatabase.rawQuery(
        "SELECT work,ordering FROM prepared WHERE module=? AND ordering>? ORDER BY ordering,work LIMIT ?",
        arrayOf(module,after,limit.toString())).use{r->buildList{while(r.moveToNext())add(Hint(r.getString(0),r.getString(1)))}}
    fun dismiss(key:String){
        writableDatabase.execSQL("INSERT OR IGNORE INTO dismissed VALUES(?)",arrayOf(key))
    }
    fun dismissed(key:String)=readableDatabase.rawQuery("SELECT 1 FROM dismissed WHERE k=?",arrayOf(key)).use{it.moveToFirst()}
}
