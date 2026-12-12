package com.asterion.nexus

import android.os.CancellationSignal
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.asterion.nexus.NexusCreatorConstruction.Action
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** User-selected, foreground-only. No output text or authorization is put
 * in saved state, history, a notification, a package or a command field. */
@Composable
internal fun CreatorConstruction(link: NexusCreatorConstruction.Source, task: NexusCreatorTask,
                                 enabled: Boolean, busy: (Boolean) -> Unit) {
    val app = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val type = MaterialTheme.typography
    var state by remember { mutableStateOf<NexusCreatorConstruction.Snapshot?>(null) }
    var running by remember { mutableStateOf<CancellationSignal?>(null) }
    var status by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }

    fun stop() {
        confirm = false
        state = null
        running?.cancel()
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) stop() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); stop() }
    }
    fun work(action: Action) {
        if (running != null || !enabled || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val before = state
        if (action == Action.LEARN && (before == null || before.receipt?.resumable == false)) return
        if (action == Action.COMPARE && before?.receipt?.complete != true) return
        val signal = CancellationSignal()
        running = signal
        busy(true)
        state = null
        status = "Checking the original study, operator and learned weights…"
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    check(NexusCreatorJobs.history(app).tasks.singleOrNull { it.id == task.id } == task)
                    signal.throwIfCanceled()
                    NexusCreatorCore.construction(app,link,action,before?.receipt,signal) { line ->
                        scope.launch { if (running === signal && !signal.isCanceled) status = line.take(160) }
                    }
                }
                signal.throwIfCanceled()
                state = result
                status = if (result.receipt == null) "No separate program study yet." else ""
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: LinkageError) {
                status = "The native study runtime is unavailable."
            } catch (_: Exception) {
                status = if (signal.isCanceled) "Stopped. Inspect to reopen the last registered step."
                    else "Couldn’t verify the selected construction and its checkpoints. Reopen the original study."
            } finally {
                if (running === signal) { running = null; busy(false) }
            }
        }
    }

    HorizontalDivider()
    Text("Program construction",style = type.titleMedium)
    Text("See how File Creator links a learned weight to the operation that uses it.",style = type.bodyMedium)
    if (status.isNotBlank()) Text(status,Modifier.semantics { liveRegion = LiveRegionMode.Polite },style = type.bodyMedium)
    val observed = state
    val receipt = observed?.receipt
    if (running != null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        TextButton(onClick = ::stop) { Text("Stop at boundary") }
    } else if (observed == null) {
        TextButton(onClick = { work(Action.READ) },enabled = enabled) { Text("Inspect program bindings") }
    } else {
        if (receipt != null) {
            CreatorPin("Bound program",receipt.programDigest)
            CreatorPin("Program study",receipt.digest)
            Text(when {
                receipt.historical -> "Historical checkpoint only. Cannot train or compare."
                receipt.staged -> "Step " + receipt.step + " saved but not registered. Review before resuming."
                receipt.complete -> "16 / 16 steps · private study, not a signed File Creator."
                else -> receipt.step.toString() + " / 16 steps saved."
            },style = type.bodyMedium)
        }
        if (receipt?.resumable != false) OutlinedButton(onClick = { confirm = true },enabled = enabled) {
            Text(if (receipt == null) "Study these bindings" else "Review and resume program study")
        }
        if (receipt?.complete == true) {
            Text("Try a read-only continuation of the program’s output map. This checks one construction, not independent quality.",
                style = type.bodySmall)
            OutlinedButton(onClick = { work(Action.COMPARE) },enabled = enabled) { Text("Compare 64 bytes") }
            observed.comparison?.let { result ->
                Text("Matching prefix · " + result.prefix + " / 64 bytes",style = type.titleSmall)
                Text("Observed in the original",style = type.labelMedium)
                Text(result.expected,style = type.bodySmall,fontFamily = FontFamily.Monospace)
                Text("Generated text · never executed",style = type.labelMedium)
                Text(result.generated,style = type.bodySmall,fontFamily = FontFamily.Monospace)
                TextButton(onClick = { state = observed.copy(comparison = null) }) { Text("Clear comparison") }
            }
        }
    }
    if (confirm) {
        var consent by remember { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { confirm = false },title = { Text("Study the bound program?") },text = {
            Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement = Arrangement.spacedBy(10.dp)) {
                CreatorPin("Operator checkpoint",link.operatorDigest)
                Text("Read the 25 acquired tensors, their references and the operations that use them. Train a separate E09 sequence on those bindings. The source weights stay unchanged.")
                Text("Up to 16 local steps in four batches, up to 128 MiB of private storage. No media import, publication or approval. Leaving stops at a safe boundary.")
                if (receipt != null) Text("Register any pending step and run only the remaining steps.")
                Row(Modifier.fillMaxWidth().toggleable(consent) { consent = it }.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = consent,onCheckedChange = null)
                    Text("Allow this private learning step",Modifier.padding(start = 8.dp))
                }
            }
        },confirmButton = {
            Button(onClick = { confirm = false; work(Action.LEARN) },enabled = consent && enabled) {
                Text(if (receipt == null) "Allow and run" else "Allow and resume")
            }
        },dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
    }
}
