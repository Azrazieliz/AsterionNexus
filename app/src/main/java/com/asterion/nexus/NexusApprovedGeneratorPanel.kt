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
import java.io.Closeable
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference

/** The normal screen owns selection and Generate, not an edition manager.
 * An installed or retained package is checked only after an explicit selection. */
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
    val label: String
    data class Picked(val uri: Uri) : GeneratorInput { override val label = "Selected Knowledge file" }
    data class Retained(val row: NexusSignedCarrierStage.RetainedChoice) : GeneratorInput {
        override val label get() = row.label
    }
}
private class NoApprovedGenerator : IllegalStateException()
private const val STOPPED = "Stopped waiting. Check saved results if generation already finished."
private data class GeneratedWork(val item: NexusIntegratedResults.Saved, val notice: String)

/** Closing the workspace revokes its selection. A staged writing original is
 * released only after an already-running native reader exits. */
private class ReadyGenerator(
    val label: String, val detail: String,
    private val receiver: NexusPrivateReviewSource.Binding, private val project: String,
    private val resources: Closeable, private val produce: (CancellationSignal, (String) -> Unit) -> GeneratedWork,
) : Closeable {
    private val state = AtomicInteger(0)
    override fun close() {
        while (true) when (val from = state.get()) {
            0 -> if (state.compareAndSet(from, 3)) { resources.close(); return }
            1 -> if (state.compareAndSet(from, 2)) return
            else -> return
        }
    }

    fun generate(signal: CancellationSignal, progress: (String) -> Unit): GeneratedWork {
        check(state.compareAndSet(0, 1)) { "Choose the Knowledge again." }
        try {
            signal.throwIfCanceled()
            val result = produce(signal, progress)
            val item = result.item
            require(item.profile == receiver.profile && item.namespace == receiver.namespace &&
                item.revision == receiver.revision && item.producer == receiver.sha &&
                item.project.orEmpty() == project && item.mime == NexusOrdinaryAudioWriting.outputMime(receiver.profile))
            signal.throwIfCanceled()
            return result
        } finally {
            if (!state.compareAndSet(1, 0) && state.compareAndSet(2, 3)) resources.close()
        }
    }
}

private fun prepareGeneration(app: Context, profile: String, project: String, source: GeneratorInput,
                              signal: CancellationSignal): ReadyGenerator {
    val revision = NexusIntegratedExecutables.reopenSavedGeneralEdition(app, profile, signal) ?: throw NoApprovedGenerator()
    val pin = revision.binding
    require(!revision.candidate && pin.kind == "integrated" && pin.profile == profile)
    require(NexusMeasuredProduction.current(app, pin, null) == null)
    signal.throwIfCanceled()
    if (profile != "E07") {
        val audio = when (source) {
            is GeneratorInput.Picked -> NexusApprovedAudioTask.prepare(app, pin, project, source.uri, signal)
            is GeneratorInput.Retained -> NexusApprovedAudioTask.prepare(app, pin, project, source.row, signal)
        }
        try {
            return ReadyGenerator(source.label, audio.summary(), pin, project, audio) { run, progress ->
                GeneratedWork(audio.run(app, run, progress), "WAV saved.")
            }
        } catch (failure: Throwable) {
            audio.close()
            throw failure
        }
    }
    val types = NexusSignedWritingContract.profiles
    val original = when (source) {
        is GeneratorInput.Picked -> NexusSignedCarrierStage.stage(app, source.uri, pin, types, signal)
        is GeneratorInput.Retained -> NexusSignedCarrierStage.fromRetained(app, source.row, pin, project, types, signal)
    }
    try {
        val checked = NexusSignedWritingTask.inspect(app, pin, NexusSignedWritingTask.Source.Picked(original), project, signal)
        val part = checked.accepted.revision?.section
        return ReadyGenerator(source.label, if (part == null) "Writing task verified" else "Approved correction · passage $part",
            pin, project, original) { run, progress ->
            val saved = NexusSignedWritingTask.run(app, pin, project, checked, run, progress)
            GeneratedWork(saved.saved, saved.notice)
        }
    } catch (failure: Throwable) {
        original.close()
        throw failure
    }
}

