package com.asterion.nexus

import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.asterion.nexus.NexusFirstWriting.Role
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Authoring is separate from permission to learn. Private teaching originals
 * stay outside searchable user content; optional export still writes only
 * new local documents. Inspection reopens the exact saved digests. */
internal data class NexusWrittenOriginal(val uri: Uri, val sha: String)

private val writingFields = listOf(
    "Brief", "Finished text",
    "Narrative brief", "Draft plan", "Revised plan",
    "Premise", "Statement", "Does the premise support the statement?",
    "Draft text", "Edited text", "Repair addressing the premise"
)
private fun blankExample() = List(writingFields.size) { "" }

/** Survives configuration changes and the system document picker in this
 * activity only. No SavedStateHandle, consent, runtime or handle is retained.
 * The ordinary inspection must be renewed after any activity recreation. */
internal class NexusWritingDraft : androidx.lifecycle.ViewModel() {
    val open = mutableStateOf(false)
    val documents = mutableStateOf(List<Uri?>(Role.entries.size) { null })
    val editor = mutableStateOf<Editor?>(null)
    val authored = mutableStateOf<Map<Role, NexusWrittenOriginal>>(emptyMap())
    val pinned = mutableStateOf<Map<Role, String>>(emptyMap())
    val restored = mutableStateOf(false)
    val limits = mutableStateOf("")
    val storageMiB = mutableStateOf((NexusCreatorSpans.LEGACY_BYTES / (1L shl 20)).toString())
    val picking = mutableStateOf<Role?>(null)
    class Editor {
        val examples = mutableStateOf(listOf(blankExample()))
        val page = mutableIntStateOf(0)
        val reviewed = mutableStateOf<List<String>?>(null)
        val saved = mutableStateOf<List<NexusWrittenOriginal>>(emptyList())
        val picking = mutableStateOf<Role?>(null)
    }
}

