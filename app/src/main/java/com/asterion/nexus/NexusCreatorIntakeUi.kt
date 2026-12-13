package com.asterion.nexus

import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
internal fun NexusCreatorIntakeUi(protect: (Uri) -> Unit) {
    val app = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    var owner by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf(List<Uri?>(4) { null }) }
    var picking by remember { mutableStateOf(-1) }
    var review by remember { mutableStateOf<NexusCreatorForeground.Review?>(null) }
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

    fun run(approved: NexusCreatorForeground.Review?) {
        val files = selected.filterNotNull()
        if (files.size != 4) return
        val fingerprint = owner
        if (approved !== review || active != null || picking != -1 ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val signal = CancellationSignal()
        active = signal
        review = null
        message = if (approved == null) "Checking the signed lessons and three original files…" else "Rechecking the selection…"
        scope.launch {
            try {
                if (approved == null) {
                    val checked = withContext(Dispatchers.IO) {
                        NexusCreatorForeground.inspect(app, files, fingerprint, signal)
                    }
                    signal.throwIfCanceled()
                    review = checked
                    message = ""
                } else {
                    val status = withContext(Dispatchers.IO) {
                        require(approved.owner == fingerprint && approved.sheet == files.first() &&
                            approved.media == files.drop(1))
                        val intake = approved.start(signal)
                        val result = NexusCreatorTraining.runFull(app, intake, signal) { label ->
                            scope.launch { if (active === signal && !signal.isCanceled) message = label }
                        }
                        signal.throwIfCanceled()
                        require(result.get("profile") == "E09" && result.get("job") == approved.pin.job &&
                            result.get("approvalBinding") == approved.pin.binding && result.get("packageCreated") == false &&
                            result.get("qualityVerified") == false && result.get("accepted") == false)
                        val step = result.get("step") as Int
                        require(step in 4..16 && step % 4 == 0 && result.get("complete") == (step == 16))
                        if (step < 16) "Paused at step $step of 16. Review the same inputs to resume."
                        else {
                            val study = intake.retained(app, result, signal)
                            "Reopened the private Creator study · 16 steps · ${study.parameters} parameter tensors. " +
                                "No Executable was issued.\nRevision: ${study.revision}"
                        }
                    }
                    signal.throwIfCanceled()
                    message = status
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: LinkageError) {
                message = "The native Creator runtime could not load."
            } catch (failure: Exception) {
                message = when {
                    signal.isCanceled -> "Stopped. Review the same inputs to resume."
                    failure is NexusCreatorSpans.StorageUnavailable -> checkNotNull(failure.message)
                    approved == null -> "Check the owner key, signed lessons, permission dates and exact raw file sizes."
                    else -> "Could not verify or advance Creator. Restore the exact files and check permission before resuming."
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
        Text("Creator · Eight lessons", style = MaterialTheme.typography.titleMedium)
        if (active != null) {
            OutlinedButton(onClick = { active?.cancel() }) { Text("Stop") }
        } else if (current == null) {
            Text("The signed lesson sheet includes geometry and text. Choose its three separate originals as little-endian 32-bit floats in channel-first order, from −1 to 1. Compressed media won’t match.")
            OutlinedTextField(value = owner, onValueChange = { owner = it.trim().lowercase().take(65); message = "" }, enabled = free, singleLine = true,
                label = { Text("Independent owner key SHA-256") })
            for ((index, name) in listOf("signed Creator sheet", "image · 4 × 8 × 8",
                "audio · 2 × 256", "video · 4 × 4 × 8 × 8").withIndex()) {
                OutlinedButton(enabled = free, onClick = {
                    picking = index
                    picker.launch(if (index == 0) arrayOf("application/json", "text/plain") else arrayOf("*/*"))
                }) { Text((if (selected[index] == null) "Choose " else "Change ") + name) }
            }
            Button(enabled = free && NexusCorpusProtocol.sha.matches(owner) && selected.none { it == null },
                onClick = { run(null) }) { Text("Review signed lessons") }
        } else {
            Text("Construction · " + current.pin.derivative + " · 13 original sources")
            Text("Limits: " + current.approval.limits)
            Text("Approved private learning storage: "+NexusCreatorSpans.label(current.approval.maximumStorageBytes))
            Text("Expires " + DateFormat.getDateTimeInstance().format(Date(current.approval.end)) +
                " · excluded sources: " + current.approval.heldCount)
            Text("Selection SHA-256: " + current.approval.scopeSha, style = MaterialTheme.typography.bodySmall)
            Text("Start or resume 16 local steps. Retains the lessons, original observations and learned parameters privately. " +
                "Checkpoints every four steps · up to 128 MiB. No quality assessment or signing of an Executable.")
            Button(onClick = { run(current) }) { Text("Approve and acquire E09") }
            OutlinedButton(onClick = { review = null }) { Text("Edit inputs") }
        }
        if (message.isNotBlank()) Text(message)
    }
}
