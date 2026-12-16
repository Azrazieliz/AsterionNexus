package com.azrael.galleryflow

import android.content.Context
import android.net.Uri
import com.asterion.nexus.NexusCorpusProtocol
import com.asterion.nexus.NexusGalleryItem
import com.asterion.nexus.NexusSavedOriginal
import com.asterion.videoflow.SavedVideoEvidence
import com.asterion.videoflow.VideoDb
import com.asterion.videoflow.VideoHistory
import java.io.InterruptedIOException
import java.util.Locale

/**
 * A page is a set of local receipt locators, not retained thumbnail views.
 * No remote URL, account token or pending download becomes an openable item.
 * Keep the original media order, including a stable tie-break for equal indices.
 */
internal object GalleryArchive {
    private val formats=mapOf("jpg" to "image/jpeg","jpeg" to "image/jpeg","png" to "image/png",
        "gif" to "image/gif","webp" to "image/webp","avif" to "image/avif","heic" to "image/heic",
        "heif" to "image/heif","bmp" to "image/bmp")
    private val videos=setOf("mp4","m4v","webm","mov","mkv","avi","ts")
    private fun predicate(types:Set<String>)=types.joinToString(" OR ","(",")"){"lower(filename) LIKE '%.$it'"}
    private const val RECEIPTS="source=? AND gallery_id=? AND state='complete' AND content_uri IS NOT NULL"
    private const val LIMIT=72
    data class After(val index:Long,val id:String)
    data class Page(val images:List<NexusGalleryItem>,val next:After?,val unavailable:Int)
    data class Videos(val rows:List<Saved>,val next:After?,val unavailable:Int)

    /** A title, digest or derived thumbnail is not an acquisition identity.
     * The owner row AND the selected storage proof must survive a tap,
     * same-account renewal and the final handoff to the viewer. */
    class Saved(val key:String,val title:String,val observed:NexusSavedOriginal.Evidence,
                private val reopen:(Context)->NexusSavedOriginal.Evidence){
        val localChooser get()=observed.state==NexusSavedOriginal.State.ON_DEVICE&&
            observed.local?.uri?.scheme=="content"
        fun current(context:Context):NexusSavedOriginal.Evidence{
            val fresh=reopen(context)
            if(fresh!=observed)throw NexusSavedOriginal.Changed()
            return fresh
        }
    }

    private fun saved(context:Context,source:SourceId,row:GallerySavedOriginal.Receipt):Saved{
        val proof=GallerySavedOriginal.inspect(context,row)
        val revision=row.sha?.takeIf{it.isNotBlank()}?:"local:"+row.at+":"+row.bytes
        val key=key(source,row.galleryId,row.mediaId,row.uri,revision)
        return Saved(key,row.name,proof){app->GallerySavedOriginal.current(app,row)}
    }

    fun key(source:SourceId,gallery:String,media:String,location:String,revision:String):String {
        // Decode-independent identity. Never reopen a different revision on rotation.
        return "gallery:"+NexusCorpusProtocol.digest(listOf(source.wireName,gallery,media,location,revision)
            .joinToString(""){it.length.toString()+":"+it})
    }
    fun imageType(name:String):String?=formats[name.substringAfterLast('.', "").lowercase(Locale.ROOT)]
    private fun checkpoint(){if(Thread.currentThread().isInterrupted)throw InterruptedIOException()}

    fun page(context:Context,source:SourceId,id:String,after:After?):Page=GalleryDb(context).use{db->
        val args=mutableListOf(source.wireName,id)
        val tail=if(after==null)"" else {
            args+=after.index.toString();args+=after.index.toString();args+=after.id
            " AND (media_index>? OR (media_index=? AND media_id>?))"
        }
        val images=mutableListOf<NexusGalleryItem>()
        var unavailable=0
        var next:After?=null
        val sql="SELECT media_index,media_id,content_uri,filename,sha256,updated_at,bytes FROM media WHERE "+
            RECEIPTS+" AND "+predicate(formats.keys)+tail+" ORDER BY media_index,media_id LIMIT "+(LIMIT+1)
        db.readableDatabase.rawQuery(sql,args.toTypedArray()).use{c->
            var seen=0
            var last:After?=null
            while(c.moveToNext()){
                checkpoint()
                if(seen++==LIMIT){next=last;break}
                val cursor=After(c.getLong(0),c.getString(1))
                last=cursor
                val raw=c.getString(2)
                val uri=Uri.parse(raw)
                val title=c.getString(3)
                val mime=imageType(title)
                if(uri.scheme!="content"||uri.authority.isNullOrBlank()||mime==null){
                    unavailable++;continue
                }
                val revision=c.getString(4)?.takeIf{it.isNotBlank()}?:"local:"+c.getLong(5)+":"+c.getLong(6)
                val key=key(source,id,cursor.id,raw,revision)
                images+=NexusGalleryItem(key,uri,mime,title,key)
            }
        }
        Page(images,next,unavailable)
    }

    /** CosplayTele can have an independently confirmed fallback in VideoFlow.
     * Listing the page must not probe descriptors or wake a cloud reader. */
    fun relatedVideos(context:Context,source:SourceId,id:String,after:After?):Videos {
        require(source==SourceId.COSPLAYTELE)
        val originals=mutableListOf<Saved>()
        var unavailable=0
        var next:After?=null
        val albumUrl=GalleryDb(context).use { db->
            val args=mutableListOf(source.wireName,id)
            val tail=if(after==null)"" else {
                args+=after.index.toString();args+=after.index.toString();args+=after.id
                " AND (media_index>? OR (media_index=? AND media_id>?))"
            }
            val sql="SELECT "+GallerySavedOriginal.FIELDS+",media_index FROM media WHERE source=? AND gallery_id=? AND "+
                GallerySavedOriginal.STORED+" AND "+predicate(videos)+tail+" ORDER BY media_index,media_id LIMIT "+(LIMIT+1)
            db.readableDatabase.rawQuery(sql,args.toTypedArray()).use { c->
                var last:After?=null
                while(c.moveToNext()){
                    checkpoint()
                    if(originals.size==LIMIT){next=last;break}
                    val row=GallerySavedOriginal.run{c.receipt()}
                    last=After(c.getLong(9),row.mediaId)
                    originals+=saved(context,source,row)
                }
            }
            if(after==null)db.galleryCanonicalUrl(source,id)else null
        }
        checkpoint()
        if(!albumUrl.isNullOrBlank()){
            try{
                VideoDb(context).use{db->
                    val shown=VideoHistory.completedArticle(db,albumUrl)?:return@use
                    val proof=SavedVideoEvidence.selection(context,db,shown.id,shown.url,shown.lease,shown.savedUri)
                    val articleKey="article:"+key(source,id,shown.id.toString(),shown.savedUri.orEmpty(),shown.lease.toString())
                    originals+=Saved(articleKey,"Saved article video",proof){app->
                        if(GalleryDb(app).use{it.galleryCanonicalUrl(source,id)}!=albumUrl)throw NexusSavedOriginal.Changed()
                        VideoDb(app).use{current->
                            val exact=VideoHistory.completedArticle(current,albumUrl)
                            if(exact==null||!VideoHistory.same(shown,exact))throw NexusSavedOriginal.Changed()
                            SavedVideoEvidence.selection(app,current,exact.id,exact.url,exact.lease,exact.savedUri)
                        }
                    }
                }
            }catch(cancel:java.util.concurrent.CancellationException){throw cancel}
            catch(cancel:InterruptedIOException){throw cancel}
            catch(_:Exception){unavailable++}
        }
        return Videos(originals,next,unavailable)
    }
}
