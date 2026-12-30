package com.asterion.nexus

import android.content.Context
import com.openlocal.office.core.FgTeraboxClient
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException

/** Bind bytes to the owner's selected object, never to a path or a digest
 * alias. No preview, registry write, re-pin or permission upgrade here. */
internal class NexusVerifiedImageSource(
    private val context: Context,
    private val client: FgTeraboxClient,
    private val selected: NexusViewerOriginalPin.Bound
) {
    private val registry = NexusRegistry(context)
    private val scope = selected.account
    private val revision = selected.qualifiedRevision()

    private fun active() {
        if (Thread.currentThread().isInterrupted) throw InterruptedIOException("Original read interrupted")
        client.requireScope(scope)
    }

    private fun receipt(): NexusRegistry.RemoteLocation? {
        if (!selected.hasChecksum) return null
        val row = registry.remote(scope, revision.objectId) ?: return null
        if (row.path != revision.path || row.length != revision.size || row.md5 != selected.md5 ||
            row.account != scope || row.fsId != revision.objectId || row.verifiedAt <= 0 ||
            !row.sha256.matches(Regex("[0-9a-f]{64}"))) return null
        return row.takeIf { it.pinned || registry.hasVerifiedCloudLocation(it) }
    }

    private val retained = receipt()

    // Core and the viewer can verify the same object concurrently. A newer
    // verification timestamp (or a change in pin ownership for a remote read)
    // is not a different object. Still require the exact byte commitment.
    private fun sameOriginal(before:NexusRegistry.RemoteLocation,after:NexusRegistry.RemoteLocation?):Boolean =
        after!=null&&before.account==after.account&&before.fsId==after.fsId&&before.path==after.path&&
            before.length==after.length&&before.md5==after.md5&&before.sha256==after.sha256

    fun open(whole: Boolean, byParts: Boolean = false, analysis: Boolean = false,
             verifiedRemoteSha: ((String)->Unit)?=null,
             verifiedRemoteEof: (() -> Unit)?=null,
             confirm: () -> Unit): InputStream {
        active()
        if (byParts && (!selected.hasChecksum || whole)) throw IOException("Missing recovery checksum")
        val row = retained
        val liveReceipt=receipt()
        if (row != null && !sameOriginal(row, liveReceipt))
            throw IOException("The verified image location changed. Reopen the folder.")
        val local = if (!byParts && row != null && liveReceipt?.pinned==true && (!whole || analysis))
            registry.pinnedOriginal(liveReceipt)?.takeIf { it.length == revision.size && it.sha256 == row.sha256 }
        else null
        fun confirmReceipt() {
            if (row != null && !sameOriginal(row, receipt()))
                throw IOException("The verified image location changed. Reopen the folder.")
            if (local != null) {
                val live=receipt()
                if(live?.pinned!=true||registry.pinnedOriginal(live)?.locationId!=local.locationId)
                    throw IOException("The selected local original changed. Reopen the folder.")
            }
        }
        active()
        val use=com.openlocal.office.core.FgActiveOriginalUse.read(context,scope,revision.path,revision.objectId)
        val raw = try{when {
            local != null -> registry.original(local).inputStream()
            byParts -> NexusImageRead.ranges(revision.size, ::active) { position, count ->
                client.readOriginalVerificationRange(revision, position, count)
            }
            whole -> client.openCompleteVerificationStream(revision.path, revision)
            else -> client.openVerificationStream(revision.path, revision.size, revision)
        }}catch(failure:Throwable){use.close();throw failure}
        try {
            val checked=NexusImageRead.checked(raw, revision.size, selected.md5, row?.sha256, ::active, {
                confirm()
                confirmReceipt()
                if(local==null&&selected.hasChecksum)verifiedRemoteEof?.invoke()
            },verifiedSha=verifiedRemoteSha?.takeIf{local==null&&selected.hasChecksum}) { error ->
                if (analysis) com.ailm.android.runtime.ArtworkOriginalIntegrityException(error) else error
            }
            return object:java.io.FilterInputStream(checked){
                override fun close(){try{super.close()}finally{use.close()}}
            }
        } catch (failure: Throwable) {
            try { raw.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            finally{use.close()}
            throw failure
        }
    }
}
