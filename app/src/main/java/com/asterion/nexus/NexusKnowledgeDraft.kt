package com.asterion.nexus

import android.net.Uri
import androidx.compose.runtime.mutableStateOf
import androidx.lifecycle.ViewModel
import org.json.JSONObject

/** Locator only. Neither a catalog position nor a revision string identifies
 * the selected signed bytes, their project and their exact manifest. */
internal data class NexusStudyChoice(
    val pin: NexusPrivateReviewSource.Binding, val manifest: String?, val project: String?
) {
    val label: String get() = pin.profile + " · " + pin.revision.take(12)

    companion object {
        fun from(row: JSONObject) = NexusStudyChoice(NexusKnowledgeFiles.binding(row),
            row.opt("manifestChunk") as? String, row.opt("project") as? String)
    }
}

/** An in-memory draft for one KnowledgeCreationActivity. Never a SavedState
 * Bundle, a grant, a verified comparison, a producer route or a write request.
 * Restoring a choice requires a fresh join to the immutable catalog row. */
internal class NexusKnowledgeDraft : ViewModel() {
    enum class Picker { ORIGINAL, WRITING, GEOMETRY }
    val picker = mutableStateOf<Picker?>(null)
    val artist = mutableStateOf("")
    val fps = mutableStateOf("")
    val purpose = mutableStateOf("")
    val originals = mutableStateOf(emptyList<Uri>())
    val documents = mutableStateOf(emptyList<Uri>())
    val shapes = mutableStateOf(emptyList<Uri>())
    val previous = mutableStateOf<NexusStudyChoice?>(null)
    val links = mutableStateOf(emptyList<NexusStudyChoice>())
    val completed = mutableStateOf<NexusStudyChoice?>(null)
    val interrupted = mutableStateOf(false)

    // The projected pixels stay in the live screen, not in this draft.
    data class Regions(val document: String, val source: String, val pixels: String, val mask: Int) {
        fun reopen(reference: String, sha: String, rgba: String): NexusMotionAreas {
            require(reference == document && sha == source && NexusCorpusProtocol.digest(rgba) == pixels) {
                "The first frame changed. Review it before choosing regions again."
            }
            return NexusMotionAreas(sha, rgba, mask)
        }
    }
    val regions = mutableStateOf<Regions?>(null)
}
