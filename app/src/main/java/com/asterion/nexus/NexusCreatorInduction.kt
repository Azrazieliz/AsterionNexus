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
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale

/** A learning receipt for one derived component, never an Executable,
 * an E09 text continuation or a new type of Knowledge. */
internal data class NexusCreatorInduction(
    val job: String, val digest: String, val request: String, val step: Int, val steps: Int,
    val complete: Boolean, val staged: Boolean, val historical: Boolean, val loss: Double, val parameters: Long
) {
    val resumable get() = !historical && (staged || !complete)

    companion object {
        private val sources = (1..8).map { "E0" + it }.toSet()
        // This only filters history. It cannot certify eligibility or start work.
        fun candidate(task: NexusCreatorTask): Boolean = task.acquire && task.setup == null &&
            task.stage == NexusCreatorTask.Stage.PREPARED && task.profile in sources

        fun source(task: NexusCreatorTask, fit: NexusCreatorFit): NexusCreatorOperator.Source? {
            val request = fit.inductionRequest ?: return null
            if (!candidate(task) || fit.historical || fit.staged || !fit.complete || fit.step != fit.steps ||
                fit.steps != NexusCreatorCurriculum.STEPS || fit.originals.size != task.originals.size ||
                fit.approvalBinding != NexusCreatorFit.binding(task)) return null
            return NexusCreatorOperator.Source(task.id, task.profile, fit.approvalBinding, fit.digest, request)
        }

        fun read(parent: NexusCreatorOperator.Source, row: JSONObject): NexusCreatorInduction {
            val p = NexusCorpusProtocol
            require(row.get("parentJob") == parent.job && row.get("parentProfile") == parent.profile &&
                row.get("parentDigest") == parent.digest && row.get("parentApprovalBinding") == parent.binding &&
                row.get("job") == parent.child && row.get("profile") == "E09" &&
                row.get("component") == NexusCreatorOperator.COMPONENT && row.get("approvalBinding") == parent.approval)
            val roots = row.getJSONArray("originalDigests")
            require(roots.length() == 1 && roots.get(0) == parent.digest)
            val steps = NexusCreatorCurriculum.STEPS
            p.integer(row, "steps", steps.toLong(), steps.toLong())
            val step = p.integer(row, "step", 1, steps.toLong()).toInt()
            require(step % NexusCreatorCurriculum.CHECKPOINT == 0 && row.get("complete") == (step == steps))
            val digest = row.get("digest") as String
            val request = row.get("requestSha256") as String
            val loss = (row.get("loss") as Number).toDouble()
            require(p.sha.matches(digest) && p.sha.matches(request) && loss.isFinite())
            return NexusCreatorInduction(parent.child, digest, request, step, steps, step == steps,
                row.get("staged") as Boolean, row.get("historical") as Boolean, loss,
                p.integer(row, "parameterCount", 1, 1_000_000))
        }
    }
}

/** Foreground only: stop at a safe boundary on exit. Reopening this screen
 * never resumes a fit or repeats the previous confirmation. */
