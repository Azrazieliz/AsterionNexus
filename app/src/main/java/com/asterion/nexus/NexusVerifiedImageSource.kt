package com.asterion.nexus

import android.content.Context
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException

/** Bind bytes to the owner's selected object, never to a path or a digest
 * alias. No preview, registry write, re-pin or permission upgrade here. */
internal class NexusVerifiedImageSource(
    context: Context,
    private val client: FgTeraboxClient,
    private val selected: NexusViewerOriginalPin.Bound
) {
    private val registry = NexusRegistry(context)
    private val scope = selected.account
    private val revision = selected.revision.let { version ->
        if (version.md5 != null || !selected.hasChecksum) version
        else FgCloudRevision.Selection(version.path, version.objectId, version.size, version.modified, selected.md5)
    }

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

    fun open(whole: Boolean, byParts: Boolean = false, analysis: Boolean = false,
             confirm: () -> Unit): InputStream {
        active()
        if (byParts && (!selected.hasChecksum || whole)) throw IOException("Missing recovery checksum")
        val row = retained
        if (row != null && !NexusOfflinePins.same(row, receipt()))
            throw IOException("The verified image location changed. Reopen the folder.")
        val local = if (!byParts && row != null && row.pinned && (!whole || analysis))
            registry.pinnedOriginal(row)?.takeIf { it.length == revision.size && it.sha256 == row.sha256 }
        else null
        fun confirmReceipt() {
            if (row != null && !NexusOfflinePins.same(row, receipt()))
                throw IOException("The verified image location changed. Reopen the folder.")
            if (local != null && registry.pinnedOriginal(row)?.locationId != local.locationId)
                throw IOException("The selected offline original changed. Reopen the folder.")
        }
        active()
        val raw = when {
            local != null -> registry.original(local).inputStream()
            byParts -> NexusImageRead.ranges(revision.size, ::active) { position, count ->
                client.readOriginalVerificationRange(revision, position, count)
            }
            whole -> client.openCompleteVerificationStream(revision.path, revision)
            else -> client.openVerificationStream(revision.path, revision.size, revision)
        }
        try {
            return NexusImageRead.checked(raw, revision.size, selected.md5, row?.sha256, ::active, {
                confirm()
                confirmReceipt()
            }) { error ->
                if (analysis) com.ailm.android.runtime.ArtworkOriginalIntegrityException(error) else error
            }
        } catch (failure: Throwable) {
            try { raw.close() } catch (cleanup: Throwable) { failure.addSuppressed(cleanup) }
            throw failure
        }
    }
}
