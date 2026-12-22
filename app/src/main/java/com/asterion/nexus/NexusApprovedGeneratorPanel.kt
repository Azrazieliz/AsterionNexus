package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

/** These ordinary tools accept only a compatible, authorized Knowledge task. */
internal object NexusOrdinaryAudioWriting {
    fun applies(profile: String) = profile in setOf("E05", "E06", "E07")
    fun tool(profile: String): String = when (profile) {
        "E05" -> "Sound"
        "E06" -> "Voice"
        "E07" -> "Writing"
        else -> error("Not an audio or writing tool.")
    }
    fun types(profile: String): Set<String> = if (profile == "E07") NexusSignedWritingContract.profiles
        else setOf(NexusApprovedAudioTask.carrierProfile(profile))
    fun outputMime(profile: String) = if (profile == "E07") "text/plain" else "audio/wav"
}

private sealed interface GeneratorInput {
    data class Picked(val uri: Uri) : GeneratorInput
    data class Retained(val row: NexusSignedCarrierStage.RetainedChoice) : GeneratorInput
}

private class NoApprovedGenerator : IllegalStateException()
private const val STOPPED = "Stopped waiting. Check saved results if creation already finished."
private data class GeneratedWork(val item: NexusIntegratedResults.Saved, val notice: String)

/** A single explicit Create action owns the exact private input, checks the
 * saved general edition, and invokes the existing signed production route.
 * The stage is not retained in UI state and cannot outlive this work. */
private fun createFromKnowledge(app: Context, profile: String, project: String, source: GeneratorInput,
                                signal: CancellationSignal, progress: (String) -> Unit): GeneratedWork {
    val revision = NexusIntegratedExecutables.reopenSavedGeneralEdition(app, profile, signal) ?: throw NoApprovedGenerator()
    val pin = revision.binding
    require(!revision.candidate && pin.kind == "integrated" && pin.profile == profile)
    require(NexusMeasuredProduction.current(app, pin, null) == null)
    signal.throwIfCanceled()
    val result = if (profile != "E07") {
        val audio = when (source) {
            is GeneratorInput.Picked -> NexusApprovedAudioTask.prepare(app, pin, project, source.uri, signal)
            is GeneratorInput.Retained -> NexusApprovedAudioTask.prepare(app, pin, project, source.row, signal)
        }
        audio.use { approved ->
            signal.throwIfCanceled()
            progress("Creating…")
            GeneratedWork(approved.run(app, signal, progress), "WAV saved.")
        }
    } else {
        val types = NexusSignedWritingContract.profiles
        val original = when (source) {
            is GeneratorInput.Picked -> NexusSignedCarrierStage.stage(app, source.uri, pin, types, signal)
            is GeneratorInput.Retained -> NexusSignedCarrierStage.fromRetained(app, source.row, pin, project, types, signal)
        }
        original.use { stage ->
            val checked = NexusSignedWritingTask.inspect(app, pin, NexusSignedWritingTask.Source.Picked(stage), project, signal)
            signal.throwIfCanceled()
            progress("Creating…")
            val written = NexusSignedWritingTask.run(app, pin, project, checked, signal, progress)
            GeneratedWork(written.saved, written.notice)
        }
    }
    val item = result.item
    require(item.profile == pin.profile && item.namespace == pin.namespace && item.revision == pin.revision &&
        item.producer == pin.sha && item.project.orEmpty() == project && item.mime == NexusOrdinaryAudioWriting.outputMime(profile))
    signal.throwIfCanceled()
    return result
}

/** Choosing an exact saved input or a file through the labelled Create
 * picker submits that input; showing the panel only lists compatible files. */
@Composable
internal fun NexusApprovedGeneratorPanel(activity: Activity, profile: String, project: String, idle: Boolean = true) {
    require(NexusOrdinaryAudioWriting.applies(profile))
    key(profile, project) {
        ApprovedGeneratorContent(activity, profile, project, idle)
    }
}

