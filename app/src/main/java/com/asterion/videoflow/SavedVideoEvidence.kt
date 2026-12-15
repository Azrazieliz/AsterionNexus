package com.asterion.videoflow

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.asterion.nexus.NexusLibraryProvider
import com.asterion.nexus.NexusRegistry
import com.azrael.pixivdumpsync.NduCloudQueue
import java.io.File
import java.nio.file.Files
import java.nio.file.LinkOption

/** A history read must not open every TeraBox video. A previous verified
 * receipt is evidence of storage, not proof of current network access.
 * Permission failures, unknown providers and unavailable storage are never
 * proof that an original is missing. */
internal enum class SavedVideoEvidence {
    ON_DEVICE, CLOUD_RECEIPT, UNAVAILABLE, MISSING;

    companion object {
        private data class Owner(val request:String?,val scope:String?,val location:Long,
                                 val name:String?,val destination:String?,val folder:Long)

        fun inspect(app:Context,db:VideoDb,id:Long,url:String,lease:Long,saved:String?):SavedVideoEvidence{
            if(saved.isNullOrBlank())return MISSING
            return try{
                val uri=Uri.parse(saved)
                when{
                    uri.scheme=="file"->file(File(uri.path?:return UNAVAILABLE))
                    uri.scheme!="content"->UNAVAILABLE
                    uri.authority==app.packageName+".library"->nexus(app,db,id,url,lease,uri)
                    uri.authority=="media"||uri.authority=="downloads"->deviceProvider(app,uri)
                    else->UNAVAILABLE
                }
            }catch(_:Exception){UNAVAILABLE}
        }

        private fun file(value:File):SavedVideoEvidence{
            val path=value.toPath()
            return when{
                Files.isRegularFile(path,LinkOption.NOFOLLOW_LINKS)&&Files.isReadable(path)->
                    if(Files.size(path)>0L)ON_DEVICE else MISSING
                Files.notExists(path,LinkOption.NOFOLLOW_LINKS)&&
                    path.parent?.let{Files.isDirectory(it)&&Files.isReadable(it)}==true->MISSING
                else->UNAVAILABLE
            }
        }

        private fun deviceProvider(app:Context,uri:Uri):SavedVideoEvidence =
            app.contentResolver.query(uri,arrayOf(OpenableColumns.SIZE),null,null,null)?.use{c->
                // Missing access and filtered-out rows are intentionally
                // indistinguishable on Android. Neither authorizes cleanup.
                if(!c.moveToFirst()||c.isNull(0))UNAVAILABLE
                else when{
                    c.getLong(0)>0L->ON_DEVICE
                    c.getLong(0)==0L->MISSING
                    else->UNAVAILABLE
                }
            }?:UNAVAILABLE

        private fun nexus(app:Context,db:VideoDb,id:Long,url:String,lease:Long,uri:Uri):SavedVideoEvidence{
            val sha=uri.lastPathSegment?:return UNAVAILABLE
            if(uri!=NexusLibraryProvider.uriFor(app,sha))return UNAVAILABLE
            val owner=db.readableDatabase.rawQuery("""SELECT publication_request,publication_scope,publication_location,
                    publication_name,publication_destination,publication_folder_id FROM videos
                    WHERE id=? AND url=? AND lease=? AND state='done' AND saved_uri=?""",
                arrayOf(id.toString(),url,lease.toString(),uri.toString())).use{c->
                if(!c.moveToFirst())return UNAVAILABLE
                Owner(c.getString(0),c.getString(1),c.getLong(2),c.getString(3),c.getString(4),c.getLong(5))
            }
            val registry=NexusRegistry(app)
            val item=if(owner.request!=null){
                val scope=owner.scope?:return UNAVAILABLE
                val record=registry.findSourceIdentity(VideoPublication.KIND,scope,owner.request)
                    ?:return UNAVAILABLE
                if(record.locationId!=owner.location||owner.name!=record.displayName||
                    owner.destination.isNullOrBlank()||owner.folder<=0)return UNAVAILABLE
                record
            }else{
                registry.findSourceIdentity("downloader/videos","device",url)
                    ?:return UNAVAILABLE
            }
            if(item.sha256!=sha||item.length<=0L)return UNAVAILABLE
            val local=registry.localPresent(item)&&runCatching{registry.original(item).length()==item.length}.getOrDefault(false)
            val scope=owner.scope
            if(!scope.isNullOrBlank()){
                val receipt=db.videoReceipts().receiptForPublication(uri.toString(),scope,"videos",item.displayName,
                    owner.destination,owner.folder.takeIf{it>0L})
                if(VideoPublication.accepts(receipt,sha,item.length)){
                    val proof=checkNotNull(receipt)
                    val remote=com.azrael.pixivdumpsync.NduSettings.browserForReceipt(app,scope)?.let{
                        registry.remote(it,proof.fsId)
                    }
                    if(remote!=null&&remote.sha256==sha&&remote.length==item.length&&
                        remote.md5.equals(proof.remoteMd5,true))return CLOUD_RECEIPT
                }
            }
            if(local)return ON_DEVICE
            // Older receipts established before scope-bound publication
            // can still have an exact retained, post-readback eviction.
            val evicted=registry.evictedLocation(item)
            if(owner.request==null&&evicted!=null&&evicted.sha256==sha&&evicted.length==item.length&&
                (scope==null||com.azrael.pixivdumpsync.NduSettings.browserForReceipt(app,scope)==evicted.account))return CLOUD_RECEIPT
            return UNAVAILABLE
        }
    }
}
