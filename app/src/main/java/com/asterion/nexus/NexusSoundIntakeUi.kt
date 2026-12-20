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
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val type = MaterialTheme.typography
    val draft = rememberStudyPickerDraft("E05")
    var expanded by remember(integrated) { mutableStateOf(integrated) }
    val owner = draft.owner
    val sheet = draft.files[0]
    var preview by remember(owner, sheet) { mutableStateOf<NexusAudioStudySheet.Preview?>(null) }
    val originals = draft.group
    var review by remember { mutableStateOf<NexusSoundForeground.Review?>(null) }
    var active by remember { mutableStateOf<CancellationSignal?>(null) }
    var intake by remember { mutableStateOf<NexusSoundForeground?>(null) }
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
        val expected = draft.picking == 0
        draft.picking = null
        if (expected && uri != null && active == null && review == null) {
            if (uri in originals || uri.authority != "com.android.externalstorage.documents") {
                failure = "Choose the signed study sheet from device storage."
            } else {
                draft.set(0, uri)
                step = 0
                protect(uri)
                failure = ""
            }
        }
    }
    val wavePicker = rememberLauncherForActivityResult(SoundRecordings()) { picked ->
        val expected = draft.picking == 1
        draft.picking = null
        if (expected && picked.isNotEmpty() && active == null && review == null) {
            if (picked.size != 6 || picked.distinct().size != 6 || picked.any {
                it == sheet || it.authority != "com.android.externalstorage.documents"
            }) {
                failure = "Select all six different WAVE originals together from device storage."
            } else {
                draft.group = picked.toList()
                step = 0
                picked.forEach(protect)
                failure = ""
            }
        }
    }

    fun reopenSaved() {
        if(active!=null||draft.picking!=null||review!=null||confirm||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))return
        val signal=CancellationSignal()
        active=signal
        failure=""
        status="Rechecking the saved Sound sheet and six exact recordings…"
        scope.launch{
            try{
                val restored=withContext(Dispatchers.IO){
                    val saved=NexusAudioStudySelection.load(app,"E05",signal)?:return@withContext null
                    val opened=NexusSoundForeground.reopenReview(app,saved,signal)
                    val progress=NexusCreatorTraining.reviewedAudioStep(app,saved,signal)
                    require(opened.permission.current(System.currentTimeMillis()))
                    opened to progress
                }
                signal.throwIfCanceled()
                if(active===signal){
                    if(restored==null){
                        status=""
                        failure="No reviewed Sound studies have been retained yet."
                    }else{
                        val (opened,progress)=restored
                        draft.set(0,opened.sheet)
                        draft.group=opened.recordings
                        draft.owner=opened.owner
                        review=opened
                        step=progress
                        status=if(progress>0)"Saved Sound step $progress of ${NexusSoundIntake.STEPS} verified. No learning started."
                            else "Exact Sound originals reopened. No learning started."
                    }
                }
            }catch(cancelled:CancellationException){throw cancelled}
            catch(error:Exception){
                status=""
                failure=if(signal.isCanceled)"Reopen stopped. Current selection unchanged."
                    else NexusAudioReadiness.advice(error)?:"Could not reopen the exact Sound originals and run. Check access and whether the same signed sheet is still current."
            }catch(_:LinkageError){
                status="";failure="The native Sound runtime is unavailable. Saved studies are unchanged."
            }finally{signal.cancel();if(active===signal)active=null}
        }
    }

    fun run(training: Boolean, sheetOnly: Boolean = false) {
        if (sheetOnly && (training || !integrated)) return
        val source = sheet ?: return
        val checked = review
        if (active != null || draft.picking != null || training != (checked != null) || (training && !confirm) ||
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
                    val (opened,progress,kept) = withContext(Dispatchers.IO) {
                        val inspected=NexusSoundForeground.inspect(app,source,fingerprint,documents,signal,previewed)
                        val saved=NexusAudioStudySelection.sound(inspected)
                        val kept=!integrated||NexusAudioStudySelection.keep(app,saved,signal)
                        val latest=if(integrated)NexusCreatorTraining.reviewedAudioStep(app,saved,signal) else 0
                        require(inspected.permission.current(System.currentTimeMillis()))
                        Triple(inspected,latest,kept)
                    }
                    signal.throwIfCanceled()
                    review=opened
                    step=progress
                    status=if(!kept)"Review available now, but the reopen shortcut could not be saved."
                        else if(progress>0)"Saved Sound step $progress of ${NexusSoundIntake.STEPS} verified. No learning started." else ""
                } else {
                    val run = checked.start()
                    intake = run
                    val done = withContext(Dispatchers.IO) {
                        val receipt = NexusCreatorTraining.runFull(app, run, signal) { label ->
                            scope.launch { if (active === signal && !signal.isCanceled) status = label }
                        }
                        run.verifiedStep(app, receipt, signal, integrated)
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

    val idle = active == null && draft.picking == null && !confirm
    val checked = review
    val available = remember { NexusCreatorTraining.fullAvailable("E05") }
    val editor = if (integrated) rememberAudioDraft("E05") else null
    var formats by remember { mutableStateOf(false) }
    var evidence by remember(checked?.pin?.job) { mutableStateOf(false) }
    if (editor != null && editor.open) {
        NexusAudioExcerptEditor(editor, protect, preview)
        return
    }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(if (integrated) "Learn from Sound recordings" else "Sound acquisition", style = type.titleMedium)
            if (!available) {
                Text("This runtime cannot save a complete Sound run.", style = type.bodyMedium)
            } else if (!expanded) {
                Text(if (integrated) "Learning uses six signed studies. You can learn Sound first; using it also needs an active Writing edition."
                    else "Learn from six approved local recordings. This does not require a Writing run or earlier editions.",
                    style = type.bodyMedium)
                OutlinedButton(onClick = { expanded = true }) { Text("Prepare or resume Sound") }
            } else {
                if (checked == null) {
                    Text("Start with a signed Sound study sheet and its six matching recordings.", style = type.bodyMedium)
                    if(integrated) TextButton(enabled=idle,onClick=::reopenSaved){Text("Reopen reviewed Sound studies")}
                    OutlinedButton(enabled = idle, onClick = {
                        draft.picking = 0
                        try { permitPicker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
                        catch (_: Exception) { draft.picking = null; failure = "Could not open the local document picker." }
                    }) { Text(if (sheet == null) "Choose signed study sheet" else "Replace study sheet") }
                    sheet?.let { Text(localVisualFileLabel(it), style = type.bodySmall) }
                    if (sheet != null) {
                        OutlinedTextField(value = owner, onValueChange = { value ->
                            val clean = value.trim().lowercase(java.util.Locale.ROOT)
                            if (clean.length <= 64 && clean.all { it in "0123456789abcdef" }) {
                                draft.owner = clean
                                step = 0
                            }
                        }, label = { Text("Trusted owner fingerprint") },
                            supportingText = { Text("Paste the public fingerprint provided separately from the sheet. Never use a private key.") },
                            enabled = idle, singleLine = true, modifier = Modifier.fillMaxWidth())
                        if (integrated) AudioStudyPreview(preview, idle && owner.length == 64) { run(false, sheetOnly = true) }
                        OutlinedButton(enabled = idle, onClick = {
                            draft.picking = 1
                            try { wavePicker.launch(arrayOf("audio/*", "application/octet-stream")) }
                            catch (_: Exception) { draft.picking = null; failure = "Could not open the local document picker." }
                        }) { Text(if (originals.isEmpty()) "Choose six study recordings" else "6 selected · Replace recordings") }
                    }
                    TextButton(onClick = { formats = !formats }, enabled = idle) {
                        Text(if (formats) "Hide recording requirements" else "Which recordings work?")
                    }
                    if (formats) Text("Each matching file is a complete 128 ms recording: stereo PCM16 WAV, 16 kHz, 2,048 frames, with a 44-byte header.",
                        style = type.bodySmall)
                    if (editor != null) OutlinedButton(enabled = idle, onClick = {
                        editor.begin(NexusAudioExcerpt.Kind.SOUND, originals + listOfNotNull(sheet))
                    }) { Text("Make an excerpt from a longer WAV") }
                    if (sheet != null && originals.size == 6) {
                        Text("Review checks permissions and retains read access to these exact files. It does not start learning.",
                            style = type.bodySmall)
                        Button(enabled = idle && owner.length == 64, onClick = { run(false) }) { Text("Review Sound studies") }
                    }
                } else {
                    val permit = checked.permission
                    Text("Six recordings matched", style = type.titleSmall, color = MaterialTheme.colorScheme.primary)
                    for (role in NexusSoundIntake.Role.entries) {
                        val hash = checked.pin.hashes[role.ordinal]
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                            Text(role.title.replace('-', ' '), style = type.bodyMedium, modifier = Modifier.weight(1f))
                            if (evidence) Text(hash.take(12), style = type.labelMedium)
                        }
                    }
                    Text("Study limits: " + permit.boundaries, style = type.bodyMedium)
                    Text("Approved private learning storage: "+NexusCreatorSpans.label(permit.maximumStorageBytes),style=type.bodyMedium)
                    Text("Valid until " + java.text.DateFormat.getDateTimeInstance().format(java.util.Date(permit.end)) +
                        " · " + permit.heldOut.size + " held-out commitments", style = type.bodySmall)
                    TextButton(enabled = idle, onClick = { evidence = !evidence }) {
                        Text(if (evidence) "Hide technical details" else "Show technical details")
                    }
                    if (evidence) SelectionContainer { Text("Sound run: " + checked.pin.job, style = type.bodySmall) }
                    if (step < NexusSoundIntake.STEPS) {
                        Button(enabled = idle, onClick = { confirm = true }) {
                            Text(if (step > 0) "Resume Sound" else "Approve and learn Sound")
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
                    expanded = integrated
                    review = null
                    draft.clear()
                    status = ""
                    failure = ""
                    step = 0
                }) { Text(if (!integrated && checked == null) "Close" else "Clear selection") }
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