@Composable
private fun ApprovedGeneratorContent(activity: Activity, profile: String, project: String, idle: Boolean) {
    val app = activity.applicationContext
    val scope = rememberCoroutineScope()
    val owner = LocalLifecycleOwner.current.lifecycle
    val tool = NexusOrdinaryAudioWriting.tool(profile)
    val types = remember(profile) { NexusOrdinaryAudioWriting.types(profile) }
    val isIdle by rememberUpdatedState(idle)
    var action by remember { mutableStateOf<CancellationSignal?>(null) }
    var resumed by remember(owner) { mutableStateOf(owner.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var awaitingFile by rememberSaveable { mutableStateOf(false) }
    var pickedFile by remember { mutableStateOf<Uri?>(null) }
    var savedIsPrevious by rememberSaveable { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var savedToken by rememberSaveable { mutableStateOf<String?>(null) }
    var savedTitle by rememberSaveable { mutableStateOf("") }

    fun foreground() = !activity.isFinishing && !activity.isDestroyed &&
        owner.currentState.isAtLeast(Lifecycle.State.RESUMED)
    fun allowed(signal: CancellationSignal) = action === signal && !signal.isCanceled && foreground()

    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> resumed = true
                Lifecycle.Event.ON_PAUSE -> {
                    resumed = false
                    action?.let {
                        if (status.isNotBlank()) status = STOPPED
                        it.cancel()
                    }
                }
                else -> Unit
            }
        }
        owner.addObserver(observer)
        onDispose {
            owner.removeObserver(observer)
            action?.cancel()
        }
    }
    BackHandler(enabled = action != null) { action?.cancel() }

    fun perform(start: String, failure: String, work: suspend (CancellationSignal) -> Unit) {
        if (action != null || !isIdle || !foreground()) return
        val signal = CancellationSignal()
        action = signal
        status = start
        scope.launch {
            try { work(signal) }
            catch (cancelled: CancellationException) { signal.cancel(); throw cancelled }
            catch (_: NoApprovedGenerator) {
                if (allowed(signal))
                    status = "No approved $tool edition could be opened. Restore it in Asterion Files, then choose Knowledge again."
            }
            catch (_: LinkageError) {
                if (allowed(signal)) status = "This build can’t open the matching native $tool runtime."
            }
            catch (_: OperationCanceledException) {
                if (action === signal && foreground()) status = STOPPED
            }
            catch (_: Exception) {
                if (action === signal && foreground())
                    status = if (signal.isCanceled) STOPPED else failure
            }
            finally {
                if (action === signal) action = null
            }
        }
    }

    fun create(input: GeneratorInput) {
        if (action != null || awaitingFile || pickedFile != null || !isIdle || !foreground()) return
        savedIsPrevious = savedToken != null
        perform("Checking Knowledge…", "Couldn’t create from this Knowledge. Choose a compatible file with an approved $tool task.") { signal ->
            val produced = runInterruptible(Dispatchers.IO) {
                createFromKnowledge(app, profile, project, input, signal) { message ->
                    scope.launch { if (allowed(signal)) status = message }
                }
            }
            if (allowed(signal)) {
                savedToken = NexusResultReference.save(app, produced.item)
                savedTitle = produced.item.name
                savedIsPrevious = false
                status = produced.notice
            }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (awaitingFile) {
            awaitingFile = false
            pickedFile = uri
        }
    }
    LaunchedEffect(pickedFile, resumed, action == null, idle) {
        val uri = pickedFile ?: return@LaunchedEffect
        if (!resumed || !isIdle || !foreground() || action != null) return@LaunchedEffect
        pickedFile = null
        create(GeneratorInput.Picked(uri))
    }

    val enabled = idle && resumed && action == null && !awaitingFile && pickedFile == null
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        GeneratorKnowledgeInputs(app, project, types, enabled, resumed, pick = {
            if (action == null && !awaitingFile && pickedFile == null && isIdle && foreground()) {
                awaitingFile = true
                try { picker.launch(arrayOf(NexusAsterionPackage.MIME, "application/octet-stream")) }
                catch (_: android.content.ActivityNotFoundException) {
                    awaitingFile = false
                    status = "File picker unavailable."
                }
            }
        }, selected = { row -> create(GeneratorInput.Retained(row)) })
        if (action != null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick = { action?.cancel() }) { Text("Stop") }
        }
        if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall)
        savedToken?.let { token ->
            val previous = savedIsPrevious
            if (savedTitle.isNotBlank()) Text(savedTitle, style = MaterialTheme.typography.titleSmall, maxLines = 2)
            TextButton(enabled = enabled, onClick = {
                perform("Checking saved result…", "The exact saved result is unavailable. No other version was opened.") { signal ->
                    val (exact, uri) = runInterruptible(Dispatchers.IO) {
                        val item = NexusResultReference.reopen(app, profile, token)
                        require(item.project.orEmpty() == project && item.mime == NexusOrdinaryAudioWriting.outputMime(profile))
                        val (live, file) = NexusIntegratedResults.resolve(app, NexusIntegratedResults.uri(app, item))
                        require(live == item)
                        NexusIntegratedResults.verify(file, item, signal)
                        item to NexusGeneratedAudioPlayback.openUri(app, item)
                    }
                    if (allowed(signal)) {
                        status = ""
                        val title = exact.name + "." + exact.file.substringAfterLast('.')
                        if (profile == "E07") activity.startActivity(Intent(activity, NexusReaderActivity::class.java)
                            .setDataAndType(uri, exact.mime).putExtra("title", title)
                            .putExtra("reader_selected_identity", exact.writingReaderBinding().identity()))
                        else NexusFileOpen.open(activity, uri, exact.mime, title)
                    }
                }
            }) { Text(if (profile == "E07") {
                if (previous) "Read previous document" else "Read saved document"
            } else if (previous) "Listen to previous result" else "Listen to saved result") }
        }
        TextButton(enabled = enabled, onClick = {
            if (foreground()) activity.startActivity(NexusExecutableResultsActivity.intent(activity, profile, project))
        }) { Text(when (profile) {
            "E05" -> "Saved sounds"
            "E06" -> "Saved Voice performances"
            else -> "Saved documents"
        }) }
    }
}

