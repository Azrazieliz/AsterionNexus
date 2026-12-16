package com.asterion.nexus

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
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
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private class SoundRecordings : ActivityResultContracts.OpenMultipleDocuments() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

/** All work is explicit, foreground-only and limited to selected local
 * documents. Nothing starts on picker return or when restoring the page. */
@Composable
internal fun NexusSoundIntakeUi(protect: (Uri) -> Unit, onAcquired: () -> Unit) =
    NexusSoundIntakeUi(protect, onAcquired, integrated = false)

@Composable
internal fun NexusSoundIntakeUi(protect: (Uri) -> Unit, onAcquired: () -> Unit, integrated: Boolean) {
    var signedImport by androidx.compose.runtime.saveable.rememberSaveable { mutableStateOf(false) }
    if (integrated) {
        if (!signedImport) NexusGuidedAudioUi("E05", protect, onAcquired)
        TextButton(onClick = { signedImport = !signedImport }) {
            Text(if (signedImport) "Return to ordinary Sound learning" else "Advanced · import a signed Sound study")
        }
        if (!signedImport) return
    }
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val type = MaterialTheme.typography
    var expanded by remember(integrated) { mutableStateOf(integrated) }
    var owner by remember { mutableStateOf("") }
    var sheet by remember { mutableStateOf<Uri?>(null) }
    var preview by remember(owner, sheet) { mutableStateOf<NexusAudioStudySheet.Preview?>(null) }
    var originals by remember { mutableStateOf(emptyList<Uri>()) }
    var review by remember { mutableStateOf<NexusSoundForeground.Review?>(null) }
    var active by remember { mutableStateOf<CancellationSignal?>(null) }
    var intake by remember { mutableStateOf<NexusSoundForeground?>(null) }
    var picker by remember { mutableStateOf("") }
    var status by remember { mutableStateOf("") }
    var failure by remember { mutableStateOf("") }
    var confirm by remember { mutableStateOf(false) }
    var step by remember { mutableIntStateOf(0) }

    fun stop() {
        confirm = false
        intake?.stop()
        active?.cancel()
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) stop() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); stop() }
    }

    val permitPicker = rememberLauncherForActivityResult(NexusGenesisDocument()) { uri ->
        val expected = picker == "sheet"
        picker = ""
        if (expected && uri != null && active == null && review == null) {
            if (uri in originals || uri.authority != "com.android.externalstorage.documents") {
                failure = "Choose the signed study sheet from device storage."
            } else {
                sheet = uri
                protect(uri)
                failure = ""
            }
        }
    }
    val wavePicker = rememberLauncherForActivityResult(SoundRecordings()) { picked ->
        val expected = picker == "waves"
        picker = ""
        if (expected && picked.isNotEmpty() && active == null && review == null) {
            if (picked.size != 6 || picked.distinct().size != 6 || picked.any {
                it == sheet || it.authority != "com.android.externalstorage.documents"
            }) {
                failure = "Select all six different WAVE originals together from device storage."
            } else {
                originals = picked.toList()
                originals.forEach(protect)
                failure = ""
            }
        }
    }

    fun run(training: Boolean, sheetOnly: Boolean = false) {
        if (sheetOnly && (training || !integrated)) return
        val source = sheet ?: return
        val checked = review
        if (active != null || picker.isNotEmpty() || training != (checked != null) || (training && !confirm) ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        confirm = false
        val documents = originals.toList()
        val fingerprint = owner
        val previewed = preview?.sheetSha
        val signal = CancellationSignal()
        active = signal
        failure = ""
        status = when {
            sheetOnly -> "Checking the owner signature and study limits…"
            training -> "Rechecking study rights and recordings…"
            else -> "Checking the signed sheet and recordings…"
        }
        scope.launch {
            try {
                if (sheetOnly) {
                    val read = withContext(Dispatchers.IO) {
                        NexusAudioStudySheet.read(app, "E05", source, fingerprint, signal)
                    }
                    signal.throwIfCanceled()
                    preview = read
                    status = ""
                } else if (checked == null) {
                    val opened = withContext(Dispatchers.IO) {
                        NexusSoundForeground.inspect(app, source, fingerprint, documents, signal, previewed)
                    }
                    signal.throwIfCanceled()
                    review = opened
                    status = ""
                } else {
                    val run = checked.start()
                    intake = run
                    val done = withContext(Dispatchers.IO) {
                        val receipt = NexusCreatorTraining.runFull(app, run, signal) { label ->
                            scope.launch { if (active === signal && !signal.isCanceled) status = label }
                        }
                        run.verifiedStep(app, receipt, signal)
                    }
                    signal.throwIfCanceled()
                    step = done
                    if (done == NexusSoundIntake.STEPS) {
                        status = if (integrated) "Sound checkpoint verified. The workspace checks whether this edition can be used."
                        else "Sound reopened. Choose this run and a separate Writing run below. No Executable was issued."
                        onAcquired()
                    } else status = "Saved step $done of 16. Resume here with the same approved studies."
                }
            } catch (e: CancellationException) {
                throw e
            } catch (error: Exception) {
                status = ""
                failure = if (sheetOnly) {
                    if (signal.isCanceled) "Sheet check stopped."
                    else "Could not verify this sheet. Check the independent owner fingerprint, dates and Sound study format."
                } else if (signal.isCanceled) "Stopped. Recheck the same inputs to reopen a saved checkpoint."
                    else NexusAudioReadiness.advice(error) ?: when {
                    checked == null -> "Check the owner fingerprint, signed study dates, recording hashes and WAVE format. No training started."
                    else -> "Sound could not verify the next step. Recheck the same inputs and current permission before resuming."
                }
                review = null
            } catch (_: LinkageError) {
                review = null
                status = ""
                failure = "The native Sound runtime is unavailable. Reopen the same studies once it is installed."
            } finally {
                intake?.stop()
                intake = null
                if (active === signal) active = null
            }
        }
    }

    val idle = active == null && picker.isEmpty() && !confirm
    val checked = review
    val available = remember { NexusCreatorTraining.fullAvailable("E05") }
    val editor = if (integrated) rememberAudioDraft("E05") else null
    if (editor != null && editor.open) {
        NexusAudioExcerptEditor(editor, protect, preview)
        return
    }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Sound acquisition", style = type.titleMedium)
            if (!available) {
                Text("This runtime cannot save a complete Sound run.", style = type.bodyMedium)
            } else if (!expanded) {
                Text(if (integrated) "Learning uses six signed studies. You can learn Sound first; using it also needs an active Writing edition."
                    else "Learn from six approved local recordings. This does not require a Writing run or earlier editions.",
                    style = type.bodyMedium)
                OutlinedButton(onClick = { expanded = true }) { Text("Prepare or resume Sound") }
            } else {
                if (checked == null) {
                    Text("Use the signed Sound study sheet and its six complete 128 ms recordings. Each must be stereo PCM16 WAVE, 16 kHz, 2,048 frames (8,236 bytes with a 44-byte header). Use only the exact files named by the signed sheet.",
                        style = type.bodyMedium)
                    if (editor != null) OutlinedButton(enabled = idle, onClick = {
                        editor.begin(NexusAudioExcerpt.Kind.SOUND, originals + listOfNotNull(sheet))
                    }) { Text("Make an excerpt from a longer WAV") }
                    OutlinedTextField(value = owner, onValueChange = { value ->
                        val clean = value.trim().lowercase()
                        if (clean.length <= 64 && clean.all { it in "0123456789abcdef" }) owner = clean
                    }, label = { Text("Owner fingerprint · SHA-256") },
                        supportingText = { Text("Use the trusted public fingerprint obtained separately, never a private key.") },
                        enabled = idle, modifier = Modifier.fillMaxWidth())
                    OutlinedButton(enabled = idle, onClick = {
                        picker = "sheet"
                        permitPicker.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                    }) { Text(if (sheet == null) "Choose signed study sheet" else "Replace study sheet") }
                    if (integrated && sheet != null) {
                        AudioStudyPreview(preview, idle && owner.length == 64) { run(false, sheetOnly = true) }
                    }
                    OutlinedButton(enabled = idle, onClick = {
                        picker = "waves"
                        wavePicker.launch(arrayOf("audio/*", "application/octet-stream"))
                    }) { Text(if (originals.isEmpty()) "Choose six WAVE files" else "6 selected · Replace recordings") }
                    Text("Inspection retains read access and checks the signed labels, study rights and recording bytes. It does not train.",
                        style = type.bodySmall)
                    Button(enabled = idle && owner.length == 64 && sheet != null && originals.size == 6,
                        onClick = { run(false) }) { Text("Check studies") }
                } else {
                    val permit = checked.permission
                    Text("Six recordings matched", style = type.titleSmall, color = MaterialTheme.colorScheme.primary)
                    for (role in NexusSoundIntake.Role.entries) {
                        val hash = checked.pin.hashes[role.ordinal]
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(role.title.replace('-', ' '), style = type.bodyMedium, modifier = Modifier.weight(1f))
                            Text(hash.take(12), style = type.labelMedium)
                        }
                    }
                    Text("Study limits: " + permit.boundaries, style = type.bodyMedium)
                    Text("Approved private learning storage: "+NexusCreatorSpans.label(permit.maximumStorageBytes),style=type.bodyMedium)
                    Text("Valid until " + java.text.DateFormat.getDateTimeInstance().format(java.util.Date(permit.end)) +
                        " · " + permit.heldOut.size + " held-out commitments", style = type.bodySmall)
                    SelectionContainer { Text("Sound run: " + checked.pin.job, style = type.bodySmall) }
                    if (step < NexusSoundIntake.STEPS) {
                        Button(enabled = idle, onClick = { confirm = true }) {
                            Text(if (step > 0) "Resume Sound" else "Start or resume acquisition")
                        }
                    }
                }
                if (active != null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    TextButton(onClick = ::stop) { Text("Stop at boundary") }
                }
                if (status.isNotEmpty()) Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = type.bodyMedium)
                if (failure.isNotEmpty()) Text(failure, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    color = MaterialTheme.colorScheme.error, style = type.bodyMedium)
                TextButton(enabled = idle, onClick = {
                    expanded = false
                    review = null
                    owner = ""
                    sheet = null
                    originals = emptyList()
                    status = ""
                    failure = ""
                    step = 0
                }) { Text(if (checked == null) "Close" else "Clear selection") }
            }
        }
    }
    if (confirm && checked != null) AlertDialog(
        onDismissRequest = { confirm = false }, title = { Text("Run Sound on this device?") },
        text = { Text("Nexus will retain the six approved recordings, labels and learned parameters privately. It saves every four steps, up to 16. Keep this page open. " +
            if (integrated) "Nexus can prepare an edition automatically. This does not certify its quality."
            else "This does not sign a first edition or certify quality.") },
        confirmButton = { TextButton(onClick = { run(true) }) { Text("Run Sound") } },
        dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } }
    )
}
