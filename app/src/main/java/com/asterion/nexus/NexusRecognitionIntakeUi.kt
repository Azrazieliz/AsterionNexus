package com.asterion.nexus

import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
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

/** Entry by deliberate foreground action only. The draft stays in memory
 * across rotation, never in saved UI. Leaving revokes an inspection. */
@Composable
internal fun NexusRecognitionIntakeUi(protect: (Uri) -> Unit, onAcquired: () -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val draft = remember(context) {
        if (context is NexusExecutableLearningActivity)
            androidx.lifecycle.ViewModelProvider(context)[NexusRecognitionForm::class.java]
        else NexusRecognitionForm()
    }
    var image by draft.image
    var sheet by draft.sheet
    var choosing by draft.choosing
    var expected by draft.expected
    var queued by draft.queued
    var drawing by draft.drawing
    var limits by draft.limits
    var storageMiB by draft.storageMiB
    var options by remember { mutableStateOf(false) }
    var step by remember { mutableIntStateOf(0) }
    val available = remember { NexusFirstUse.canLearn("E08") }
    // The operator may add restrictions. A blank form is the narrower
    // private local study below, never permission to publish or identify.
    val boundary=limits.trim().ifBlank{
        "Use this exact image and observations for private on-phone learning only. No identification decision, evaluation or sharing."
    }
    var review by remember { mutableStateOf<NexusRecognitionForeground.Review?>(null) }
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
        val role = choosing
        choosing = null
        if (uri != null && role != null && active == null && review == null) {
            if (uri.scheme != "content" || uri.authority != "com.android.externalstorage.documents" ||
                uri == (if (role == "image") sheet else image)||queued.any{it.first==uri||it.second==uri}) {
                message = "Choose two different files from device storage."
            } else {
                if (role == "image") {
                    if (image != uri) {
                        sheet = null
                        expected = null
                    }
                    image = uri
                } else {
                    sheet = uri
                    expected = null
                }
                protect(uri)
                step = 0
                message = ""
            }
        }
    }

    fun mark() {
        val selected = image ?: return
        if (!available || active != null || drawing != null || choosing != null || review != null ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val signal = CancellationSignal()
        active = signal
        message = "Checking the local picture and opening a grid preview…"
        scope.launch {
            try {
                val editor = withContext(Dispatchers.IO) { NexusRecognitionForm.open(app, selected, signal) }
                signal.throwIfCanceled()
                if (active === signal && image == selected) {
                    drawing = editor
                    message = ""
                }
            } catch (cancelled: CancellationException) { signal.cancel(); throw cancelled }
            catch (_: Exception) {
                message = "Choose an accessible local still image within the available signed observation-page and decode budget. You can also use an existing observation sheet."
            } finally { signal.cancel(); if (active === signal) active = null }
        }
    }

    fun run(approved: NexusRecognitionForeground.Review?) {
        val original=image ?: return
        val annotations=sheet ?: return
        val documents=(queued+listOf(original to annotations)).flatMap{listOf(it.first,it.second)}
        val maximum=NexusCreatorSpans.fromMiB(storageMiB)?:return
        if (!available || approved !== review || active != null || choosing != null || drawing != null ||
            (approved != null && step == 16) ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val signal = CancellationSignal()
        active = signal
        review = null
        message = if (approved == null) "Checking both originals…" else "Reopening the approved pair…"
        scope.launch {
            try {
                if (approved == null) {
                    val checked = withContext(Dispatchers.IO) {
                        NexusRecognitionForeground.inspectBatch(app,documents,boundary,signal,maximum)
                    }
                    signal.throwIfCanceled()
                    if (expected != null && expected != (checked.pin.sources.last().original to checked.pin.sources.last().labels)) {
                        message = "The marked picture or saved sheet changed. Reopen the original and mark it again, or explicitly select the new sheet."
                        return@launch
                    }
                    review = checked
                    message = ""
                } else {
                    val result = withContext(Dispatchers.IO) {
                        require(approved.documents==documents&&approved.limits==boundary&&
                            approved.pin.maximumStorageBytes==maximum)
                        NexusCreatorTraining.runFull(app, NexusRecognitionForeground.approve(approved, signal), signal) { label ->
                            scope.launch { if (active === signal && !signal.isCanceled) message = label }
                        }
                    }
                    signal.throwIfCanceled()
                    require(result.get("profile") == "E08" && result.get("job") == approved.pin.job &&
                        result.get("approvalBinding") == approved.pin.binding && result.get("packageCreated") == false &&
                        result.get("qualityVerified") == false && result.get("accepted") == false)
                    val saved = result.getInt("step")
                    require(saved in 4..16 && saved % 4 == 0 && result.get("complete") == (saved == 16))
                    step = saved
                    review = approved
                    if (saved == 16) {
                        message = "All 16 updates saved. This is a private checkpoint, not an independently reviewed edition."
                        onAcquired()
                    } else {
                        message = "Saved $saved of 16 updates. Resume with these same observations."
                    }
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: LinkageError) {
                message = "A compatible Nexus build with the local learning runtime is required."
            } catch (failure: Exception) {
                message = when {
                    signal.isCanceled -> "Stopped. Review the same pair to resume from a verified checkpoint."
                    failure is NexusCreatorSpans.StorageUnavailable -> checkNotNull(failure.message)
                    approved == null -> "Check local access, image hash, observation shapes and permission scope."
                    else -> "Could not verify or advance this pair. Recheck both originals before resuming."
                }
            } finally {
                signal.cancel()
                if (active === signal) active = null
            }
        }
    }

    val current = review
    val free = active == null && choosing == null && drawing == null
    drawing?.let { editor ->
        NexusRecognitionEditor(editor, sheet, cancel = { drawing = null }) { document, digest ->
            if (drawing === editor && image == editor.original) {
                sheet = document
                expected = editor.source to digest
                if(!NexusPrivateRecognitionObservations.owns(app,document))protect(document)
                drawing = null
                step = 0
                message = "Saved observations verified. Review the picture, labels and permission before learning."
            }
        }
    }
    fun pick(role: String) {
        if (!available || !free || current != null || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        choosing = role
        try {
            picker.launch(if (role == "image") arrayOf("image/png", "image/jpeg", "image/webp")
                else arrayOf("application/json", "text/plain", "application/octet-stream"))
        } catch (_: Exception) {
            choosing = null
            message = "The local document picker is unavailable."
        }
    }

    var evidence by remember(current?.pin?.job) { mutableStateOf(false) }
    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Teach Identification", style = MaterialTheme.typography.titleMedium)
            if (!available) {
                Text("This build can’t start Identification learning. Your retained results are separate.")
            } else if (active != null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                OutlinedButton(onClick = { active?.cancel() }) { Text("Stop at checkpoint") }
            } else if (current == null) {
                Text("Choose an original picture and mark one or more visible regions, up to eight. A batch can include four independent examples.")
                queued.forEachIndexed{i,pair->Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    Text("Picture ${i+1}: "+localVisualFileLabel(pair.first),Modifier.weight(1f))
                    TextButton(onClick={queued=queued.filterIndexed{j,_->j!=i}}){Text("Remove")}
                }}
                OutlinedButton(enabled = free, onClick = { pick("image") }) {
                    Text(if (image == null) "Choose a picture" else "Change picture")
                }
                image?.let { Text(localVisualFileLabel(it), style = MaterialTheme.typography.bodySmall) }
                if (image != null && sheet == null) {
                    Button(enabled = free, onClick = ::mark) { Text("Mark observations") }
                    Text("Only mark what is actually observable in this image. The wider 2D study does not require depth or uncertainty values.",
                        style = MaterialTheme.typography.bodySmall)
                }
                if (image != null && sheet != null) {
                    Text(if (expected != null) "Marked observations saved." else "An existing observation sheet is selected.")
                    Button(enabled = free && NexusCreatorSpans.fromMiB(storageMiB) != null, onClick = { run(null) }) {
                        Text("Review "+(queued.size+1)+" picture"+(if(queued.isEmpty())"" else "s")+" and observations")
                    }
                    if(queued.size<3)TextButton(enabled=free,onClick={
                        queued=queued+listOf(checkNotNull(image) to checkNotNull(sheet))
                        image=null;sheet=null;expected=null;step=0;message="Choose another independent picture."
                    }){Text("Add another picture")}
                    TextButton(enabled = free, onClick = ::mark) { Text("Mark the picture again") }
                }
                TextButton(enabled = free, onClick = { options = !options }) {
                    Text(if (options) "Hide study options" else "Advanced study options")
                }
                if (options) {
                    Text("Local still PNG, JPEG or WebP. The supervised page uses a bounded exact-original grant; ordinary Library feature training does not use this page-sized input.", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(enabled = free, onClick = { pick("sheet") }) {
                        Text(if (sheet == null) "Use an existing observation sheet" else "Replace observation sheet")
                    }
                    OutlinedTextField(limits, { limits = it.take(2048) }, enabled = free, singleLine = true,
                        label = { Text("Optional additional restrictions") })
                    NexusLearningStorageUi(storageMiB, { storageMiB = it }, free)
                }
            } else {
                Text("${current.pin.sources.size} picture(s) and observations matched", style = MaterialTheme.typography.titleSmall)
                Text(current.limits)
                Text("Approved private storage: " + NexusCreatorSpans.label(current.pin.maximumStorageBytes))
                Text("Up to 16 local learning updates. No identity assignment or publishing.")
                TextButton(onClick = { evidence = !evidence }) {
                    Text(if (evidence) "Hide technical details" else "Show technical details")
                }
                if (evidence) SelectionContainer {
                    Text(current.pin.sources.joinToString("\n\n"){v->"Original SHA-256: "+v.original+"\nObservation SHA-256: "+v.labels},style=MaterialTheme.typography.bodySmall)
                }
                if (step < 16) Button(onClick = { run(current) }) {
                    Text(if (step > 0) "Resume Identification" else "Approve and learn Identification")
                }
                TextButton(onClick = { review = null; step = 0; message = "" }) { Text("Edit inputs") }
            }
            if (message.isNotBlank()) Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
}
