package com.azrael.galleryflow

import android.content.Context
import android.database.Cursor
import android.net.Uri
import com.asterion.nexus.NexusLibraryProvider
import com.asterion.nexus.NexusRegistry
import com.asterion.nexus.NexusSavedOriginal

/** Reopen the selected publisher/gallery/media receipt without selecting
 * another Library location that happens to contain equal bytes. */
internal object GallerySavedOriginal {
    data class Receipt(val publisher:String,val mediaId:String,val galleryId:String,val uri:String,
                       val name:String,val mime:String,val sha:String?,val bytes:Long,val at:Long){
        val source get()="$publisher:$galleryId:$mediaId"
        fun sameOriginal(other:Receipt)=copy(at=0L)==other.copy(at=0L)
    }

    // Older versions could reclassify a completed but disconnected
    // receipt as retrying. It still has its original URI and byte receipt.
    internal const val STORED="content_uri IS NOT NULL AND bytes>0 AND state NOT IN ('cancelled','skipped')"
    internal const val FIELDS="source,media_id,gallery_id,content_uri,filename,mime_type,sha256,bytes,updated_at"
    internal fun Cursor.receipt()=Receipt(getString(0),getString(1),getString(2),getString(3),
        getString(4).orEmpty().ifBlank{"Saved artwork"},
        getString(5).orEmpty().ifBlank{"image/*"},getString(6),getLong(7),getLong(8))

    fun recent(db:GalleryDb):List<Receipt> = db.readableDatabase.rawQuery(
        "SELECT $FIELDS FROM media WHERE $STORED ORDER BY updated_at DESC LIMIT 100",null).use{c->
        buildList{while(c.moveToNext())add(c.receipt())}
    }

    fun saved(context:Context,publisher:String,mediaId:String):Receipt?=GalleryDb(context).use{db->
        db.readableDatabase.rawQuery("SELECT $FIELDS FROM media WHERE $STORED AND source=? AND media_id=?",
            arrayOf(publisher,mediaId)).use{c->if(c.moveToFirst())c.receipt() else null}
    }

    fun current(context:Context,shown:Receipt):NexusSavedOriginal.Evidence{
        val fresh=saved(context,shown.publisher,shown.mediaId)?:throw NexusSavedOriginal.Changed()
        if(!shown.sameOriginal(fresh))throw NexusSavedOriginal.Changed()
        return inspect(context,fresh)
    }

    fun inspect(context:Context,row:Receipt):NexusSavedOriginal.Evidence{
        try{
            val uri=Uri.parse(row.uri)
            val hash=row.sha?.lowercase(java.util.Locale.ROOT)?.takeIf{it.matches(Regex("[0-9a-f]{64}"))}
            if(uri.scheme!="content"||uri.authority!=context.packageName+".library")
                return NexusSavedOriginal.device(context,uri,row.bytes,hash)
            if(hash==null||uri!=NexusLibraryProvider.uriFor(context,hash))return NexusSavedOriginal.unavailable
            val registry=NexusRegistry(context)
            val route=registry.galleryRoute(row.source)
            // Before immutable Gallery routes, this same source was saved
            // under the donor's device/kyora identity. The saved source
            // and its digest, never the active TeraBox account, bind it.
            val category=route?.category?:"kyora"
            val item=registry.findSourceIdentity("downloader/"+category,route?.accountScope?:"device",row.source)
            return NexusSavedOriginal.registered(context,registry,item,hash,row.bytes,
                NexusSavedOriginal.Reservation(route?.accountScope,category,route?.destination))
        }catch(cancel:java.util.concurrent.CancellationException){throw cancel}
        catch(cancel:android.os.OperationCanceledException){throw cancel}
        catch(_:Exception){return NexusSavedOriginal.unavailable}
    }
}