@Composable
internal fun CreatorInduction(parent: NexusCreatorOperator.Source, task: NexusCreatorTask, enabled: Boolean,
                              busy: (Boolean) -> Unit) {
    val app = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val type = MaterialTheme.typography
    var inspected by remember { mutableStateOf(false) }
    var saved by remember { mutableStateOf<NexusCreatorInduction?>(null) }
    var active by remember { mutableStateOf<CancellationSignal?>(null) }
    var stopping by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var confirming by remember { mutableStateOf(false) }

    fun stop() {
        confirming = false
        active?.let { stopping = true; it.cancel() }
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) stop() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); stop() }
    }

    fun work(learn: Boolean) {
        if (active != null || !enabled || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val before = saved
        if (learn && (!inspected || before?.resumable == false)) return
        val signal = CancellationSignal()
        active = signal
        busy(true)
        inspected = false
        saved = null
        status = "Checking the exact source and File Creator checkpoint…"
        scope.launch {
            try {
                val receipt = withContext(Dispatchers.IO) {
                    fun inspect(): NexusCreatorInduction? {
                        signal.throwIfCanceled()
                        return NexusCreatorCore.induction(app, parent.job, parent.profile, parent.binding,
                            parent.digest, signal)?.let { NexusCreatorInduction.read(parent, it) }
                    }
                    val current = inspect()
                    if (!learn) return@withContext current
                    check(current == before && current?.resumable != false)
                    check(NexusCreatorJobs.history(app).tasks.singleOrNull { it.id == task.id } == task)
                    signal.throwIfCanceled()
                    val result = NexusCreatorCore.induce(app, parent.job, parent.profile, parent.binding,
                        parent.digest, signal) { line ->
                        scope.launch { if (active === signal && !signal.isCanceled) status = line.take(160) }
                    }
                    // The core reopens the enrolled child under the parent lock
                    // before returning. Do not replay a second optimizer step.
                    NexusCreatorInduction.read(parent, result)
                }
                signal.throwIfCanceled()
                saved = receipt
                inspected = true
                status = if (receipt == null) "No File Creator study for this checkpoint yet." else ""
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: LinkageError) {
                status = "The File Creator study runtime is unavailable."
            } catch (_: Exception) {
                status = if (signal.isCanceled) "Stopped. Inspect again to see the last retained checkpoint."
                    else "Couldn’t verify this linked study. Reopen the source and inspect before resuming."
            } finally {
                if (active === signal) { active = null; stopping = false; busy(false) }
            }
        }
    }

    val receipt = saved
    HorizontalDivider()
    Text("File Creator · learning from this construction", style = type.titleMedium)
    if (status.isNotBlank()) Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = type.bodyMedium)
    if (active != null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        TextButton(onClick = ::stop, enabled = !stopping) { Text(if (stopping) "Stopping…" else "Stop") }
    } else if (!inspected) {
        TextButton(onClick = { work(false) }, enabled = enabled) { Text("Inspect linked E09 study") }
    } else {
        if (receipt != null) {
            when {
                receipt.historical -> Text("Historical receipt only. This study cannot be resumed.")
                receipt.staged -> Text("Step " + receipt.step + " is saved but not registered. Confirmation is needed to finish.")
                else -> {
                    Text("Step " + receipt.step + " / " + receipt.steps + " · " + receipt.parameters + " parameters")
                    Text("Training loss · " + String.format(Locale.ROOT, "%.5g", receipt.loss))
                    if (receipt.complete) Text("This component study is complete. It is not a signed File Creator or a quality result.")
                }
            }
            CreatorPin("E09 study", receipt.job)
            CreatorPin("Study checkpoint", receipt.digest)
        }
        if (receipt != null && receipt.complete && !receipt.staged && !receipt.historical) {
            val link = NexusCreatorConstruction.Source(parent,receipt.request,receipt.digest)
            key(link) { CreatorConstruction(link,task,enabled,busy) }
        }
        if (receipt?.resumable != false)
            OutlinedButton(onClick = { confirming = true }, enabled = enabled) {
                Text(if (receipt == null) "Study this construction with File Creator" else "Review and resume E09 study")
            }
    }

    if (confirming) {
        var consent by remember { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { confirming = false }, title = {
            Text(if (receipt == null) "Train this E09 component?" else "Resume this E09 component?")
        }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(parent.profile + " · " + task.objective)
                CreatorPin("Source checkpoint", parent.digest)
                Text("Use only this construction’s verified operations and parameter and optimizer measurements. Its private data is rechecked. No original media is copied or fetched.")
                Text("E09 studies operation types, constraints and costs. Up to 16 local steps in four stages, with up to 128 MiB of private sample and optimizer storage. Leaving stops work at a safe boundary.")
                if (receipt != null) Text("Register any pending step and run only the remaining steps.")
                Text("This keeps a separate study. It does not replace the source, publish a file or establish quality.")
                Row(Modifier.fillMaxWidth().toggleable(consent) { consent = it }.heightIn(min = 48.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = consent, onCheckedChange = null)
                    Text("Allow this private E09 learning step", Modifier.padding(start = 8.dp))
                }
            }
        }, confirmButton = {
            Button(onClick = { confirming = false; work(true) }, enabled = consent && enabled) {
                Text(if (receipt == null) "Allow and run" else "Allow and resume")
            }
        }, dismissButton = { TextButton(onClick = { confirming = false }) { Text("Cancel") } })
    }
}
