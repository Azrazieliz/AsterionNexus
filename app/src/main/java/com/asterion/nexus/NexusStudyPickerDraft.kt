package com.asterion.nexus

import android.net.Uri
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider

/** Rotation may return a picker result to a new Activity. Keep only the
 * selected addresses, the independently supplied fingerprint and the
 * expected picker role. A review, consent and training job never move. */
internal class NexusStudyPickerDraft : ViewModel() {
    var files by mutableStateOf<Map<Int, Uri>>(emptyMap())
    var group by mutableStateOf<List<Uri>>(emptyList())
    var picking by mutableStateOf<Int?>(null)
    var owner by mutableStateOf("")
    var ordered by mutableStateOf(false)

    fun set(slot: Int, uri: Uri) { files = files + (slot to uri) }
    fun clear() { files = emptyMap(); group = emptyList(); picking = null; owner = ""; ordered = false }
}

@Composable
internal fun rememberStudyPickerDraft(profile: String): NexusStudyPickerDraft {
    val context = LocalContext.current
    return remember(context, profile) {
        if (context is NexusExecutableLearningActivity)
            ViewModelProvider(context)["lesson-picker:" + profile, NexusStudyPickerDraft::class.java]
        else NexusStudyPickerDraft()
    }
}