/** Safe as a child of the host's lazy list: only the explicit chooser
 * owns a bounded scrolling surface. No task starts in a launched effect
 * until a real picker result has been selected and Nexus is foreground. */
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
    val held = remember { AtomicReference<ReadyGenerator?>() }
    var selected by remember { mutableStateOf<ReadyGenerator?>(null) }
    var action by remember { mutableStateOf<CancellationSignal?>(null) }
    var choose by remember { mutableStateOf(false) }
    var resumed by remember(owner) { mutableStateOf(owner.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var pickedFile by remember { mutableStateOf<Uri?>(null) }
    var status by remember { mutableStateOf("") }
    var savedToken by rememberSaveable { mutableStateOf<String?>(null) }
    var savedTitle by rememberSaveable { mutableStateOf("") }
    var latestFor by remember { mutableStateOf<ReadyGenerator?>(null) }

    fun foreground() = !activity.isFinishing && !activity.isDestroyed &&
        owner.currentState.isAtLeast(Lifecycle.State.RESUMED)
    fun allowed(signal: CancellationSignal) = action === signal && !signal.isCanceled && foreground()

    DisposableEffect(owner) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> resumed = true
                Lifecycle.Event.ON_PAUSE -> {
                    resumed = false
                    choose = false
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
            runCatching { held.getAndSet(null)?.close() }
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

    fun select(input: GeneratorInput) {
        if (action != null || !isIdle || !foreground()) return
        // Failed new selection must not leave the old Generate authority active.
        selected = null
        runCatching { held.getAndSet(null)?.close() }
        perform("Checking Knowledge…", "This file could not be opened as an approved task for $tool. Choose Knowledge again.") { signal ->
            val unclaimed = AtomicReference<ReadyGenerator?>()
            try {
                val checked = runInterruptible(Dispatchers.IO) {
                    prepareGeneration(app, profile, project, input, signal).also { unclaimed.set(it) }
                }
                signal.throwIfCanceled()
                if (allowed(signal)) {
                    check(unclaimed.compareAndSet(checked, null))
                    held.set(checked)
                    selected = checked
                    status = ""
                }
            } finally { runCatching { unclaimed.getAndSet(null)?.close() } }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) pickedFile = uri
    }
    LaunchedEffect(pickedFile, resumed, action == null, idle) {
        val uri = pickedFile ?: return@LaunchedEffect
        if (!resumed || !isIdle || !foreground() || action != null) return@LaunchedEffect
        pickedFile = null
        select(GeneratorInput.Picked(uri))
    }

    val enabled = idle && action == null
    if (choose && resumed) GeneratorKnowledgeDialog(app, project, types, dismiss = { choose = false },
        pick = {
            choose = false
            try { picker.launch(arrayOf(NexusAsterionPackage.MIME, "application/octet-stream")) }
            catch (_: android.content.ActivityNotFoundException) { status = "File picker unavailable." }
        }, selected = { row ->
            choose = false
            select(GeneratorInput.Retained(row))
        })
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(9.dp)) {
        OutlinedButton(onClick = { choose = true }, modifier = Modifier.fillMaxWidth(), enabled = enabled) {
            Text(if (selected == null) "Choose Knowledge" else "Change Knowledge")
        }
        selected?.let { exact ->
            Text(exact.label, style = MaterialTheme.typography.titleSmall)
            Text(exact.detail, style = MaterialTheme.typography.bodySmall)
        }
        Button(enabled = enabled && selected != null, modifier = Modifier.fillMaxWidth(), onClick = {
            val exact = selected ?: return@Button
            perform("Generating…", "The approved task couldn’t finish. Recheck its Knowledge or try again.") { signal ->
                val produced = runInterruptible(Dispatchers.IO) {
                    exact.generate(signal) { message -> scope.launch { if (allowed(signal)) status = message } }
                }
                if (allowed(signal)) {
                    savedToken = NexusResultReference.save(app, produced.item)
                    savedTitle = produced.item.name
                    latestFor = exact
                    status = produced.notice
                }
            }
        }) { Text("Generate") }
        if (action != null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick = { action?.cancel() }) { Text("Stop") }
        }
        if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall)
        savedToken?.let { token ->
            val previous = selected != null && latestFor !== selected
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
private fun GeneratorKnowledgeDialog(app: Context, project: String, types: Set<String>, dismiss: () -> Unit,
                                     pick: () -> Unit, selected: (NexusSignedCarrierStage.RetainedChoice) -> Unit) {
    var candidates by remember { mutableStateOf<NexusSignedCarrierStage.RetainedList?>(null) }
    var failed by remember { mutableStateOf(false) }
    val signal = remember { CancellationSignal() }
    DisposableEffect(signal) { onDispose { signal.cancel() } }
    LaunchedEffect(signal) {
        try {
            candidates = runInterruptible(Dispatchers.IO) { NexusSignedCarrierStage.choices(app, project, types, signal) }
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (!signal.isCanceled) failed = true }
    }
    AlertDialog(onDismissRequest = dismiss, title = { Text("Choose Knowledge") }, text = {
        val retained = candidates
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(types.joinToString(" · ") { code -> code + " " + NexusInitialBaselines.profiles.getValue(code) },
                style = MaterialTheme.typography.labelMedium)
            when {
                failed -> Text("Saved Knowledge could not be read.")
                retained == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                retained.rows.isEmpty() -> Text("No matching saved Knowledge in this project.")
                else -> LazyColumn(Modifier.heightIn(max = 280.dp)) {
                    items(retained.rows, key = { row ->
                        with(row.pin) { "$kind:$namespace:$profile:$revision:$sha:" + key }
                    }) { entry ->
                        TextButton(onClick = { selected(entry) }, modifier = Modifier.fillMaxWidth()) {
                            Column {
                                Text(entry.label, maxLines = 2)
                                Text(entry.pin.profile + " · " + entry.pin.revision.take(12),
                                    style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = pick) { Text("Choose file") } },
        dismissButton = { TextButton(onClick = dismiss) { Text("Cancel") } })
}
