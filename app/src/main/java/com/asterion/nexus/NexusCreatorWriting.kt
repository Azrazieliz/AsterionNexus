package com.asterion.nexus

import android.content.Context
import android.content.pm.ApplicationInfo
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import org.json.JSONObject
import java.util.Collections

/** Distinct foreground E07 authorization. A legacy component task is not a
 * source of consent; it can never reach this entry by resuming its journal. */
internal object NexusCreatorWriting {
    class Invalid(reason: String) : IllegalArgumentException(reason)

    class Selection internal constructor(originals: List<Uri>, val boundaries: String,
                                         inspected: NexusWritingIntake.Pin) {
        val originals: List<Uri> = Collections.unmodifiableList(originals.toList())
        val hashes: List<String> = Collections.unmodifiableList(inspected.hashes.toList())
        val job = inspected.job
        val records = inspected.records
        val binding = inspected.binding
        val maximumStorageBytes = inspected.maximumStorageBytes
        internal val pin = inspected.copy(hashes = hashes)
    }

    private const val STORAGE = "com.android.externalstorage.documents"
    private val volume = Regex("primary|[A-Fa-f0-9]{4}-[A-Fa-f0-9]{4}|[A-Fa-f0-9]{8}(?:-[A-Fa-f0-9]{4}){3}-[A-Fa-f0-9]{12}")

    internal fun localDocumentId(id: String): Boolean {
        val path = id.substringAfter(':', "")
        return id.length <= 2048 && volume.matches(id.substringBefore(':')) &&
            path.none { it.isISOControl() || it == '\\' || it == ':' } &&
            path.split('/').none { it.isBlank() || it == "." || it == ".." }
    }

    /** EXTRA_LOCAL_ONLY is advisory. Reject tree, cloud and partner
     * providers before requesting or using any durable grant. */
    fun local(c: Context, uri: Uri): Boolean {
        if (uri.scheme != "content" || uri.encodedAuthority != STORAGE || uri.toString().length > 8192 ||
            uri.query != null || uri.fragment != null || uri.pathSegments.size != 2 ||
            uri.pathSegments.first() != "document") return false
        val provider = c.packageManager.resolveContentProvider(STORAGE, 0) ?: return false
        val flags = provider.applicationInfo?.flags ?: return false
        val id = uri.pathSegments.last()
        return provider.packageName == "com.android.externalstorage" &&
            flags and (ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP) != 0 &&
            localDocumentId(id) && DocumentsContract.buildDocumentUri(STORAGE, id) == uri
    }

    private fun read(c: Context, originals: List<Uri>, signal: CancellationSignal): List<NexusCreatorEvidence.Source> {
        if (originals.size != 4 || originals.toSet().size != 4 || originals.any { !local(c, it) })
            throw Invalid("Choose four different local documents from device storage.")
        return originals.map {
            signal.throwIfCanceled()
            NexusCreatorEvidence.read(c, it, signal, motion = false,
                remaining = NexusWritingIntake.MAX_ORIGINAL.toLong(), acquire = true)
        }
    }

    /** Inspect exact bytes for the confirmation screen. No journal, signing
     * key, native call or background task is created by inspection. */
    fun inspect(c: Context, originals: List<Uri>, boundaries: String, signal: CancellationSignal,
                maximumStorageBytes:Long=NexusCreatorSpans.LEGACY_BYTES): Selection {
        NexusWritingIntake.boundary(boundaries)
        val selected = originals.toList()
        val raw = read(c, selected, signal).map { checkNotNull(it.sample) }
        val pin = NexusWritingIntake.inspect(selected.map { it.toString() }, raw, boundaries,maximumStorageBytes)
        NexusCreatorSpans.admit(c.noBackupFilesDir.canonicalFile,pin.job,maximumStorageBytes)
        signal.throwIfCanceled()
        return Selection(selected, boundaries, pin)
    }

    private fun graphs(c: Context): ByteArray = c.assets.open(NexusWritingIntake.ASSET).use { input ->
        val bytes = ByteArray(206752)
        java.io.DataInputStream(input).readFully(bytes)
        require(input.read() == -1)
        bytes
    }

    /** Explicit confirmation only. Input access, content and native lineage
     * all remain distinct from separate first-file signing authority. */
    fun run(c: Context, selection: Selection, signal: CancellationSignal, progress: (String) -> Unit): JSONObject {
        return NexusIntegratedExecutables.learningLease(c,"E07") {
            NexusIntegratedExecutables.learning(c,"E07",selection.job,"running","Learning from approved Writing originals")
            try {
                val result=NexusPhoneBudget.exclusive(c,signal){advance(c,selection,signal,progress)}
                NexusIntegratedExecutables.learning(c,"E07",selection.job,
                    if(result.getBoolean("complete"))"learned" else "paused",
                    if(result.getBoolean("complete"))"Learned checkpoint retained" else "Paused at a signed checkpoint",result)
                if(result.getBoolean("complete"))NexusIntegratedLearning.completed(c,"E07",signal)
                result
            } catch(failure:Throwable) {
                runCatching { NexusIntegratedExecutables.learning(c,"E07",selection.job,
                    if(signal.isCanceled)"interrupted" else "failed","Writing learning stopped; last usable state preserved") }
                throw failure
            }
        }
    }

    private fun advance(c: Context, selection: Selection, signal: CancellationSignal, progress: (String) -> Unit): JSONObject {
        signal.throwIfCanceled()
        check(NexusCreatorTraining.fullWritingAvailable())
        val drafts = NexusCreatorDrafts(c, selection.job)
        return drafts.exclusive {
            progress("Reopening all four Writing originals")
            val sources = read(c, selection.originals, signal)
            val request = NexusWritingIntake.request(graphs(c), selection.originals.map { it.toString() },
                sources.map { checkNotNull(it.sample) }, selection.boundaries, selection.pin)
            signal.throwIfCanceled()
            val work = drafts.open(selection.binding)
            sources.forEachIndexed { index, source -> drafts.pin(work, index, source.evidence) }
            signal.throwIfCanceled()
            NexusNativeHost.initialize(c)
            NexusCreatorTraining.runFullWriting(c, request, signal, {
                // URI permission alone is insufficient: a retained URI may
                // now point at different bytes. Check each sample source.
                val current = read(c, selection.originals, signal).map { checkNotNull(it.sample) }
                NexusWritingIntake.requireSame(selection.pin, current)
                signal.throwIfCanceled()
            }, progress)
        }
    }
}
