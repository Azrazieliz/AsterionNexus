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
internal fun NexusVoiceIntakeUi(protect: (Uri) -> Unit, onAcquired: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var owner by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(List<Uri?>(3) { null }) }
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

    fun run(approved: NexusVoiceForeground.Review?) {
        val sheet = selected[0] ?: return
        val speech = selected[1] ?: return
        val singing = selected[2] ?: return
        val fingerprint = owner
        if (approved !== review || active != null || picking != -1 ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val signal = CancellationSignal()
        active = signal
        review = null
        message = if (approved == null) "Checking permission and labels…" else "Rechecking both recordings…"
        scope.launch {
            try {
                if (approved == null) {
                    val checked = withContext(Dispatchers.IO) {
                        NexusVoiceForeground.inspect(app, sheet, fingerprint, speech, singing, signal)
                    }
                    signal.throwIfCanceled()
                    review = checked
                    message = ""
                } else {
                    val result = withContext(Dispatchers.IO) {
                        require(approved.owner == fingerprint && approved.sheet == sheet &&
                            approved.speech == speech && approved.singing == singing)
                        NexusCreatorTraining.runFull(app, approved.start(signal), signal) { label ->
                            scope.launch { if (active === signal && !signal.isCanceled) message = label }
                        }
                    }
                    signal.throwIfCanceled()
                    require(result.get("profile") == "E06" && result.get("job") == approved.pin.job &&
                        result.get("approvalBinding") == approved.pin.binding && result.get("packageCreated") == false &&
                        result.get("qualityVerified") == false && result.get("accepted") == false)
                    val step = result.get("step") as Int
                    require(step in 4..16 && step % 4 == 0 && result.get("complete") == (step == 16))
                    if (step == 16) {
                        message = "Voice checkpoint retained. No Executable was issued."
                        onAcquired()
                    } else message = "Paused at step $step of 16. Review the same inputs to resume."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                message = when {
                    signal.isCanceled -> "Stopped. Review the same inputs to resume."
                    failure is NexusCreatorSpans.StorageUnavailable -> checkNotNull(failure.message)
                    approved == null -> "Check the owner fingerprint, performer permissions, WAVE clock and signed labels."
                    else -> "Could not verify or advance Voice. Review the recordings and current permission before resuming."
                }
            } finally {
                signal.cancel()
                if (active === signal) active = null
            }
        }
    }

    val current = review
    val free = active == null && picking == -1
    Column {
        Text("Voice · Approved speech and singing")
        if (active != null) {
            OutlinedButton(onClick = { active?.cancel() }) { Text("Stop") }
        } else if (current == null) {
            Text("Local stereo PCM16 WAVE at 8 kHz. Speech: up to 1,536 frames. Singing: exactly 1,536. The signed sheet must include performer consent, observed timing and all labels.")
            OutlinedTextField(value = owner, onValueChange = { owner = it }, enabled = free, singleLine = true,
                label = { Text("Independent owner key SHA-256") })
            for ((index, name) in listOf("signed Voice sheet", "speech recording", "sung recording").withIndex()) {
                OutlinedButton(enabled = free, onClick = {
                    picking = index
                    picker.launch(if (index == 0) arrayOf("application/json", "text/plain") else arrayOf("audio/*"))
                }) { Text((if (selected[index] == null) "Choose " else "Change ") + name) }
            }
            Button(enabled = free && NexusCorpusProtocol.sha.matches(owner) && selected.none { it == null },
                onClick = { run(null) }) { Text("Inspect signed studies") }
        } else {
            Text("Speech SHA-256: " + current.pin.speech)
            Text("Singing SHA-256: " + current.pin.singing)
            Text("Authorized limits: " + current.approval.boundaries)
            Text("Approved private learning storage: "+NexusCreatorSpans.label(current.approval.maximumStorageBytes))
            Text("Start or resume 16 local steps across nine Voice roles. Retains the authorized recordings, labels and learned parameters privately. No publication or identity certification.")
            Button(onClick = { run(current) }) { Text("Approve and acquire E06") }
            OutlinedButton(onClick = { review = null }) { Text("Edit inputs") }
        }
        if (message.isNotBlank()) Text(message)
    }
}