@Composable
private fun GeneratorKnowledgeInputs(app: Context, project: String, types: Set<String>, enabled: Boolean,
                                     resumed: Boolean, pick: () -> Unit,
                                     selected: (NexusSignedCarrierStage.RetainedChoice) -> Unit) {
    var candidates by remember { mutableStateOf<NexusSignedCarrierStage.RetainedList?>(null) }
    var failed by remember { mutableStateOf(false) }
    LaunchedEffect(resumed) {
        if (!resumed || candidates != null) return@LaunchedEffect
        val signal = CancellationSignal()
        try {
            failed = false
            candidates = runInterruptible(Dispatchers.IO) { NexusSignedCarrierStage.choices(app, project, types, signal) }
        } catch (cancelled: CancellationException) {
            signal.cancel()
            throw cancelled
        } catch (_: Exception) {
            if (!signal.isCanceled) failed = true
        }
    }
    Text("Create with Knowledge", style = MaterialTheme.typography.titleMedium)
    Text(types.joinToString(" · ") { code -> code + " " + NexusInitialBaselines.profiles.getValue(code) },
        style = MaterialTheme.typography.labelMedium)
    val retained = candidates
    when {
        failed -> Text("Saved Knowledge could not be read.")
        retained == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
        retained.rows.isEmpty() -> Text("No matching saved Knowledge in this project.")
        // The parent is a vertical page. The saved choices have their own bounded viewport.
        else -> LazyColumn(Modifier.heightIn(max = 280.dp)) {
            items(retained.rows, key = { row ->
                with(row.pin) { "$kind:$namespace:$profile:$revision:$sha:" + key }
            }) { entry ->
                TextButton(onClick = { selected(entry) }, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
                    Column {
                        Text("Create with " + entry.label, maxLines = 2)
                        Text(entry.pin.profile + " · " + entry.pin.revision.take(12),
                            style = MaterialTheme.typography.labelSmall)
                    }
                }
            }
        }
    }
    OutlinedButton(onClick = pick, enabled = enabled, modifier = Modifier.fillMaxWidth()) {
        Text("Choose Knowledge file and create")
    }
}
