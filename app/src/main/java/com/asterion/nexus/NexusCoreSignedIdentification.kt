package com.asterion.nexus

import android.content.Context
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import com.ailm.android.runtime.StandaloneRuntime
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import java.io.File
import java.io.FileOutputStream

/** The ordinary Identify action from Core's selected artwork. The staged
 * original comes from that selection, never from a task package or preview. */
internal object NexusCoreSignedIdentification {
    fun observe(c: Context, selected: NexusArtworkAnalysis.Selection, signal: CancellationSignal):
            NexusIdentificationEvidence.SavedObservation {
        fun active() {
            signal.throwIfCanceled()
            if (Thread.currentThread().isInterrupted) throw OperationCanceledException()
        }
        fun current() {
            active()
            check(selected.pin.matchesRevision(StandaloneRuntime.nexusRatingSource(selected.id))) {
                "The artwork changed. Reopen its metadata."
            }
        }
        current()
        val producer = try {
            NexusControlAssetWork.general(c, "E08")
        } catch (missing: IllegalStateException) {
            active()
            throw IllegalStateException("No approved general E08 Identification edition is available.", missing)
        }
        val maximum = NexusIdentificationEvidence.verifyCoreProducer(c, producer, signal, ::current)
        val bytes = selected.pin.bytes ?: error("The selected original's size is unavailable.")
        require(bytes in 1..maximum) { "The exact original exceeds this E08 edition's signed input limit." }
        val cache = c.cacheDir.canonicalFile
        val source = Uri.parse(selected.pin.uri)
        val scoped = selected.pin.account != null || source.scheme.equals("terabox", ignoreCase = true) ||
            source.authority in setOf(FgTeraboxDocumentsProvider.AUTHORITY, "com.openlocal.office.terabox.documents")
        val file = File.createTempFile("core-identify-", ".pending", cache)
        try {
            current()
            val opened = if (scoped) {
                val remote = selected.remote ?: error("Reconnect the original's saved Library account.")
                check(selected.pin.account == remote.account && selected.pin.path == remote.path &&
                    selected.pin.remoteId == remote.fsId && selected.pin.checksum == remote.md5 &&
                    bytes == remote.bytes && source.authority == FgTeraboxDocumentsProvider.AUTHORITY) {
                    "Reopen the original in its saved Library account."
                }
                NexusCloudIdentity.openForAnalysis(c, selected.id, source)
            } else c.contentResolver.openInputStream(source)
                ?: error("The exact selected original is unavailable.")
            val copied = opened.use { input -> FileOutputStream(file).use { output ->
                val snapshot = NexusIdentificationOriginal.copy(input, output, bytes, ::active) { at, count ->
                    if (at % (4L shl 20) < count || at == 0L) {
                        current()
                        require(NexusPhoneBudget.spendable(cache) >= minOf(bytes - at, 4L shl 20)) {
                            "Not enough private storage to verify the exact original."
                        }
                    }
                }
                output.fd.sync()
                snapshot
            } }
            val digest = NexusCorpusProtocol.hex(copied.digest)
            val live = StandaloneRuntime.nexusRatingSource(selected.id)
            require(copied.size == bytes && file.length() == bytes && selected.pin.matchesRevision(live) &&
                (live?.sha256 == null || live.sha256 == digest)) { "The original bytes changed. Reopen its metadata." }
            val shape = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            BitmapFactory.decodeFile(file.path, shape)
            val mime = shape.outMimeType
            require(shape.outWidth > 0 && shape.outHeight > 0 && mime in setOf("image/png", "image/jpeg", "image/webp")) {
                "The exact original is not a supported PNG, JPEG or WebP."
            }
            current()
            val result = NexusIdentificationEvidence.observeExact(c, producer, file,
                NexusCoreAnalysisContract.Original(digest, bytes, checkNotNull(mime)), signal, ::current)
                ?: error("No unique approved signed K01 task matches this exact original. Identity was not inferred.")
            current()
            check(result.producerSha == producer.sha && result.sourceSha == digest &&
                result.observation.output.producer == producer.sha)
            // This evidence lives in E08 Results and never overwrites Core
            // tags, ratings, organization or the background pass cursor.
            return result.observation
        } finally {
            file.delete()
        }
    }
}