@Composable
internal fun NexusWritingComposer(
    draft: NexusWritingDraft.Editor,
    protected: List<Uri>,
    exit: (List<NexusWrittenOriginal>) -> Unit
) {
    val app = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    var examples by draft.examples
    var page by draft.page
    var reviewed by draft.reviewed
    var saved by draft.saved
    var picking by draft.picking
    var active by remember { mutableStateOf<CancellationSignal?>(null) }
    var problem by remember { mutableStateOf("") }
    var confirmExit by remember { mutableStateOf(false) }
    var exportOptions by remember { mutableStateOf(false) }
    val complete = saved.size == Role.entries.size
    val free = active == null && picking == null

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) active?.cancel() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); active?.cancel() }
    }
    val save = rememberLauncherForActivityResult(remember { NexusNewStudyDocument("text/plain") }) { destination ->
        val role = picking
        val files = reviewed
        picking = null
        if (role != null && files != null && role.ordinal == saved.size && active == null) {
            if (destination == null) {
                problem = "No local file selected. Create a new text file on device storage."
            } else {
                val signal = CancellationSignal()
                active = signal
                val contents = files[role.ordinal]
                val originals = protected + saved.map { it.uri }
                scope.launch {
                    try {
                        val document = withContext(Dispatchers.IO) {
                            require(NexusCreatorWriting.local(app, destination))
                            // Reject aliases and nonempty files, write without
                            // truncation, then reopen and hash the full bytes.
                            NexusBaselineDocuments.export(app, destination, originals, contents, signal)
                            NexusWrittenOriginal(destination, NexusCorpusProtocol.digest(contents))
                        }
                        signal.throwIfCanceled()
                        if (reviewed === files && role.ordinal == saved.size && active === signal) {
                            saved = saved + document
                            problem = ""
                        }
                    } catch (cancel: CancellationException) { signal.cancel(); throw cancel }
                    catch (_: Exception) {
                        problem = "Could not verify the new local file. It may be incomplete. Choose a new empty document, not another original."
                    } finally { if (active === signal) active = null }
                }
            }
        }
    }

    fun saveHere(files: List<String>) {
        if (!free || reviewed !== files || complete) return
        val task = CancellationSignal()
        active = task
        problem = ""
        scope.launch {
            try {
                for (role in Role.entries.drop(saved.size)) {
                    val document = withContext(Dispatchers.IO) {
                        val original = NexusAuthoredLearningOriginals.saveText(app, "E07",
                            role.name.lowercase(), files[role.ordinal], task)
                        NexusWrittenOriginal(original.uri, original.sha)
                    }
                    task.throwIfCanceled()
                    if (reviewed !== files || active !== task) return@launch
                    saved = saved + document
                }
            } catch (cancel: CancellationException) { task.cancel(); throw cancel }
            catch (_: Exception) {
                problem = if (task.isCanceled) "Saving stopped. Already verified originals remain in Nexus."
                    else "Could not save all four originals. Verified originals remain; retry saving to continue."
            } finally { if (active === task) active = null }
        }
    }

    fun back() {
        when {
            !free -> active?.cancel()
            complete -> exit(saved)
            reviewed != null && saved.isEmpty() -> { reviewed = null; problem = "" }
            examples.all { row -> row.all(String::isEmpty) } -> exit(emptyList())
            else -> confirmExit = true
        }
    }
    BackHandler { back() }
    LaunchedEffect(page, reviewed, saved.size) { scroll.scrollTo(0) }
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(scroll).padding(18.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)) {
            TextButton(onClick = ::back, enabled = picking == null) {
                Text(when {
                    active != null -> "Stop saving"
                    complete -> "Use all four originals"
                    reviewed != null && saved.isEmpty() -> "‹  Edit examples"
                    else -> "‹  Writing"
                })
            }
            Text("Write your own examples", style = MaterialTheme.typography.headlineSmall)
            val files = reviewed
            if (files == null) {
                Text("Use writing you may retain and learn from, never independent evaluation material. Keep each example about the same passage. Nothing is saved until you approve saving below.")
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    examples.indices.forEach { index ->
                        TextButton(enabled = index != page, onClick = { page = index }) { Text((index + 1).toString()) }
                    }
                }
                Text("Example " + (page + 1) + " of " + examples.size, style = MaterialTheme.typography.titleMedium)
                val row = examples[page]
                fun update(field: Int, value: String) {
                    if (value.length > 512) return
                    examples = examples.toMutableList().apply {
                        set(page, get(page).toMutableList().apply { set(field, value) })
                    }
                    problem = ""
                }
                writingFields.forEachIndexed { index, label ->
                    val role = when (index) {
                        0 -> Role.LANGUAGE
                        2 -> Role.NARRATIVE
                        5 -> Role.CONTINUITY
                        8 -> Role.REVISION
                        else -> null
                    }
                    if (role != null) {
                        HorizontalDivider()
                        Text(role.title, style = MaterialTheme.typography.titleMedium)
                    }
                    val line = row[index]
                    if (index == 7) {
                        Text(label)
                        for (answer in listOf("entailed", "contradicted", "unknown")) {
                            OutlinedButton(onClick = { update(index, answer) }) {
                                Text(if (line == answer) "Selected · " + answer else answer)
                            }
                        }
                    } else {
                        val count = NexusCorpusProtocol.utf8(line).size
                        OutlinedTextField(line, { update(index, it) }, modifier = Modifier.fillMaxWidth(),
                            singleLine = true, label = { Text((index + 1).toString() + "  " + label) },
                            supportingText = { Text(count.toString() + " / 254 UTF-8 bytes") },
                            isError = count > 254)
                    }
                }
                if (examples.size < 4) TextButton(onClick = {
                    examples = examples + listOf(blankExample())
                    page = examples.lastIndex
                }) { Text("Add another aligned example") }
                if (page > 0 && page == examples.lastIndex && row.all(String::isEmpty)) {
                    TextButton(onClick = { page--; examples = examples.dropLast(1) }) { Text("Remove empty example") }
                }
                Button(onClick = {
                    try {
                        reviewed = NexusWritingIntake.authored(examples)
                        problem = ""
                    } catch (invalid: NexusCreatorWriting.Invalid) {
                        problem = invalid.message ?: "Check the examples."
                    }
                }) { Text("Review examples") }
            } else {
                Text("Nexus keeps these aligned examples as four private teaching originals. They stay outside Library search, Suggestions and upload queues. Saving does not start learning or establish independent qualification.")
                val next = Role.entries.getOrNull(saved.size)
                if (next != null) {
                    Text(saved.size.toString() + " of 4 verified", style = MaterialTheme.typography.titleMedium)
                    Button(enabled = free, onClick = { saveHere(files) }) { Text("Save originals in Nexus") }
                    TextButton(enabled = free, onClick = { exportOptions = !exportOptions }) {
                        Text(if (exportOptions) "Hide export option" else "Save to Device files instead")
                    }
                    if (exportOptions) OutlinedButton(enabled = free, onClick = {
                        picking = next
                        try { save.launch("Writing-" + next.title + ".txt") }
                        catch (_: Exception) { picking = null; problem = "The system document picker is unavailable." }
                    }) { Text("Save " + next.title + " as a new text file") }
                } else {
                    Text("All four originals reopened with the exact text. Next, review them and approve learning separately.")
                    Button(enabled = free, onClick = { exit(saved) }) { Text("Use these originals") }
                }
                if (active != null) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (problem.isNotEmpty()) Text(problem, color = MaterialTheme.colorScheme.error)
                for (role in Role.entries) {
                    HorizontalDivider()
                    Text(role.title + if (role.ordinal < saved.size) " · verified" else "",
                        style = MaterialTheme.typography.titleMedium)
                    Text(files[role.ordinal], style = MaterialTheme.typography.bodyMedium)
                }
            }
            if (files == null && problem.isNotEmpty()) Text(problem, color = MaterialTheme.colorScheme.error)
        }
    }
    if (confirmExit) AlertDialog(
        onDismissRequest = { confirmExit = false },
        title = { Text("Leave the editor?") },
        text = { Text("Unsaved text will be lost. Files you already saved stay on your phone. The original selection will not change.") },
        confirmButton = { TextButton(onClick = { exit(emptyList()) }) { Text("Leave editor") } },
        dismissButton = { TextButton(onClick = { confirmExit = false }) { Text("Keep writing") } }
    )
}
