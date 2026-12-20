package com.azrael.pixivdumpsync

import com.openlocal.office.core.FgCloudRevision
import java.io.IOException
import org.json.JSONObject

/** A server import's task receipt is not a reusable path grant. Bind the
 * publisher's exact object to the browser's observation before a range read. */
internal object NduRemoteImportProof {
    fun pin(receipt:NduRemoteReceipt,browser:JSONObject):FgCloudRevision.Selection {
        val seconds=receipt.remoteModifiedSeconds.takeIf{it>0}
            ?:FgCloudRevision.number(browser,"server_mtime",0)
        val digest=FgCloudRevision.checksum(receipt.remoteMd5)
            ?:FgCloudRevision.checksum(browser.opt("md5") as? String)
        val revision=selection(receipt.path,receipt.size,receipt.fsId,seconds,digest)
            ?:throw IOException("Imported original has no complete TeraBox revision")
        revision.requireDetails(browser)
        return revision
    }

    /** Evidence can strengthen after the range check. Only the same pinned
     * object may contribute a digest; never erase or replace a prior digest. */
    fun confirm(selection:FgCloudRevision.Selection,browser:JSONObject):FgCloudRevision.Selection{
        selection.requireDetails(browser)
        return selection.withObservedChecksum(FgCloudRevision.checksum(browser.opt("md5") as? String))
    }

    /** Legacy history is not migrated into a fabricated browser grant. */
    fun retained(browser:String?,savedBrowser:String?,path:String?,size:Long,fsId:Long,
                 seconds:Long,checksum:String?):FgCloudRevision.Selection? =
        if(browser.isNullOrBlank()||browser!=savedBrowser) null
        else selection(path,size,fsId,seconds,checksum)

    private fun selection(path:String?,size:Long,fsId:Long,seconds:Long,checksum:String?):FgCloudRevision.Selection? {
        val modified=FgCloudRevision.fromProviderSeconds(seconds)
        if(path==null||!path.startsWith("/")||size<=0||fsId<=0||modified<=0)return null
        val digest=FgCloudRevision.checksum(checksum)
        if(checksum!=null&&digest==null)return null
        return FgCloudRevision.Selection(path,fsId,size,modified,digest)
    }
}
