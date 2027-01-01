package com.asterion.nexus

import android.content.Context
import android.net.Uri
import com.openlocal.office.core.FgDownloadNetwork
import com.openlocal.office.core.FgPermanentStorage
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider

/** The UI uses the same durable receipt as the publication pipeline; it
 * never converts a same-name or merely present remote file to a saved work. */
internal object NexusDownloadV11Library {
    data class Opened(val uri:Uri,val mime:String,val name:String)
    data class Folder(val path:String,val name:String)
    data class FolderPage(val entries:List<Folder>,val more:Boolean)
    // These are Download's own remote metadata operations, not ordinary
    // Gallery browsing. Keep every provider call inside its authenticated
    // acquisition lease, including the final exact location check.
    fun folderPage(c:Context,path:String,page:Int):FolderPage=FgDownloadNetwork.begin(c).use{network->
        val owner=FgPermanentStorage.checked(c)?.takeUnless{it.expired}?:error("Library connection unavailable")
        val cloud=FgTeraboxClient.forScope(c,owner.browser)
        val row=cloud.listCloudFolders(path,page)
        require(FgPermanentStorage.checked(c)?.browser==owner.browser&&row.getString("path")==path)
        val folders=row.getJSONArray("folders")
        network.checkCurrent()
        FolderPage((0 until folders.length()).map{i->
            val entry=folders.getJSONObject(i)
            Folder(entry.getString("path"),entry.getString("name"))
        },row.getBoolean("hasMore"))
    }
    fun bindFolder(c:Context,module:String,path:String):NexusDownloadV11Store.Destination=FgDownloadNetwork.begin(c).use{network->
        val owner=FgPermanentStorage.checked(c)?.takeUnless{it.expired}?:error("Library connection unavailable")
        val cloud=FgTeraboxClient.forScope(c,owner.browser)
        val (selected,id)=NexusPublicationFolders.requireIdentity(cloud,owner.browser,path)
        require(FgPermanentStorage.checked(c)?.browser==owner.browser&&id>0)
        val destination=NexusDownloadV11Store.Destination(owner.browser,selected,id)
        network.checkCurrent()
        NexusDownloadV11Store(c).use{it.putDestination(module,"default",destination)}
        destination
    }
    fun outputs(c:Context,work:NexusDownloadV11Contract.Work):List<NexusDownloadV11Contract.Receipt>{
        return NexusDownloadV11Store(c).use{store->
            work.members.flatMap{store.memberReceipts(work.id,it.id)}.distinctBy{it.account to it.remoteId}
        }
    }
    fun open(c:Context,receipt:NexusDownloadV11Contract.Receipt,stop:()->Boolean):Opened=FgDownloadNetwork.begin(c).use{network->
        // Verify's nested lease retains this same epoch. Its successful
        // return cannot be followed by an unguarded provider lookup.
        require(NexusDownloadV11Publication.verify(c,receipt,stop)){"Saved original no longer matches the Library"}
        val registered=NexusRegistry(c).remote(receipt.account,receipt.remoteId)?:error("Verified Library original unavailable")
        require(registered.sha256==receipt.sha256&&registered.length==receipt.bytes&&registered.md5.equals(receipt.checksum,true))
        val cloud=FgTeraboxClient.forScope(c,receipt.account)
        val row=cloud.selectedFileMetadata(registered.path)
        val bound=NexusViewerOriginalPin().bind(receipt.account,registered.path,receipt.bytes,null,row)
        bound.requireRetained(receipt.account,registered.path,receipt.remoteId,receipt.bytes,receipt.checksum)
        if(stop())throw InterruptedException()
        val name=registered.path.substringAfterLast('/')
        val type=NexusFileOpen.resolveMime(android.webkit.MimeTypeMap.getSingleton().getMimeTypeFromExtension(name.substringAfterLast('.',"").lowercase()),name)
            ?: "application/octet-stream"
        val uri=FgTeraboxDocumentsProvider.uriForAccountSelection(receipt.account,bound.qualifiedRevision())
        network.checkCurrent()
        // URI now identifies the original in ordinary Gallery. Reading an
        // already-owned Library file is not acquisition; the viewer retains
        // its normal independent Gallery transport.
        Opened(uri,type,name)
    }
}
