package com.asterion.nexus

import android.content.Context
import android.net.Uri
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import java.io.IOException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Ordinary cloud archive inventory reads actual selected ranges. Directory
 * inspection does not certify every packed member or authorize extraction.
 * The authenticated source's account, object ID, path, length, clock and
 * checksum are qualified before and after the roster is opened.
 */
internal object NexusArchiveInspectionSource {
    @JvmStatic fun cloudDirectory(c:Context,uri:Uri,stop:AtomicBoolean):NexusArchiveSession.Plan?{
        NexusArchiveSource.checkpoint(stop)
        val registered=if(NexusArchiveOperation.available(c,uri)&&!NexusLibraryProvider.retainedPin(c,uri))
            NexusLibraryProvider.selectedOriginal(c,uri).takeIf{it.sourceKind=="cloud-verified"}else null
        val remote=registered?.let{NexusRegistry(c).exactVerifiedCloudLocation(it)
            ?:throw IOException("Verified archive location unavailable")}
        if(remote==null&&uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY)return null
        val source=if(remote==null)uri else {
            val client=FgTeraboxClient.forScope(c,remote.account)
            val details=NexusCloudOperations.exactFileDetails(client,remote.account,remote.path)
            val selected=NexusViewerOriginalPin().bind(remote.account,remote.path,remote.length,null,details)
            selected.requireRetained(remote.account,remote.path,remote.fsId,remote.length,remote.md5)
            FgTeraboxDocumentsProvider.uriForAccountSelection(remote.account,selected.qualifiedRevision())
        }
        val file=FgTeraboxDocumentsProvider.scopedFile(source)
        val client=FgTeraboxClient.forScope(c,file.scope)
        val metadata=NexusCloudOperations.exactFileDetails(client,file.scope,file.path)
        val selected=NexusViewerOriginalPin().bind(file.scope,file.path,file.size,FgTeraboxDocumentsProvider.revisionForUri(source),metadata)
        require(selected.hasChecksum){"Exact archive revision has no checksum"}
        val revision=selected.qualifiedRevision()
        val channel=NexusRarBook.inspectionChannel(client,file,revision,stop::get)
        val plan=NexusArchiveSession.inspectRanges(channel,file.size,stop::get)
        NexusArchiveSource.checkpoint(stop)
        revision.requireDetails(NexusCloudOperations.exactFileDetails(client,file.scope,file.path))
        client.requireScope(file.scope)
        if(registered!=null){
            val current=NexusLibraryProvider.selectedOriginal(c,uri)
            check(current.locationId==registered.locationId&&current.sha256==registered.sha256&&
                current.accountKey==registered.accountKey&&current.length==registered.length){"Archive location changed"}
        }
        return plan
    }
}
