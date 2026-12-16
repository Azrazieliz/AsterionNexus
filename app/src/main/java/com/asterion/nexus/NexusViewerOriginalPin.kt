package com.asterion.nexus

import com.openlocal.office.core.FgCloudRevision
import org.json.JSONObject
import java.io.IOException
import java.util.Locale

/** One viewer selection, not a path cache. A legacy document may acquire a
 * revision on its first authorized lookup. A retry may never replace it. */
internal class NexusViewerOriginalPin {
    class Bound(
        val account: String,
        val revision: FgCloudRevision.Selection,
        val md5: String
    ) {
        val hasChecksum get() = md5.isNotEmpty()

        /** Keep the original selection as the retry witness, but never drop
         * an observed checksum when a proxy, range or fresh URL is opened. */
        fun deferredRevision(): FgCloudRevision.Selection =
            if (!hasChecksum || revision.md5 != null) revision
            else FgCloudRevision.Selection(revision.path, revision.objectId, revision.size, revision.modified, md5)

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

    @Synchronized
    fun bind(
        scope: String, path: String, hint: Long, requested: FgCloudRevision.Selection?, row: JSONObject
    ): Bound {
        val id = row.optString("fs_id").toLongOrNull() ?: -1L
        val size = row.optString("size").toLongOrNull() ?: -1L
        val seconds = row.optString("server_mtime").toLongOrNull() ?: -1L
        val modified = FgCloudRevision.fromProviderSeconds(seconds)
        if (scope.isBlank() || !path.startsWith("/") || row.optString("path") != path ||
            row.optString("isdir") != "0" || id <= 0 || size <= 0 || modified <= 0 ||
            (hint >= 0 && size != hint))
            throw IOException("Selected original has no matching file revision")

        val checksum = if (row.isNull("md5")) "" else (row.opt("md5") as? String)?.lowercase(Locale.ROOT)
            ?: throw IOException("Original image checksum is invalid")
        if (checksum.isNotEmpty() && !checksum.matches(Regex("[0-9a-f]{32}")))
            throw IOException("Original image checksum is invalid")

        // Never replace an explicit URI pin with today's same-length file.
        requested?.requireDetails(row)
        val previous = bound
        if (previous != null) {
            previous.revision.requireDetails(row)
            previous.requireSame(scope, checksum)
            return previous
        }
        val selection = requested ?: FgCloudRevision.Selection(path, id, size, modified)
        selection.requireDetails(row)
        return Bound(scope, selection, checksum).also { bound = it }
    }
}
