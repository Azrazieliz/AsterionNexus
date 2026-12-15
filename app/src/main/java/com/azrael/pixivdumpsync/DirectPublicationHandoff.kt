package com.azrael.pixivdumpsync

import android.app.DownloadManager
import android.content.Context
import com.asterion.nexus.NexusCloudPublication
import com.asterion.nexus.NexusLibraryProvider
import com.asterion.nexus.NexusOriginalStore
import com.asterion.nexus.NexusRegistry
import java.io.FileInputStream
import java.io.InterruptedIOException
import java.security.MessageDigest

/**
 * A staged Android transfer is not an upload receipt. Keep the exact local
 * publication handoff until the incoming object can safely be released.
 * The immutable destination is the same Registry reservation / NDU outbox
 * used by the rest of acquisition; no second publication worker.
 */
internal data class DirectPublicationHandoff(
    val location:Long,val sha:String,val length:Long,val sourceSha:String,val sourceLength:Long
){
    init{
        require(location>0&&length>0&&sourceLength>0&&digest.matches(sha)&&digest.matches(sourceSha))
    }
    fun encode()=listOf("v1",location,sha,length,sourceSha,sourceLength).joinToString("|")

    private fun original(app:Context,request:DirectRetryVault.Request):NexusRegistry.Item{
        val registry=NexusRegistry(app)
        val item=checkNotNull(registry.findLocation(location,sha))
        val route=checkNotNull(registry.galleryRouteForLocation(location))
        requireRoute(request,route)
        check(item.sourceKind=="downloader/"+route.category&&item.accountKey==route.accountScope&&
            item.sha256==sha&&item.length==length)
        val format=NexusBookOutputPolicy.required(request.folder)
        if(format!=null&&request.name.endsWith(".pdf",true)){
            check(registry.hasDerivedPdfReceipt(sha,sourceSha,sourceLength,format)){
                "Missing verified conversion receipt"}
        }else check(sha==sourceSha&&length==sourceLength){"Selected original changed"}
        check(NexusCloudPublication.galleryReceiptRecorded(app,request.origin(),sha,length)==true){
            "Verified original retained; exact publication reservation pending"}
        return item
    }

    private fun verifyRetained(app:Context,request:DirectRetryVault.Request):NexusRegistry.Item{
        val item=original(app,request)
        val registry=NexusRegistry(app)
        if(registry.localPresent(item)){
            check(registry.verifyOriginal(item)){"Original could not be reopened"}
            return item
        }
        val route=checkNotNull(registry.galleryRouteForLocation(item.locationId))
        val uri=NexusLibraryProvider.uriFor(app,sha).toString()
        val proof=NduCloudQueue(app).use{it.receiptForPublication(uri,route.accountScope,
            route.category,item.displayName,route.destination)}
        check(NexusCloudPublication.publicationProven(proof,sha,length))
        val accepted=checkNotNull(proof)
        val remote=checkNotNull(registry.remote(route.accountScope,accepted.fsId))
        check(remote.sha256==sha&&remote.length==length&&remote.md5.equals(accepted.remoteMd5,true))
        return item
    }

    /** Never treat an old STAGED flag or an equal byte count as permission
     * to delete a possibly different OS object. A killed cleanup can restart
     * after Android has removed the row but before the claim is settled. */
    fun release(app:Context,manager:DownloadManager,request:DirectRetryVault.Request){
        check(request.staged&&DirectRetryVault.find(app,request.id)==request)
        val exists=checkNotNull(manager.query(DownloadManager.Query().setFilterById(request.id))).use{rows->
            if(!rows.moveToFirst())false else{
                check(rows.getLong(rows.getColumnIndexOrThrow(DownloadManager.COLUMN_ID))==request.id&&
                    rows.getInt(rows.getColumnIndexOrThrow(DownloadManager.COLUMN_STATUS))==DownloadManager.STATUS_SUCCESSFUL)
                true
            }
        }
        if(exists){
            manager.openDownloadedFile(request.id).use{descriptor->
                check(descriptor.statSize==sourceLength)
                val md=MessageDigest.getInstance("SHA-256")
                val buffer=ByteArray(128*1024)
                var total=0L
                FileInputStream("/proc/self/fd/"+descriptor.fd).use{input->
                    while(true){
                        if(Thread.currentThread().isInterrupted||!AppPower.enabled(app))
                            throw InterruptedIOException("Temporary-file cleanup interrupted")
                        val n=input.read(buffer)
                        if(n<0)break
                        check(n>0&&total<=sourceLength-n)
                        total+=n
                        md.update(buffer,0,n)
                    }
                }
                check(total==sourceLength&&md.digest().joinToString(""){"%02x".format(it.toInt() and 255)}==sourceSha)
            }
        }
        val verified=verifyRetained(app,request)
        check(DirectRetryVault.find(app,request.id)==request&&OriginalReceiptState.staged(app,request.id)==this)
        if(exists){
            check(AppPower.enabled(app)&&!Thread.currentThread().isInterrupted)
            check(manager.remove(request.id)==1){"Temporary Android file release unconfirmed"}
        }
        com.asterion.videoflow.DirectTransferIndex(app).use{
            it.libraryHandoff(java.util.UUID.fromString(checkNotNull(request.selection)),verified)
        }
    }

    companion object{
        private val digest=Regex("[0-9a-f]{64}")
        fun decode(text:String):DirectPublicationHandoff?=runCatching{
            val fields=text.split('|',limit=7)
            require(fields.size==6&&fields.first()=="v1")
            DirectPublicationHandoff(fields[1].toLong(),fields[2],fields[3].toLong(),fields[4],fields[5].toLong())
        }.getOrNull()

        private fun requireRoute(request:DirectRetryVault.Request,route:NexusRegistry.GalleryRoute){
            check(route.accountScope==request.uploadScope&&route.category==CloudOriginalRouting.category(request.folder)&&
                route.originKey==NexusOriginalStore.sourceKey(request.origin())&&
                (request.destination==null||request.destination==route.destination)){"Original destination changed"}
        }
        fun reserve(app:Context,request:DirectRetryVault.Request):NexusRegistry.GalleryRoute{
            val account=checkNotNull(request.uploadScope)
            val source=request.origin()
            val category=CloudOriginalRouting.category(request.folder)
            val registry=NexusRegistry(app)
            val route=registry.galleryRoute(source)?:if(request.destination!=null)
                registry.reserveGalleryRoute(source,category,account,NduSettings.validateDirectory(request.destination))
            else checkNotNull(NexusCloudPublication.reserveGalleryRoute(app,category,source,selectedScope=account))
            requireRoute(request,route)
            return route
        }
        fun prepare(app:Context,request:DirectRetryVault.Request,item:NexusRegistry.Item,
                    sourceSha:String,sourceLength:Long)=DirectPublicationHandoff(item.locationId,item.sha256,
            item.length,sourceSha,sourceLength).also{it.original(app,request)}
    }
}
