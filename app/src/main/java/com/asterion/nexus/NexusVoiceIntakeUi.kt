package com.asterion.nexus

import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

@Composable
internal fun NexusVoiceIntakeUi(protect: (Uri) -> Unit, onAcquired: () -> Unit) =
    NexusVoiceIntakeUi(protect, onAcquired, integrated = false)

@Composable
internal fun NexusVoiceIntakeUi(protect: (Uri) -> Unit, onAcquired: () -> Unit, integrated: Boolean) {
    var signedImport by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    if (integrated) {
        if (!signedImport) NexusGuidedAudioUi("E06", protect, onAcquired)
        androidx.compose.material3.TextButton(onClick = { signedImport = !signedImport }) {
            Text(if (signedImport) "Return to ordinary Voice learning" else "Advanced · import a signed Voice study")
        }
        if (!signedImport) return
    }
    val app = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var owner by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(List<Uri?>(3) { null }) }
    var preview by remember(owner, selected[0]) { mutableStateOf<NexusAudioStudySheet.Preview?>(null) }
    var picking by remember { mutableStateOf(-1) }
    var review by remember { mutableStateOf<NexusVoiceForeground.Review?>(null) }
    var active by remember { mutableStateOf<CancellationSignal?>(null) }
    var message by remember { mutableStateOf("") }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) { active?.cancel(); review = null }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); active?.cancel() }
    }

    val picker = rememberLauncherForActivityResult(NexusGenesisDocument()) { uri ->
        val index = picking
        picking = -1
        if (uri != null && index in selected.indices && active == null && review == null) {
            if (uri.scheme != "content" || uri.authority != "com.android.externalstorage.documents" ||
                selected.withIndex().any { it.index != index && it.value == uri }) {
                message = "Choose separate local documents."
            } else {
                selected = selected.toMutableList().apply { set(index, uri) }
                protect(uri)
                message = ""
            }
        }
    }

    fun run(approved: NexusVoiceForeground.Review?, sheetOnly: Boolean = false) {
        if (sheetOnly && (approved != null || !integrated)) return
        val sheet = selected[0] ?: return
        val speech = selected[1]
        val singing = selected[2]
        if (!sheetOnly && (speech == null || singing == null)) return
        val previewed = preview?.sheetSha
        val fingerprint = owner
        if (approved !== review || active != null || picking != -1 ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val signal = CancellationSignal()
        active = signal
        review = null
        message = when {
            sheetOnly -> "Checking the owner signature and study limits…"
            approved == null -> "Checking permission and labels…"
            else -> "Rechecking both recordings…"
        }
        scope.launch {
            try {
                if (sheetOnly) {
                    val read = withContext(Dispatchers.IO) {
                        NexusAudioStudySheet.read(app, "E06", sheet, fingerprint, signal)
                    }
                    signal.throwIfCanceled()
                    preview = read
                    message = ""
                } else if (approved == null) {
                    val checked = withContext(Dispatchers.IO) {
                        NexusVoiceForeground.inspect(app, sheet, fingerprint, requireNotNull(speech),
                            requireNotNull(singing), signal, previewed)
                    }
                    signal.throwIfCanceled()
                    review = checked
                    message = ""
                } else {
                    val result = withContext(Dispatchers.IO) {
                        require(approved.owner == fingerprint && approved.sheet == sheet &&
                            approved.speech == speech && approved.singing == singing)
                        val intake = approved.start(signal)
                        val receipt = NexusCreatorTraining.runFull(app, intake, signal) { label ->
                            scope.launch { if (active === signal && !signal.isCanceled) message = label }
                        }
                        if (integrated && receipt.get("complete") == true) {
                            // Reopen the signed terminal chain, without requiring the separate
                            // legacy pair-issuance ABI or mistaking an older active edition for this run.
                            NexusCreatorDrafts(app, approved.pin.job).exclusive {
                                val input = checkNotNull(NexusCreatorTraining.fullTerminal(app, approved.pin.job, "E06", signal))
                                require(input.profile == "E06" && input.job == approved.pin.job &&
                                    input.approval == approved.pin.binding && input.requestSha == receipt.getString("requestSha256") &&
                                    input.checkpointSha == receipt.getString("checkpointSha256"))
                            }
                            intake.recheck(app, signal)
                        }
                        receipt
                    }
                    signal.throwIfCanceled()
                    require(result.get("profile") == "E06" && result.get("job") == approved.pin.job &&
                        result.get("approvalBinding") == approved.pin.binding && result.get("packageCreated") == false &&
                        result.get("qualityVerified") == false && result.get("accepted") == false)
                    val step = result.get("step") as Int
                    require(step in 4..16 && step % 4 == 0 && result.get("complete") == (step == 16))
                    if (step == 16) {
                        message = if (integrated) "Voice checkpoint verified. The workspace checks whether this edition can be used."
                        else "Voice checkpoint retained. No Executable was issued."
                        onAcquired()
                    } else message = "Paused at step $step of 16. Review the same inputs to resume."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                message = if (sheetOnly) {
                    if (signal.isCanceled) "Sheet check stopped."
                    else "Could not verify this sheet. Check the independent owner fingerprint, dates and Voice study format."
                } else if (signal.isCanceled) "Stopped. Review the same inputs to resume."
                    else NexusAudioReadiness.advice(failure) ?: when {
                    approved == null -> "Check the owner fingerprint, performer permissions, WAVE clock and signed labels."
                    else -> "Could not verify or advance Voice. Review the recordings and current permission before resuming."
                }
            } catch (_: LinkageError) {
                message = "The native Voice runtime is unavailable. Reopen the same studies once it is installed."
            } finally {
                signal.cancel()
                if (active === signal) active = null
            }
        }
    }

    val current = review
    val free = active == null && picking == -1
    val available = remember { NexusCreatorTraining.fullAvailable("E06") }
    val editor = if (integrated) rememberAudioDraft("E06") else null
    if (editor != null && editor.open) {
        NexusAudioExcerptEditor(editor, protect, preview)
        return
    }
    Column {
        Text("Voice · Approved speech and singing")
        if (!available) {
            Text("This runtime cannot save a complete Voice run.")
        } else if (active != null) {
            OutlinedButton(onClick = { active?.cancel() }) { Text("Stop") }
        } else if (current == null) {
            if (integrated) Text("You can learn Voice first. Using it also needs an active Writing edition.")
            Text("Local stereo PCM16 WAVE at 8 kHz with a 44-byte header. Speech: up to 1,536 frames. Singing: exactly 1,536 (192 ms). The signed sheet must include performer consent, observed timing and all labels.")
            if (editor != null) OutlinedButton(enabled = free, onClick = {
                editor.begin(NexusAudioExcerpt.Kind.SPEECH, selected.filterNotNull())
            }) { Text("Make a speech or singing excerpt") }
            OutlinedTextField(value = owner, onValueChange = { value ->
                val clean = value.trim().lowercase()
                if (clean.length <= 64 && clean.all { it in "0123456789abcdef" }) owner = clean
            }, enabled = free, singleLine = true,
                supportingText = { Text("Use the trusted public fingerprint obtained separately, never a private key.") },
                label = { Text("Independent owner key SHA-256") })
            for ((index, name) in listOf("signed Voice sheet", "speech recording", "sung recording").withIndex()) {
                OutlinedButton(enabled = free, onClick = {
                    picking = index
                    picker.launch(if (index == 0) arrayOf("application/json", "text/plain") else arrayOf("audio/*"))
                }) { Text((if (selected[index] == null) "Choose " else "Change ") + name) }
                if (integrated && index == 0 && selected[0] != null) {
                    AudioStudyPreview(preview, free && NexusCorpusProtocol.sha.matches(owner)) {
                        run(null, sheetOnly = true)
                    }
                }
            }
            Button(enabled = free && NexusCorpusProtocol.sha.matches(owner) && selected.none { it == null },
                onClick = { run(null) }) { Text("Inspect signed studies") }
        } else {
            Text("Speech SHA-256: " + current.pin.speech)
            Text("Singing SHA-256: " + current.pin.singing)
            Text("Authorized limits: " + current.approval.boundaries)
            Text("Approved private learning storage: "+NexusCreatorSpans.label(current.approval.maximumStorageBytes))
            if (integrated) Text("Nexus can prepare an edition automatically after the last step.")
            Text("Start or resume 16 local steps across nine Voice roles. Retains the authorized recordings, labels and learned parameters privately. No publication or identity certification.")
            Button(onClick = { run(current) }) { Text("Approve and learn Voice") }
            OutlinedButton(onClick = { review = null }) { Text("Edit inputs") }
        }
        if (message.isNotBlank()) Text(message)
    }
}
