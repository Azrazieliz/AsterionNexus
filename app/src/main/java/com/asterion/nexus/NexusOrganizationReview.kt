package com.asterion.nexus

import android.content.Context
import android.net.Uri
import com.azrael.pixivdumpsync.AppPower
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import org.json.JSONObject

/** Review is a notice, never a grant to operate on a path. */
internal object NexusOrganizationReview {
    fun observed(row: JSONObject): FgCloudRevision.Selection? {
        val path = row.opt("path") as? String ?: return null
        val id = FgCloudRevision.number(row, "fs_id", -1L)
        val size = FgCloudRevision.number(row, "size", -1L)
        val modified = FgCloudRevision.fromProviderSeconds(FgCloudRevision.number(row, "server_mtime", -1L))
        if (!path.startsWith("/") || id <= 0L || size <= 0L || modified <= 0L ||
            FgCloudRevision.number(row, "isdir", -1L) != 0L) return null
        val parent=path.substringBeforeLast('/').ifEmpty{"/"}
        if(runCatching{NexusCloudOperations.target(parent,path.substringAfterLast('/'))}.getOrNull()!=path)return null
        val raw = row.opt("md5")
        val checksum = if (row.isNull("md5") || raw == "") null
            else FgCloudRevision.checksum(raw as? String) ?: return null
        return FgCloudRevision.Selection(path, id, size, modified, checksum)
    }

    private fun checkCard(c:Context, row:NexusRegistry.OrganizationReview):FgTeraboxClient {
        check(NexusRegistry(c).pendingOrganizationReview(row)) { "The review changed. Refresh this list." }
        return FgTeraboxClient.forScope(c, row.account()).also { it.requireScope(row.account()) }
    }

    /** Recheck legacy notices through an exact, fresh folder listing and
     * independent file metadata. The next action still needs a new tap. */
    fun recheck(c:Context, row:NexusRegistry.OrganizationReview) {
        val ticket = AppPower.ticket()
        fun stopped() = !AppPower.current(c, ticket) || Thread.currentThread().isInterrupted
        check(!stopped())
        val client = checkCard(c, row)
        val parent = row.path().substringBeforeLast('/').ifEmpty { "/" }
        var listing:FgCloudRevision.Selection? = null
        NexusOrganizationListing.walk(c,client,row.account(),parent,::stopped,refresh=true){_,entry->
            if(entry.path==row.path()){
                check(!entry.folder && entry.id==row.fsId())
                listing = observed(entry.raw)
            }
        }
        val pin = checkNotNull(listing)
        check(pin.size == row.bytes() && !stopped())
        val fresh = client.selectedFileDetails(row.path())
        pin.requireDetails(fresh)
        row.selected()?.requireDetails(fresh)
        val verified = checkNotNull(observed(fresh))
        client.requireScope(row.account())
        check(!stopped() && NexusRegistry(c).bindOrganizationReview(row, verified))
    }

    fun open(c:Context,row:NexusRegistry.OrganizationReview):Uri {
        val ticket = AppPower.ticket()
        check(AppPower.current(c, ticket))
        val pin = checkNotNull(row.selected())
        val client = checkCard(c, row)
        val details = client.selectedFileDetails(row.path())
        pin.requireDetails(details)
        val verified = checkNotNull(observed(details))
        check(AppPower.current(c,ticket) && !Thread.currentThread().isInterrupted &&
            NexusRegistry(c).pendingOrganizationReview(row))
        client.requireScope(row.account())
        return FgTeraboxDocumentsProvider.uriForAccountSelection(row.account(),verified)
    }

    fun dismiss(c:Context,row:NexusRegistry.OrganizationReview) {
        checkCard(c,row)
        check(!Thread.currentThread().isInterrupted && NexusRegistry(c).dismissOrganizationReview(row))
    }
}
