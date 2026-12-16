package com.asterion.nexus

import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.TextButton
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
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
    var drawing by draft.drawing
    var limits by draft.limits
    var storageMiB by draft.storageMiB
    var options by remember{mutableStateOf(false)}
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
                uri == (if (role == "image") sheet else image)) {
                message = "Choose two different files from device storage."
            } else {
                if (role == "image") {
                    if (image != uri && expected != null) {
                        sheet = null
                        expected = null
                    }
                    image = uri
                } else {
                    sheet = uri
                    expected = null
                }
                protect(uri)
                message = ""
            }
        }
    }

    fun mark() {
        val selected = image ?: return
        if (active != null || drawing != null || choosing != null || review != null ||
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
                message = "Choose an accessible local still image up to 480 KiB and 16,777,216 pixels. You can also use an existing observation sheet."
            } finally { if (active === signal) active = null }
        }
    }

    fun run(approved: NexusRecognitionForeground.Review?) {
        val original = image ?: return
        val annotations = sheet ?: return
        val maximum=NexusCreatorSpans.fromMiB(storageMiB)?:return
        if (approved !== review || active != null || choosing != null || drawing != null ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val signal = CancellationSignal()
        active = signal
        review = null
        message = if (approved == null) "Checking both originals…" else "Reopening the approved pair…"
        scope.launch {
            try {
                if (approved == null) {
                    val checked = withContext(Dispatchers.IO) {
                        NexusRecognitionForeground.inspect(app, original, annotations, boundary, signal,maximum)
                    }
                    signal.throwIfCanceled()
                    if (expected != null && expected != (checked.pin.original to checked.pin.labels)) {
                        message = "The marked picture or saved sheet changed. Reopen the original and mark it again, or explicitly select the new sheet."
                        return@launch
                    }
                    review = checked
                    message = ""
                } else {
                    val result = withContext(Dispatchers.IO) {
                        require(approved.image == original && approved.observations == annotations && approved.limits == boundary&&
                            approved.pin.maximumStorageBytes==maximum)
                        NexusCreatorTraining.runFull(app, NexusRecognitionForeground.approve(approved, signal), signal) { label ->
                            scope.launch { if (active === signal && !signal.isCanceled) message = label }
                        }
                    }
                    signal.throwIfCanceled()
                    require(result.get("profile") == "E08" && result.get("job") == approved.pin.job &&
                        result.get("approvalBinding") == approved.pin.binding && result.get("packageCreated") == false &&
                        result.get("qualityVerified") == false && result.get("accepted") == false)
                    if (result.get("complete") == true) {
                        message = "16 steps retained. This is a private checkpoint, not a signed Executable."
                        onAcquired()
                    } else {
                        message = "Paused at step " + result.getInt("step") + " of 16. Review the same inputs to resume."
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
                protect(document)
                drawing = null
                message = "Saved observations verified. Review the picture, labels and permission before learning."
            }
        }
    }
    Column {
        Text("Identification · One original and its measured observations")
        if (active != null) {
            OutlinedButton(onClick = { active?.cancel() }) { Text("Stop") }
        } else if (current == null) {
            Text("Choose a local PNG, JPEG or WebP up to 480 KiB and mark two regions. Use a picture you can retain and train on, not a held-out test.")
            OutlinedButton(enabled = free, onClick = {
                choosing = "image"
                try { picker.launch(arrayOf("image/png", "image/jpeg", "image/webp")) }
                catch (_: Exception) { choosing = null; message = "The system picker is unavailable." }
            }) { Text(if (image == null) "Choose original" else "Change original") }
            if (image != null) {
                OutlinedButton(enabled = free, onClick = ::mark) { Text("Open picture and mark regions") }
                Text("Use recorded depth and uncertainty values. This opens a local preview only; it does not start learning.")
            }
            if(sheet!=null)Text(if(expected!=null)"Observations saved from your marked image." else "Observation sheet selected.")
            Button(enabled=free&&image!=null&&sheet!=null&&NexusCreatorSpans.fromMiB(storageMiB)!=null,
                onClick={run(null)}){
                Text("Review image and observations")
            }
            TextButton(enabled=free,onClick={options=!options}){
                Text(if(options)"Hide study options" else "Use an existing sheet or adjust limits")
            }
            if(options){
                OutlinedButton(enabled=free,onClick={
                    choosing="sheet"
                    try{picker.launch(arrayOf("application/json","text/plain"))}
                    catch(_:Exception){choosing=null;message="The system picker is unavailable."}
                }){Text(if(sheet==null)"Choose observation sheet" else "Replace observation sheet")}
                OutlinedTextField(limits,{limits=it.take(2048)},enabled=free,singleLine=true,
                    label={Text("Optional additional restrictions")})
                Text("Private on-phone learning only. The exact permission appears at review.")
                NexusLearningStorageUi(storageMiB,{storageMiB=it},free)
            }
        } else {
            Text("Original SHA-256: " + current.pin.original)
            Text("Observation sheet SHA-256: " + current.pin.labels)
            Text("Your limits: " + current.limits)
            Text("Private learning storage: "+NexusCreatorSpans.label(current.pin.maximumStorageBytes))
            Text("Approve local learning and private retention for 16 steps, including masks, shape, cue and correction labels. No identity assignment or publication.")
            Button(onClick = { run(current) }) { Text("Approve and acquire E08") }
            OutlinedButton(onClick = { review = null }) { Text("Edit inputs") }
        }
        if (message.isNotBlank()) Text(message)
    }
}
