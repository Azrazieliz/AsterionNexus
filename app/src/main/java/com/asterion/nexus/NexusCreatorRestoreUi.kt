package com.asterion.nexus

import android.net.Uri
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

/** A picker result never restores a durable grant by itself. Reject a
 * mixed or substituted batch as a whole without losing earlier matches. */
internal fun NexusCreatorResume.Recovery.select(
    files: List<Uri>, protect: (Uri) -> Unit
): NexusCreatorResume.Recovery {
    if (files.any { it.scheme != "content" || it.encodedAuthority != "com.android.externalstorage.documents" })
        throw NexusCreatorLessonSet.Problem("Choose only the saved originals from local device storage.")
    val next = add(files.map { it.toString() })
    files.forEach(protect)
    return next
}

@Composable
internal fun NexusCreatorRestoreUi(
    request: NexusCreatorResume.Recovery, enabled: Boolean,
    pick: () -> Unit, restore: () -> Unit, cancel: () -> Unit
) {
    val names = if (request.source.documents.size == NexusCreatorPersonalLesson.COUNT)
        listOf("first frame", "second frame", "third frame", "fourth frame", "WAV recording")
    else listOf("signed lesson sheet", "image", "audio", "video")
    Text("Restore read access", style = MaterialTheme.typography.titleMedium)
    if (request.ready) {
        Text("The locations match. Nexus will check the original contents and approval before keeping read access on this phone. Learning won’t start.")
        Button(enabled = enabled, onClick = restore, modifier = Modifier.fillMaxWidth()) {
            Text("Check files and restore access")
        }
    } else {
        Text("Select the same files, in any order. You can choose from one folder at a time.")
        Text("Still needed: " + request.remaining.joinToString { names[it] } + ".")
        OutlinedButton(enabled = enabled, onClick = pick, modifier = Modifier.fillMaxWidth()) {
            Text(if (request.chosen.isEmpty()) "Choose original files" else "Choose remaining files")
        }
    }
    TextButton(enabled = enabled, onClick = cancel) { Text("Back to Creator lessons") }
}
