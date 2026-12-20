package com.asterion.nexus

import android.content.Context
import android.net.Uri
import com.asterion.videoflow.DirectTransferIndex
import com.azrael.galleryflow.DownloadResult

/** The gallery/outbox protocol uses a content URI. A Direct selection
 * needs the exact Library location too: two different ordered originals
 * can have identical bytes but different names or publication rights. */
internal object NexusDirectOriginal {
    fun bind(context:Context,source:String,account:String,result:DownloadResult):DownloadResult{
        val registry=NexusRegistry(context)
        val route=checkNotNull(registry.galleryRoute(source))
        check(route.accountScope==account&&result.bytes>0)
        val item=checkNotNull(registry.findSourceIdentity("downloader/"+route.category,account,source))
        check(item.sha256==result.sha256&&item.length==result.bytes&&
            item.displayName==result.filename&&item.mime==result.mimeType)
        val uri=NexusLibraryProvider.uriForItem(context,item).toString()
        check(result.contentUri==NexusLibraryProvider.uriFor(context,item.sha256).toString()||result.contentUri==uri)
        check(NexusCloudPublication.galleryReceiptRecorded(context,source,item.sha256,item.length)==true)
        return result.copy(contentUri=uri)
    }

    fun selected(context:Context,origin:String?,raw:String?,bytes:Long):NexusRegistry.Item{
        val uri=Uri.parse(checkNotNull(raw))
        check(bytes>0&&uri.getQueryParameter("location")!=null)
        val item=NexusLibraryProvider.selectedOriginal(context,uri)
        check(item.length==bytes&&uri==NexusLibraryProvider.uriForItem(context,item))
        if(origin!=null)check(NexusRegistry(context).galleryRouteForLocation(item.locationId)?.originKey==origin)
        return item
    }

    /** Recheck the exact attempt and slot both before and after opening.
     * Never turn a short-lived access failure into a publisher retry. */
    fun evidence(context:Context,record:DirectTransferIndex.Record,
                 slot:DirectTransferIndex.Member?=null):NexusSavedOriginal.Evidence{
        DirectTransferIndex(context).use{index->
            if(slot==null){
                check(record.phase=="DONE"&&!index.pending(record.root)&&!index.hasMembers(record.root)&&
                    index.exact(record.id)==record)
            }else check(index.members(record).getOrNull(slot.ordinal-1)==slot)
        }
        val item=if(slot==null)selected(context,null,record.uri,record.received)
            else selected(context,slot.origin,slot.uri,slot.bytes)
        val registry=NexusRegistry(context)
        val route=registry.galleryRouteForLocation(item.locationId)
        val reservation=when{
            route!=null->NexusSavedOriginal.Reservation(route.accountScope,route.category,route.destination,route.folderObject,
                route.folderObject?.let{item.locationId})
            item.sourceKind=="downloader-direct"&&item.mime.startsWith("video/")&&
                item.accountKey.matches(Regex("[0-9a-f-]{36}"))->
                NexusSavedOriginal.Reservation(item.accountKey,"videos")
            // A device-only/legacy receipt is not a grant over a cloud alias.
            else->return if(registry.localPresent(item))
                NexusSavedOriginal.Evidence(NexusSavedOriginal.State.ON_DEVICE,
                    NexusSavedOriginal.Local(NexusLibraryProvider.uriForLocalReceipt(context,item),item.length))
                else NexusSavedOriginal.unavailable
        }
        return NexusSavedOriginal.registered(context,registry,item,item.sha256,item.length,reservation)
    }
}
