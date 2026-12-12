package com.asterion.nexus

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale

/** Initial fitting is consented separately from retaining evidence. Its local
 * progress and parameter digests never occupy an Asterion revision field. */
internal data class NexusCreatorFit(
    val step: Int, val steps: Int, val complete: Boolean, val digest: String,
    val objective: String, val loss: Double, val parameterCount: Long, val originals: List<String>,
    val approvalBinding: String, val continuationRequest: String?, val inductionRequest: String?,
    val historical: Boolean, val staged: Boolean, val mesh: NexusCreatorMesh.Observation? = null
) {
    val resumable get() = !historical && (!complete || staged)

    companion object {
        private val p = NexusCorpusProtocol
        fun binding(task: NexusCreatorTask): String {
            require(task.acquire && task.setup == null)
            return p.digest(JSONObject().put("request", task.id).put("profile", task.profile)
                .put("objective", task.objective).put("setup", JSONObject.NULL).put("acquire", true)
                .put("originals", JSONArray(task.originals.map { p.digest(it.uri) })))
        }
        fun read(task: NexusCreatorTask, row: JSONObject): NexusCreatorFit {
            require(row.getString("approvalBinding") == binding(task) && row.getString("profile") == task.profile)
            val digests = row.getJSONArray("originalDigests")
            require(row.getInt("originalCount") == task.originals.size && digests.length() == task.originals.size)
            val pins = List(digests.length()) { digests.getString(it) }
            require(pins.all { p.sha.matches(it) } && pins.distinct().size == pins.size)
            // Older checkpoints are still inspectable, but no continuation may
            // be inferred from a job label, profile or parameter count.
            val historical = if (row.has("historical")) row.get("historical") as Boolean else false
            val staged = if (row.has("staged")) row.get("staged") as Boolean else false
            fun admitted(capability: String) = if (row.opt("historical") == false && row.opt("staged") == false &&
                row.opt(capability) == true)
                (row.opt("requestSha256") as? String)?.takeIf { p.sha.matches(it) } else null
            val value = NexusCreatorFit(row.getInt("step"), row.getInt("steps"),
                row.get("complete") as Boolean, row.getString("digest"), row.getString("objective"),
                row.getDouble("loss"), row.getLong("parameterCount"), pins,
                row.getString("approvalBinding"), admitted("continuationSupported"),
                admitted("inductionSupported"), historical, staged)
            require(value.steps == NexusCreatorCurriculum.STEPS && value.step in 1..value.steps &&
                value.step % NexusCreatorCurriculum.CHECKPOINT == 0 && value.complete == (value.step == value.steps))
            require(p.sha.matches(value.digest) && value.loss.isFinite() && value.parameterCount > 0)
            require(value.objective.isNotBlank() && value.objective.length <= 256)
            return if (task.profile == "E03") value.copy(mesh = NexusCreatorMesh.observation(task, value, row))
                else value
        }

        fun component(profile: String, currentPlan: Boolean = true): String = when (profile) {
            "E01" -> "Drawing · colour flow"
            "E02" -> "Scene · radiance flow"
            "E03" -> if (currentPlan) "Geometry · mesh events, vertex positions, normals and face connections"
                else "Geometry · retained signed study"
            "E04" -> "Animation · motion continuation"
            "E05" -> if (currentPlan) "Sound · stereo continuation, measured gain envelopes"
                else "Audio · stereo continuation"
            "E06" -> if (currentPlan) "Voice · waveform continuation, next-block acoustics"
                else "Voice · waveform continuation"
            "E07" -> "Writing · next text unit"
            "E08" -> if (currentPlan) "Perception · match image regions or learn a subject mask"
                else "Perception · retained signed study"
            "E09" -> "File Creator · structure continuation"
            else -> error("Unknown learning component")
        } + if (currentPlan && profile in NexusCreatorCodec.supported) " and codec reconstruction" else ""

        fun needs(profile: String): String = when (profile) {
            "E01", "E02" -> "Opaque PNG, JPEG or WebP images, at least 8 × 8 pixels"
            "E08" -> "Opaque PNG, JPEG or WebP images with spatial colour variation (8 × 8 or larger), " +
                "or construction ZIPs with image.png, a matching black-and-white subject-mask.png " +
                "(16–1024 pixels per side) and construction.txt. One input type per study. No review labels."
            "E03" -> "Wavefront OBJ meshes, at least 16 triangular faces"
            "E04" -> "Calibrated two-hinge ZIP: at least 17 RGB frames, rig, camera, clock and SHA-256 manifest"
            "E05", "E06" -> "PCM16 WAV, mono or stereo, 8–192 kHz, at least 32 sample frames. Use one sample rate for all files"
            "E07" -> "UTF-8 text, at least 32 bytes"
            "E09" -> "Structured UTF-8 text such as JSON or source, at least 32 bytes"
            else -> error("Only an Executable can use this acquisition path")
        } + if (profile == "E04") " · 16 MiB per archive" else " · 4 MiB per file"
    }
}

