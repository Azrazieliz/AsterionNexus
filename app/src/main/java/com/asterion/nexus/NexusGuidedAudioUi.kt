package com.asterion.nexus

import android.media.MediaPlayer
import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** Unsigned draft only. A rotation retains the chosen originals and owner
 * annotations, never an active approval or a background training operation. */
internal class NexusGuidedAudioDraft : ViewModel() {
    var originals by mutableStateOf(List<Uri?>(6) { null })
    val fields = mutableStateMapOf<String, String>()
    var choosing by mutableIntStateOf(-1)
    var interrupted by mutableStateOf(false)
}

private fun audioRole(profile: String, index: Int): String = if (profile == "E05") listOf(
    "Musical structure", "Arrangement", "Timbre", "Acoustics", "Production", "Non-musical sound")[index]
    else if (index == 0) "Spoken syllable" else "Sung syllable"

private fun audioName(uri: Uri): String = uri.lastPathSegment.orEmpty().substringAfterLast('/').substringAfterLast(':')
    .filterNot { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' || it == '\ufeff' }
    .take(100).ifBlank { "Selected original" }

@Composable
internal fun NexusGuidedAudioUi(profile: String, protect: (Uri) -> Unit, onAcquired: () -> Unit) {
    val host = LocalContext.current
    val app = host.applicationContext
    val owner = host as? ViewModelStoreOwner
    val draft = remember(owner, profile) {
        if (owner == null) NexusGuidedAudioDraft() else ViewModelProvider(owner)["guided-audio:$profile", NexusGuidedAudioDraft::class.java]
    }
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val count = if (profile == "E05") 6 else 2
    val fields = draft.fields
    var active by remember { mutableStateOf<CancellationSignal?>(null) }
    var inspection by remember { mutableStateOf<NexusGuidedAudioLessons.Inspection?>(null) }
    var retained by remember { mutableStateOf<List<NexusGuidedAudioLessons.Saved>>(emptyList()) }
    var selectedLesson by remember { mutableStateOf<NexusGuidedAudioLessons.Saved?>(null) }
    var checked by remember { mutableStateOf<NexusGuidedAudioLessons.Checked?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var rights by remember { mutableStateOf(false) }
    var observations by remember { mutableStateOf(false) }
    var performerConsent by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf(if (draft.interrupted) "Learning stopped. Recheck the saved lesson to resume its exact checkpoint." else "") }
    var savedProblem by remember { mutableStateOf("") }
    var player by remember { mutableStateOf<MediaPlayer?>(null) }
    val editor = rememberAudioDraft(profile)
    val available by produceState<Boolean?>(null, profile) {
        value = withContext(Dispatchers.IO) { NexusFirstUse.canLearn(profile) }
    }
    suspend fun refreshSaved() {
        try {
            val rows = withContext(Dispatchers.IO) { NexusGuidedAudioLessons.saved(app, profile) }
            retained = rows
            savedProblem = ""
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) {
            savedProblem = "Saved lessons could not be refreshed. The previous list and all retained checkpoints were kept. Retry when the app is idle."
        }
    }
    LaunchedEffect(profile) { refreshSaved() }
    LaunchedEffect(draft.originals) { draft.originals.take(count).filterNotNull().forEach(protect) }
    fun stop() {
        confirm = false; rights = false; observations = false; performerConsent = false
        if (active != null) draft.interrupted = true
        active?.cancel()
        checked = null
        player?.let { runCatching { it.release() } }; player = null
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) stop() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); stop() }
    }
    val picker = rememberLauncherForActivityResult(NexusGenesisDocument()) { uri ->
        val at = draft.choosing; draft.choosing = -1
        if (uri != null && at in 0 until count && active == null && inspection == null && checked == null) {
            if (!NexusCreatorWriting.local(app, uri) || draft.originals.withIndex().any { it.index != at && it.value == uri })
                message = "Choose a different available original on this device for each role."
            else {
                draft.originals = draft.originals.toMutableList().apply { set(at, uri) }
                protect(uri); message = ""
            }
        }
    }
    fun <T> work(label: String, action: (CancellationSignal) -> T, done: (T) -> Unit) {
        if (active != null || draft.choosing >= 0 || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val signal = CancellationSignal(); active = signal; message = label
        player?.let { runCatching { it.release() } }; player = null
        scope.launch {
            try {
                val value = withContext(Dispatchers.IO) { action(signal) }
                signal.throwIfCanceled()
                if (active === signal && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) done(value)
            } catch (cancel: CancellationException) { signal.cancel(); throw cancel }
            catch (_: LinkageError) { message = "The matching native learning runtime could not load. The saved lesson and prior usable editions were kept." }
            catch (failure: Exception) {
                checked = null
                message = if (signal.isCanceled) "Stopped. Inspect the same saved lesson to resume from its verified checkpoint."
                    else NexusAudioReadiness.advice(failure) ?: failure.message?.take(240)
                        ?: "This exact lesson could not be verified. No substitute original was used."
            } finally {
                signal.cancel()
                if (active === signal) active = null
                refreshSaved()
            }
        }
    }
    fun inspect() {
        val refs = draft.originals.take(count).map { it ?: return }
        val values = fields.toMap()
        val sound = if (profile != "E05") null else List(6) { i -> NexusGuidedAudioLabels.Sound(
            values["brief:$i"].orEmpty(), values["observed:$i"].orEmpty(), values["event"].orEmpty(),
            values["event-start"].orEmpty(), values["event-end"].orEmpty()) }
        val voice = if (profile != "E06") null else NexusGuidedAudioLabels.Voice(
            values["language"].orEmpty(), values["words"].orEmpty(), values["symbol"].orEmpty(), values["articulation"].orEmpty(),
            values["character"].orEmpty(), values["speech-start"].orEmpty(), values["speech-end"].orEmpty(),
            values["sung-start"].orEmpty(), values["sung-end"].orEmpty(), values["note"].orEmpty(),
            values["register"]?.toIntOrNull() ?: -1, values["stress"]?.toDoubleOrNull() ?: Double.NaN, values["effort"]?.toDoubleOrNull() ?: Double.NaN,
            values["dynamics"]?.toDoubleOrNull() ?: Double.NaN, values["uncertainty"]?.toDoubleOrNull() ?: Double.NaN)
        work("Inspecting the selected originals and your observations…", { signal ->
            NexusGuidedAudioLessons.inspect(app, profile, refs, values["origin"].orEmpty(), values["performer"].orEmpty(), sound, voice, signal)
        }) {
            inspection = it; selectedLesson = null; checked = null
            message = "Originals and annotations checked. No learning has started."
        }
    }
    fun reopen(lesson: NexusGuidedAudioLessons.Saved) {
        work("Reopening the exact saved lesson…", { signal -> NexusGuidedAudioLessons.inspectSaved(app, lesson, signal) }) {
            selectedLesson = lesson; checked = it; inspection = null
            message = "The saved approval and original bytes match. Resume requires your confirmation."
        }
    }
    fun train() {
        val preview = inspection
        val lesson = selectedLesson
        val previous = checked
        if (!confirm || (preview == null && (lesson == null || previous == null)) || !rights || !observations ||
            (profile == "E06" && !performerConsent)) return
        confirm = false; rights = false; observations = false; performerConsent = false
        work("Saving your exact approval and rechecking the originals…", { signal ->
            val saved = if (preview != null) NexusGuidedAudioLessons.approve(app, preview, signal) else checkNotNull(lesson)
            val current = NexusGuidedAudioLessons.inspectSaved(app, saved, signal)
            if (previous != null) require(current.profile == previous.profile && current.job == previous.job && current.binding == previous.binding)
            val intake = current.start(signal)
            val receipt = NexusCreatorTraining.runFull(app, intake, signal) { label ->
                scope.launch { if (active === signal && !signal.isCanceled) message = label }
            }
            require(receipt.getString("profile") == profile && receipt.getString("job") == current.job &&
                receipt.getString("approvalBinding") == current.binding && receipt.get("packageCreated") == false &&
                receipt.get("qualityVerified") == false && receipt.get("accepted") == false)
            val step = receipt.getInt("step")
            require(step in 4..16 && step % 4 == 0 && receipt.getBoolean("complete") == (step == 16))
            if (step == 16) NexusCreatorDrafts(app, current.job).exclusive {
                val terminal = checkNotNull(NexusCreatorTraining.fullTerminal(app, current.job, profile, signal))
                require(terminal.profile == profile && terminal.job == current.job && terminal.approval == current.binding &&
                    terminal.requestSha == receipt.getString("requestSha256") && terminal.checkpointSha == receipt.getString("checkpointSha256"))
            }
            intake.recheck(app, signal)
            saved to step
        }) { (saved, step) ->
            draft.interrupted = false; selectedLesson = saved; inspection = null; checked = null
            message = if (step == 16) "Learned checkpoint reopened and retained. The workspace can now check preparation for real production; independent qualification is separate."
                else "Saved step $step of 16. Recheck this saved lesson to resume."
            if (step == 16) onAcquired()
        }
    }
    if (editor.open) { NexusAudioExcerptEditor(editor, protect); return }
    val idle = active == null && draft.choosing < 0 && !confirm
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(if (profile == "E05") "Learn Sound from your originals" else "Learn Voice from your originals", style = MaterialTheme.typography.titleMedium)
        Text(if (profile == "E05") "Choose six recordings and describe what you observed. Nexus makes the study and approval records here."
            else "Choose a matching spoken and sung syllable. Add the words, sound and observed timing here; Nexus makes the study and approval records.")
        Text(if (profile == "E05") "The current native starter lesson uses six different 128 ms stereo PCM16 WAVs at 16 kHz. Longer music can be explicitly excerpted."
            else "The current native starter lesson covers one sustained syllable, using two different 192 ms stereo PCM16 WAVs at 8 kHz. It does not establish general speaking or singing competence.",
            style = MaterialTheme.typography.bodySmall)
        if (available == false) Text("This build cannot run the required phone learning runtime. You can keep your inputs and saved lessons.", color = MaterialTheme.colorScheme.error)
        if (inspection == null && checked == null) {
            for (i in 0 until count) {
                Text(audioRole(profile, i), style = MaterialTheme.typography.titleSmall)
                OutlinedButton(enabled = idle, onClick = { draft.choosing = i; picker.launch(arrayOf("audio/wav", "audio/x-wav", "application/octet-stream")) }) {
                    Text(if (draft.originals[i] == null) "Choose original" else "Change original")
                }
                draft.originals[i]?.let { uri ->
                    Text(audioName(uri), style = MaterialTheme.typography.bodySmall)
                    TextButton(enabled = idle, onClick = {
                        player?.let { runCatching { it.release() } }; player = null
                        try {
                            require(NexusCreatorWriting.local(app, uri))
                            require(!com.openlocal.office.core.FgApplicationAudio.muted(app)) { "Audio is muted in Nexus." }
                            val next = MediaPlayer()
                            player = next
                            next.setOnPreparedListener { if (player === it && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) it.start() else it.release() }
                            next.setOnCompletionListener { if (player === it) player = null; it.release() }
                            next.setOnErrorListener { media, _, _ ->
                                if (player === media) { player = null; message = "This original could not be played." }
                                media.release(); true
                            }
                            next.setDataSource(app, uri); next.prepareAsync()
                        } catch (_: Exception) { player?.let { runCatching { it.release() } }; player = null; message = "This exact original is unavailable for listening." }
                    }) { Text("Listen to original") }
                }
                if (profile == "E05" && i != 2) {
                    AudioField(fields, "brief:$i", "Request this example teaches", idle)
                    AudioField(fields, "observed:$i", "Observed score or sound form", idle)
                    if (i == 5) {
                        AudioField(fields, "event", "Observed event name", idle)
                        AudioTimes(fields, "event-start", "event-end", idle)
                    }
                }
            }
            if (player != null) TextButton(onClick = { player?.let { runCatching { it.release() } }; player = null }) { Text("Stop listening") }
            OutlinedButton(enabled = idle, onClick = {
                editor.begin(if (profile == "E05") NexusAudioExcerpt.Kind.SOUND else NexusAudioExcerpt.Kind.SPEECH,
                    draft.originals.take(count).filterNotNull())
            }) { Text("Make an excerpt from a longer WAV") }
            if (profile == "E06") {
                AudioField(fields, "words", "The same short syllable in both recordings", idle)
                AudioField(fields, "language", "Language", idle)
                AudioField(fields, "symbol", "Pronunciation sound, such as a vowel symbol", idle)
                AudioField(fields, "articulation", "How this sound is made", idle)
                AudioField(fields, "character", "Vocal character you heard", idle)
                Text("Mark the sound you actually heard; silence outside that interval is not text evidence.", style = MaterialTheme.typography.bodySmall)
                Text("Spoken sound"); AudioTimes(fields, "speech-start", "speech-end", idle)
                Text("Sung sound"); AudioTimes(fields, "sung-start", "sung-end", idle)
                AudioChoice(fields, "note", "Note you heard", (2..5).flatMap { octave -> listOf("C", "C#", "D", "D#", "E", "F", "F#", "G", "G#", "A", "A#", "B").map { it + octave } }.map { it to it }, idle)
                AudioChoice(fields, "register", "Register you heard", listOf("Chest" to "0", "Mixed" to "1", "Head" to "2"), idle)
                AudioChoice(fields, "stress", "Stress you heard on the syllable", listOf("Unstressed" to "0", "Secondary" to "0.5", "Primary" to "1"), idle)
                AudioChoice(fields, "effort", "Observed vocal effort", listOf("Gentle" to "0.25", "Moderate" to "0.5", "Strong" to "0.75"), idle)
                AudioChoice(fields, "dynamics", "Observed dynamics", listOf("Soft" to "0.25", "Medium" to "0.5", "Loud" to "0.75"), idle)
                AudioChoice(fields, "uncertainty", "How uncertain are your words and timing?", listOf("Low" to "0.1", "Some" to "0.3", "High" to "0.7"), idle)
            }
            AudioField(fields, "origin", "Origin or work these recordings belong to", idle)
            AudioField(fields, "performer", if (profile == "E06") "Performer who approved learning" else "Creator or performer", idle)
            Button(enabled = idle && available == true && draft.originals.take(count).none { it == null }, onClick = ::inspect) { Text("Inspect originals and observations") }
            if (retained.isNotEmpty()) {
                HorizontalDivider(); Text("Saved lessons", style = MaterialTheme.typography.titleSmall)
                for (lesson in retained) OutlinedButton(enabled = idle && available == true, onClick = { reopen(lesson) }) { Text("Recheck and resume · " + lesson.title.take(100)) }
            }
        } else {
            val pending = inspection
            val saved = selectedLesson
            val current = checked
            Text(pending?.origin ?: saved?.title.orEmpty(), style = MaterialTheme.typography.titleSmall)
            val refs = pending?.originals ?: saved?.originals.orEmpty()
            refs.forEachIndexed { index, uri -> Text(audioRole(profile, index) + " · " + audioName(uri)) }
            Text(NexusGuidedAudioLabels.BOUNDARIES)
            Text("The phone saves progress in groups of four updates, up to 16. Learning time depends on this device; seven days is the approval validity window, not a training estimate.")
            Text("Private storage limit · " + NexusCreatorSpans.label(pending?.maximum ?: NexusCreatorSpans.LEGACY_BYTES))
            current?.let { Text("Approval ends " + DateFormat.getDateTimeInstance().format(Date(it.expires)), style = MaterialTheme.typography.bodySmall) }
            Button(enabled = idle && available == true, onClick = { rights = false; observations = false; performerConsent = false; confirm = true }) {
                Text(if (pending != null) "Review approval and learn" else "Review approval and resume")
            }
            TextButton(enabled = idle, onClick = { inspection = null; checked = null; selectedLesson = null; message = "" }) { Text("Edit originals and observations") }
        }
        if (active != null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick = ::stop) { Text("Stop at a saved boundary") }
        }
        if (savedProblem.isNotBlank()) {
            Text(savedProblem, color = MaterialTheme.colorScheme.error)
            TextButton(enabled = idle, onClick = { scope.launch { refreshSaved() } }) { Text("Refresh saved lessons") }
        }
        if (message.isNotBlank()) Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    }
    if (confirm) AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Approve private learning?") },
        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text("Nexus will retain these exact recordings, your observations and a device-signed record of your declaration. It will learn on this phone only. This does not certify permission from someone else or independently qualify the result.")
            AudioConsent(rights, { rights = it }, "I have permission to use these originals for this private learning.")
            AudioConsent(observations, { observations = it }, "These are my actual observations of the selected originals, not made-up labels or protected test material.")
            if (profile == "E06") AudioConsent(performerConsent, { performerConsent = it }, "The performer has allowed learning their voice identity from both of these recordings.")
            Text("Approval lasts seven days. It does not start a seven-day campaign or give permission for independent review, upload or publication.")
        } }, confirmButton = { TextButton(enabled = rights && observations && (profile != "E06" || performerConsent), onClick = ::train) { Text("Approve and learn on phone") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
}

@Composable private fun AudioField(fields: MutableMap<String, String>, key: String, label: String, idle: Boolean) {
    OutlinedTextField(fields[key].orEmpty(), { fields[key] = it.take(160) }, enabled = idle, singleLine = true,
        label = { Text(label) }, modifier = Modifier.fillMaxWidth())
}
@Composable private fun AudioTimes(fields: MutableMap<String, String>, first: String, last: String, idle: Boolean) {
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        OutlinedTextField(fields[first].orEmpty(), { fields[first] = it.take(12) }, enabled = idle, singleLine = true,
            label = { Text("Starts at · ms") }, modifier = Modifier.weight(1f))
        OutlinedTextField(fields[last].orEmpty(), { fields[last] = it.take(12) }, enabled = idle, singleLine = true,
            label = { Text("Ends at · ms") }, modifier = Modifier.weight(1f))
    }
}
@Composable private fun AudioChoice(fields: MutableMap<String, String>, key: String, label: String, options: List<Pair<String, String>>, idle: Boolean) {
    var expanded by remember { mutableStateOf(false) }
    Box {
        OutlinedButton(enabled = idle, onClick = { expanded = true }) { Text(label + " · " + (options.firstOrNull { it.second == fields[key] }?.first ?: "Choose")) }
        DropdownMenu(expanded, { expanded = false }, Modifier.heightIn(max = 300.dp)) {
            for ((title, value) in options) DropdownMenuItem(text = { Text(title) }, onClick = { fields[key] = value; expanded = false })
        }
    }
}
@Composable private fun AudioConsent(checked: Boolean, change: (Boolean) -> Unit, label: String) {
    Row { Checkbox(checked, change); Text(label, Modifier.padding(top = 12.dp)) }
}
