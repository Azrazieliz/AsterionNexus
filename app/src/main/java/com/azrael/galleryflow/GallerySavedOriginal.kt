package com.azrael.galleryflow

import android.content.Context
import android.database.Cursor
import android.net.Uri
import com.asterion.nexus.NexusLibraryProvider
import com.asterion.nexus.NexusRegistry
import com.asterion.nexus.NexusSavedOriginal
import com.azrael.pixivdumpsync.NduCloudQueue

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
    internal fun Cursor.receipt(at:Int=0)=Receipt(getString(at),getString(at+1),getString(at+2),getString(at+3),
        getString(at+4).orEmpty().ifBlank{"Saved artwork"},
        getString(at+5).orEmpty().ifBlank{"image/*"},getString(at+6),getLong(at+7),getLong(at+8))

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

    fun inspect(context:Context,row:Receipt)=Reader(context).use{it.inspect(row)}

    /** These readers are page-local, never handed to a UI callback. Each
     * explicit Open goes back through current() with a fresh lookup. */
    class Reader(private val context:Context):java.io.Closeable{
        private val registry by lazy{NexusRegistry(context)}
        private val owners=lazy{registry.galleryOwners()}
        private val queue=lazy{NduCloudQueue(context)}
        override fun close(){
            try{if(queue.isInitialized())queue.value.close()}
            finally{if(owners.isInitialized())owners.value.close()}
        }
        private fun digest(row:Receipt)=row.sha?.lowercase(java.util.Locale.ROOT)?.takeIf{it.matches(Regex("[0-9a-f]{64}"))}
        /** Card projection never queries a provider, opens a descriptor or
         * touches the outbox. An eviction after projection cannot turn the
         * local-only locator into an arbitrary cloud open. */
        fun localCover(row:Receipt):String?{
            try{
                val uri=Uri.parse(row.uri)
                if(uri.scheme!="content")return null
                if(uri.authority=="media"||uri.authority=="downloads")return row.uri
                val sha=digest(row)?:return null
                if(uri!=NexusLibraryProvider.uriFor(context,sha))return null
                val item=owners.value.find(row.source).item()?:return null
                if(item.sha256!=sha||item.length!=row.bytes||item.length<=0||!registry.localPresent(item))return null
                return NexusSavedOriginal.localReceipt(context,item).toString()
            }catch(cancel:java.util.concurrent.CancellationException){throw cancel}
            catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(_:Exception){return null}
        }
        fun inspect(row:Receipt):NexusSavedOriginal.Evidence{
          try{
            val uri=Uri.parse(row.uri)
            val hash=digest(row)
            if(uri.scheme!="content"||uri.authority!=context.packageName+".library")
                return NexusSavedOriginal.device(context,uri,row.bytes,hash)
            if(hash==null||uri!=NexusLibraryProvider.uriFor(context,hash))return NexusSavedOriginal.unavailable
            val owner=owners.value.find(row.source)
            val route=owner.route()
            // Before immutable Gallery routes, this same source was saved
            // under the donor's device/kyora identity. The saved source
            // and its digest, never the active TeraBox account, bind it.
            val category=route?.category?:"kyora"
            return NexusSavedOriginal.registered(context,registry,owner.item(),hash,row.bytes,
                NexusSavedOriginal.Reservation(route?.accountScope,category,route?.destination,route?.folderObject,
                    route?.folderObject?.let{owner.item()?.locationId}),outbox={queue.value})
          }catch(cancel:java.util.concurrent.CancellationException){throw cancel}
          catch(cancel:android.os.OperationCanceledException){throw cancel}
          catch(_:Exception){return NexusSavedOriginal.unavailable}
        }
    }
}
