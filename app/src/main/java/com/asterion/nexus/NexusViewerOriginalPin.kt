package com.asterion.nexus

import com.openlocal.office.core.FgCloudRevision
import org.json.JSONObject
import java.io.IOException

/** One viewer selection, not a path cache. A legacy document may acquire a
 * revision on its first authorized lookup. A retry may never replace it. */
internal class NexusViewerOriginalPin {
    class Bound(
        val account: String,
        val revision: FgCloudRevision.Selection,
        val md5: String
    ) {
        val hasChecksum get() = md5.isNotEmpty()
        fun qualifiedRevision()=revision.withObservedChecksum(md5.ifEmpty{null})

        fun verifyDigest(digest: ByteArray) {
            if (hasChecksum && digest.joinToString("") { "%02x".format(it.toInt() and 255) } != md5)
                throw NexusCloudReadback.ChecksumMismatch("Original image checksum mismatch")
        }

        /** A Library readback receipt includes a content checksum and an
         * exact object, not just the current file at a path. Missing checksum
         * must never downgrade a retained selection into a listing-only one. */
        fun requireRetained(scope:String, path:String, objectId:Long, length:Long, checksum:String) {
            requireSame(scope, checksum)
            if (!hasChecksum || revision.path != path || revision.objectId != objectId || revision.size != length)
                throw IOException("The verified cloud copy changed; reopen its details")
        }

        fun requireSame(scope: String, checksum: String) {
            if (scope != account || checksum != md5)
                throw IOException("Selected cloud original changed; reopen the folder")
        }
    }

    private var bound: Bound? = null
    @Synchronized fun hasBoundChecksum() = bound?.hasChecksum == true
    private var device: NexusDeviceDisplayPin? = null
    private var document: String? = null

    /** Rotation and retry must not replace the first observed device
     * revision. A partial listing never upgrades to durable evidence here. */
    @Synchronized
    fun confirmDevice(address:String,listing:NexusObservedDeviceImage?,size:Long?,modified:Long?){
        if(document!=null && document!=address)throw IOException("Selected device document changed")
        val pin=device?:NexusDeviceDisplayPin(listing).also{device=it;document=address}
        if(!pin.admit(size,modified))throw IOException("Selected device original changed. Reopen the folder.")
    }

    @JvmOverloads @Synchronized
    fun bind(
        scope: String, path: String, hint: Long, requested: FgCloudRevision.Selection?, row: JSONObject, readRelocation:Boolean=false
    ): Bound {
        val id = row.optString("fs_id").toLongOrNull() ?: -1L
        val size = row.optString("size").toLongOrNull() ?: -1L
        val seconds = row.optString("server_mtime").toLongOrNull() ?: -1L
        val modified = FgCloudRevision.fromProviderSeconds(seconds)
        if (scope.isBlank() || !path.startsWith("/") || row.optString("path") != path ||
            row.optString("isdir") != "0" || id <= 0 || size <= 0 || modified <= 0 ||
            (hint >= 0 && size != hint))
            throw IOException("Selected original has no matching file revision")

        val checksum = FgCloudRevision.checksum(row.opt("md5") as? String).orEmpty()

        // Never replace an explicit URI pin with today's same-length file.
        requested?.requireDetails(row)
        val previous = bound
        if (previous != null) {
            if(readRelocation&&requested!=null&&previous.hasChecksum&&requested.md5==previous.md5&&checksum==previous.md5&&
                scope==previous.account&&requested.objectId==previous.revision.objectId&&requested.size==previous.revision.size&&
                (requested.path!=previous.revision.path||requested.modified!=previous.revision.modified)){
                // Only a read caller whose exact local candidate was just
                // fenced by live metadata may follow this same byte identity.
                return Bound(scope,requested,previous.md5).also{bound=it}
            }
            previous.revision.requireDetails(row)
            if(!previous.hasChecksum&&checksum.isNotEmpty()&&scope==previous.account){
                // First genuine checksum observation for the unchanged
                // exact object and clock strengthens, never replaces, its pin.
                return Bound(scope,previous.revision.withObservedChecksum(checksum),checksum).also{bound=it}
            }
            previous.requireSame(scope, checksum)
            return previous
        }
        val selection = requested ?: FgCloudRevision.Selection(path, id, size, modified)
        selection.requireDetails(row)
        return Bound(scope, selection, checksum).also { bound = it }
    }
}
