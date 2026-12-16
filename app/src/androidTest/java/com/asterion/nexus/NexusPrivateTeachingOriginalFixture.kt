package com.asterion.nexus

import android.content.Context
import android.content.ContextWrapper
import android.os.CancellationSignal
import java.io.File
import java.util.UUID

/** Isolated fixture storage only. Invoke in a separately authorized Android
 * verification phase; never trains, contacts a provider or alters user data. */
internal object NexusPrivateTeachingOriginalFixture {
    fun checkExactPrivateAuthoring(context: Context) {
        val scratch = File(context.cacheDir, "neutral-teaching-" + UUID.randomUUID())
        check(scratch.mkdirs())
        val isolated = object : ContextWrapper(context) {
            override fun getNoBackupFilesDir() = scratch
        }
        try {
            val signal = CancellationSignal()
            val first = NexusAuthoredLearningOriginals.saveText(isolated, "E07", "language", "A brief\nAn answer", signal)
            val repeat = NexusAuthoredLearningOriginals.saveText(isolated, "E07", "language", "A brief\nAn answer", signal)
            check(first == repeat && NexusCreatorWriting.local(isolated, first.uri))
            val other = NexusAuthoredLearningOriginals.saveText(isolated, "E07", "revision", "A brief\nAn answer", signal)
            check(other.sha == first.sha && other.uri != first.uri)
            check(NexusAuthoredLearningOriginals.read(isolated, first.uri, signal).toString(Charsets.UTF_8) == "A brief\nAn answer")
            check(runCatching {
                NexusAuthoredLearningOriginals.saveText(isolated, "E07", "../language", "text", signal)
            }.isFailure)
            val cancelled = CancellationSignal().apply { cancel() }
            check(runCatching {
                NexusAuthoredLearningOriginals.saveText(isolated, "E07", "cancelled", "text", cancelled)
            }.isFailure)
            val saved = NexusLearningInputSelection.Saved(listOf(first.uri), listOf(first.sha), "Private neutral lesson", NexusCreatorSpans.LEGACY_BYTES)
            NexusLearningInputSelection.save(isolated, "E07", saved, signal)
            check(NexusLearningInputSelection.load(isolated, "E07", signal) == saved)

            // Same bytes under another authored role cannot stand in for the
            // exact unavailable input restored by a lesson locator.
            check(NexusAuthoredLearningOriginals.resolve(isolated, first.uri).file.delete())
            check(!NexusCreatorWriting.local(isolated, first.uri))
            check(runCatching { NexusAuthoredLearningOriginals.read(isolated, first.uri, signal) }.isFailure)
            check(NexusAuthoredLearningOriginals.read(isolated, other.uri, signal).isNotEmpty())
            check(NexusLearningInputSelection.load(isolated, "E07", signal) == saved)
        } finally { scratch.deleteRecursively() }
    }
}