@Composable
internal fun CreatorFitStatus(task: NexusCreatorTask, enabled: Boolean, resume: () -> Unit, repair: (() -> Unit)?) {
    val app = LocalContext.current.applicationContext
    var reload by remember { mutableIntStateOf(0) }
    var ready by remember { mutableStateOf(false) }
    var failed by remember { mutableStateOf(false) }
    var fit by remember { mutableStateOf<NexusCreatorFit?>(null) }
    var expanded by remember { mutableStateOf(false) }
    LaunchedEffect(task.workName, reload) {
        ready = false
        failed = false
        fit = null
        try {
            fit = withContext(Dispatchers.IO) {
                NexusCreatorCore.acquisition(app, task.id)?.let { NexusCreatorFit.read(task, it) }
            }
            ready = true
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { failed = true }
        catch (_: LinkageError) { failed = true }
    }
    HorizontalDivider()
    Text("Private learning", style = MaterialTheme.typography.titleMedium)
    // Do not retrospectively label older checkpoints with today's codec objective.
    Text(NexusCreatorFit.component(task.profile, currentPlan = false), style = MaterialTheme.typography.bodyMedium)
    val checkpoint = fit
    when {
        failed -> {
            Text("Couldn’t verify this job’s exact learning checkpoint. The saved data was kept.",
                color = MaterialTheme.colorScheme.error)
            TextButton(onClick = { reload++ }) { Text("Retry inspection") }
        }
        !ready -> LinearProgressIndicator(Modifier.fillMaxWidth())
        checkpoint == null -> Text("No learning checkpoint is available yet.")
        checkpoint.historical -> {
            Text("Historical record only · the reported sample number does not match the signed sample order. " +
                "This study was kept, but cannot be resumed or used for inference. Start a new request to run another study.",
                style = MaterialTheme.typography.bodyMedium)
            CreatorPin("Historical digest", checkpoint.digest)
        }
        checkpoint.staged -> {
            Text("Step " + checkpoint.step + " / " + checkpoint.steps + " was saved but not registered. " +
                "Review and resume to register this exact step and finish any remaining learning. Inspection changes nothing.",
                style = MaterialTheme.typography.bodyMedium)
            CreatorPin("Pending checkpoint digest", checkpoint.digest)
        }
        else -> {
            Text("Step " + checkpoint.step + " / " + checkpoint.steps + " · " + checkpoint.parameterCount + " parameters")
            LinearProgressIndicator(progress = { checkpoint.step.toFloat() / checkpoint.steps }, modifier = Modifier.fillMaxWidth())
            Text("Training loss · " + checkpoint.objective + " · " + String.format(Locale.ROOT, "%.5g", checkpoint.loss))
            Text(if (checkpoint.complete) "Bounded fit complete. This is not a signed Executable or a benchmark result. A new experiment needs a new request."
                else "A partial checkpoint isn’t a signed Executable or a quality result.", style = MaterialTheme.typography.bodyMedium)
            CreatorPin("Checkpoint digest", checkpoint.digest)
            var learning by remember { mutableStateOf(false) }
            var reading by remember { mutableStateOf(false) }
            if (checkpoint.complete && NexusCreatorContinuation.study(task, task.profile)) {
                if (NexusCreatorContinuation.eligible(task, checkpoint)) {
                    key(task.workName, checkpoint.digest) {
                        CreatorSequenceCheck(task, checkpoint, enabled && !learning) { reading = it }
                    }
                } else Text(if (task.stage != NexusCreatorTask.Stage.PREPARED)
                    "This attempt did not finish normally. Its checkpoint is for inspection only."
                    else "This checkpoint and runtime don’t support a verified text continuation.",
                    style = MaterialTheme.typography.bodyMedium)
            }
            if (checkpoint.mesh != null)
                key(task.workName, checkpoint.digest) {
                    CreatorMeshPreview(task, checkpoint, enabled && !learning) { reading = it }
                }
            val source = remember(task, checkpoint) { NexusCreatorInduction.source(task, checkpoint) }
            if (source != null) key(source.child) { CreatorInduction(source, task, enabled && !reading) { learning = it } }
            else if (checkpoint.complete && NexusCreatorInduction.candidate(task))
                Text("This checkpoint and runtime can’t supply a File Creator construction study.",
                    style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { expanded = !expanded }) { Text(if (expanded) "Hide original fingerprints" else "Show original fingerprints") }
            if (expanded) checkpoint.originals.forEachIndexed { index, digest ->
                CreatorPin(task.originals[index].label, digest)
            }
        }
    }
    if (ready && checkpoint?.resumable != false && task.canResume) {
        Button(onClick = resume, enabled = enabled) { Text("Review and resume private fit") }
        if (repair != null)
            TextButton(onClick = repair, enabled = enabled) { Text("Restore document access") }
    }
}
