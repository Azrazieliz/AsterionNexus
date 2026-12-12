package com.asterion.nexus

import android.os.CancellationSignal
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.util.Locale

/** Read-only component inspection, never a renderer, a fallback predictor,
 * or a way to turn an E09 text fragment into a plan. */
internal data class NexusCreatorContinuation(val generated: String, val bytes: Int, val probability: Double) {
    companion object {
        val profiles = setOf("E07", "E09")

        fun study(task: NexusCreatorTask, profile: String) =
            profile in profiles && task.profile == profile && task.acquire && task.setup == null

        fun eligible(task: NexusCreatorTask, fit: NexusCreatorFit) =
            study(task, task.profile) && task.stage == NexusCreatorTask.Stage.PREPARED &&
                !fit.historical && !fit.staged && fit.continuationRequest != null &&
                fit.complete && fit.step == fit.steps && fit.steps == NexusCreatorCurriculum.STEPS &&
                fit.originals.size == task.originals.size && NexusCorpusProtocol.sha.matches(fit.digest) &&
                fit.approvalBinding == NexusCreatorFit.binding(task)

        // Never show a previous prompt's response as a result of a new request.
        fun read(task: NexusCreatorTask, fit: NexusCreatorFit, prompt: String, result: JSONObject): NexusCreatorContinuation {
            require(eligible(task, fit) && NexusCreatorCore.validSequenceText(prompt))
            require(result.get("job") == task.id && result.get("profile") == task.profile &&
                result.get("digest") == fit.digest && result.get("approvalBinding") == fit.approvalBinding &&
                result.get("requestSha256") == fit.continuationRequest &&
                result.get("promptSha256") == NexusCorpusProtocol.digest(prompt))
            val step = result.get("step")
            require(step == fit.step || step == fit.step.toLong())
            val text = result.get("generated") as String
            val count = result.get("byteCount")
            require(count is Int || count is Long)
            val bytes = (count as Number).toLong()
            // The core validates plain text, restricted controls and no effects.
            // Unlike a prompt, output can be all whitespace. Never trim it.
            require(bytes in 1..64 && text.toByteArray(Charsets.UTF_8).size == bytes.toInt())
            val probability = (result.get("topProbability") as Number).toDouble()
            require(probability.isFinite() && probability in 0.0..1.0)
            return NexusCreatorContinuation(text, bytes.toInt(), probability)
        }
    }
}

/** Keyed by exact task attempt and verified terminal checkpoint. Never
 * save the prompt or result to a Bundle, job journal, log or file. */
@Composable
internal fun CreatorSequenceCheck(task: NexusCreatorTask, fit: NexusCreatorFit, enabled: Boolean, busy: (Boolean) -> Unit) {
    val app = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val type = MaterialTheme.typography
    var prompt by remember { mutableStateOf("") }
    var reply by remember { mutableStateOf<NexusCreatorContinuation?>(null) }
    var running by remember { mutableStateOf<CancellationSignal?>(null) }
    var stopping by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf("") }
    var oversized by remember { mutableStateOf(false) }
    fun clear() {
        running?.let { stopping = true; it.cancel() }
        prompt = ""
        reply = null
        error = ""
        oversized = false
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) clear() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); clear() }
    }

    val valid = !oversized && NexusCreatorCore.validSequenceText(prompt)
    val idle = running == null
    HorizontalDivider()
    Text(if (task.profile == "E09") "Try structure continuation" else "Try writing continuation", style = type.titleMedium)
    Text("Read this checkpoint without training it. Nexus clears the prompt and result when you leave.",
        style = type.bodyMedium)
    if (task.profile == "E09") Text("The result is plain text, not an executable plan or a Knowledge file.",
        style = type.bodySmall)
    OutlinedTextField(prompt, {
        if (running == null) {
            oversized = it.length > 512
            if (!oversized) prompt = it
            reply = null
            error = ""
        }
    }, label = { Text("Starting text") }, enabled = enabled && idle, maxLines = 5,
        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false), modifier = Modifier.fillMaxWidth(),
        isError = oversized || (prompt.isNotEmpty() && !valid),
        supportingText = {
            val size = prompt.toByteArray(Charsets.UTF_8).size
            Text(when {
                oversized -> "Text wasn’t inserted. Use at most 512 UTF-8 bytes."
                prompt.isNotEmpty() && prompt.isBlank() -> "Include at least one non-space character."
                prompt.isNotEmpty() && size <= 512 && !valid -> "Remove unsupported or invisible controls."
                else -> size.toString() + " / 512 UTF-8 bytes"
            })
        })
    if (!idle) LinearProgressIndicator(Modifier.fillMaxWidth())
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Button(enabled = enabled && idle && valid, onClick = {
            if (running == null && !oversized && lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                val signal = CancellationSignal()
                running = signal
                busy(true)
                error = ""
                reply = null
                val source = prompt
                scope.launch {
                    try {
                        val result = withContext(Dispatchers.IO) {
                            NexusCreatorJobs.continueSequence(app, task, fit, source, signal)
                        }
                        if (running === signal && !signal.isCanceled) reply = result
                    } catch (cancelled: CancellationException) { throw cancelled }
                    catch (_: LinkageError) {
                        if (running === signal && !signal.isCanceled) error = "The native continuation runtime couldn’t load."
                    } catch (_: Exception) {
                        if (running === signal && !signal.isCanceled)
                            error = "This exact checkpoint couldn’t produce a verified continuation. No alternate source was used."
                    } finally {
                        if (running === signal) { running = null; stopping = false; busy(false) }
                    }
                }
            }
        }) { Text("Continue") }
        TextButton(onClick = ::clear, enabled = !stopping && (!idle || prompt.isNotEmpty() || oversized)) {
            Text(if (stopping) "Stopping…" else if (idle) "Clear" else "Stop")
        }
    }
    if (error.isNotBlank()) Text(error, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
    reply?.let { output ->
        Text("Continuation · " + output.bytes + " bytes", Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = type.labelLarge)
        if (output.generated.isBlank()) Text("Only whitespace was generated.", style = type.bodyMedium)
        SelectionContainer { Text(output.generated, fontFamily = if (task.profile == "E09") FontFamily.Monospace else null) }
        Text("First literal probability · " + String.format(Locale.ROOT, "%.5g", output.probability) +
            " · not a quality score", style = type.bodySmall)
    }
}
