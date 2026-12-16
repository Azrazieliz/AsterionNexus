package com.asterion.nexus

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.os.CancellationSignal
import android.os.PersistableBundle
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.asterion.nexus.NexusVisualIntake.Profile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

/** In-process picker references only. Recreating the activity must not
 * make a previous inspection, detached approval or unfinished run current. */
internal class NexusSignedVisualLessonDraft : ViewModel() {
    val visible = mutableStateOf(false)
    val documents = mutableStateOf<Map<String, Uri>>(emptyMap())
    val choosing = mutableStateOf<String?>(null)
    val thirdView = mutableStateOf(false)
    val ownerPin = mutableStateOf("")
    val storageMiB = mutableStateOf((NexusCreatorSpans.LEGACY_BYTES / (1L shl 20)).toString())
    val interrupted = mutableStateOf(false)

    fun close() {
        visible.value = false
        documents.value = emptyMap()
        choosing.value = null
        thirdView.value = false
        ownerPin.value = ""
        interrupted.value = false
        storageMiB.value = (NexusCreatorSpans.LEGACY_BYTES / (1L shl 20)).toString()
    }
}

private fun visualRole(role: String): String = when (role) {
    "source" -> "Starting image"
    "target" -> "Target image"
    "annotation" -> "Editable and protected areas"
    "analytic-drawing" -> "Drawing instructions"
    "radiometric-construction" -> "Scene and camera instructions"
    "radiometric-inverse" -> "Exposure and calibration notes"
    "fit-1" -> "Second calibrated view"
    "fit-2" -> "Third calibrated view"
    "roster" -> "Originals and permissions list"
    else -> error("Unknown visual lesson role")
}

private fun localVisualFileLabel(uri: Uri): String =
    runCatching { DocumentsContract.getDocumentId(uri).substringAfter(':').substringAfterLast('/') }
        .getOrNull()?.takeIf{label->label.length <= 160 && label.isNotBlank() && label.none {
            it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' || it == '\ufeff'
        }} ?: "Local file selected"

/** No enrollment or extraction on entry, picker return or scope inspection.
 * The detached signature is read only after explicit foreground consent. */
@Composable
internal fun NexusVisualIntakeUi(profile: String, protect: (Uri) -> Unit, onAcquired: () -> Unit) {
    val mode = Profile.entries.singleOrNull { it.code == profile } ?: return
    val host = LocalContext.current
    val draft = remember(host, mode) {
        if (host is NexusExecutableLearningActivity)
            ViewModelProvider(host)["signed-visual-lesson:" + mode.code, NexusSignedVisualLessonDraft::class.java]
        else NexusSignedVisualLessonDraft()
    }
    val available by produceState<Boolean?>(null, mode) {
        value = withContext(Dispatchers.IO) { NexusFirstUse.canLearn(mode.code) }
    }
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Image learning", style = MaterialTheme.typography.titleMedium)
        Text(if (mode == Profile.IMAGE)
            "This version learns from a prepared drawing lesson with a starting image, a target and marked areas."
        else "This version learns from a prepared lesson with matching camera views, exposure and marked areas.")
        Text("Selecting an ordinary picture doesn’t train this Executable. A visual lesson must already have verified source permission.",
            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
        if (available == false) {
            Text("Image learning needs the compatible phone runtime. No study can start in this build.",
                color = MaterialTheme.colorScheme.error)
        } else {
            OutlinedButton(enabled = available == true, onClick = { draft.visible.value = true }) {
                Text("Open prepared lesson setup")
            }
        }
    }
    if (draft.visible.value && available != false) VisualSelection(mode, draft, protect) { complete ->
        draft.close()
        if (complete) onAcquired()
    }
}

@Composable
private fun VisualSelection(mode: Profile, draft: NexusSignedVisualLessonDraft, protect: (Uri) -> Unit, exit: (Boolean) -> Unit) {
    val app = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    var documents by draft.documents
    var third by draft.thirdView
    var trusted by draft.ownerPin
    var storageMiB by draft.storageMiB
    var choosing by draft.choosing
    var review by remember { mutableStateOf<NexusVisualForeground.Review?>(null) }
    var signature by remember { mutableStateOf<Uri?>(null) }
    var advancedStorage by remember { mutableStateOf(storageMiB.toLongOrNull() != NexusCreatorSpans.LEGACY_BYTES / (1L shl 20)) }
    var signingDetails by remember { mutableStateOf(false) }
    var active by remember { mutableStateOf<CancellationSignal?>(null) }
    var status by remember { mutableStateOf(if (draft.interrupted.value)
        "Learning was interrupted. Check retained results, or inspect the same lesson to resume. No approval was replayed." else "") }
    var complete by remember { mutableStateOf(false) }
    val roles = NexusVisualRights.roles(mode, third) + "roster"
    LaunchedEffect(draft) { documents.values.forEach(protect) }

    DisposableEffect(lifecycle) {
        fun stop() {
            if (active != null && review != null) draft.interrupted.value = true
            active?.cancel()
        }
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) stop() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); stop() }
    }

    val picker = rememberLauncherForActivityResult(NexusGenesisDocument()) { uri ->
        val role = choosing
        choosing = null
        if (role == "signature" && uri != null && review == null) {
            status = "Inspect the same lesson again before selecting its approval."
        } else if (role != null && uri != null && active == null && !complete && (review == null) == (role != "signature")) {
            if (uri.scheme != "content" || uri.encodedAuthority != "com.android.externalstorage.documents" ||
                documents.any { it.key != role && it.value == uri }) {
                status = "Choose a separate file for each role from local device storage."
            } else {
                protect(uri)
                if (role == "signature") signature = uri else documents = documents + (role to uri)
                status = ""
            }
        }
    }

    fun choose(role: String) {
        if (choosing != null || active != null || complete ||
            (review == null) != (role != "signature") ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        choosing = role
        try {
            picker.launch(when (role) {
                "signature" -> arrayOf("*/*")
                "source", "target", "fit-1", "fit-2" -> arrayOf("image/png")
                else -> arrayOf("application/json", "text/plain", "application/octet-stream")
            })
        } catch (_: Exception) {
            choosing = null
            status = "The local file picker is unavailable. Your selection hasn’t changed."
        }
    }

    fun run(approved: NexusVisualForeground.Review?) {
        if (active != null || choosing != null || complete || approved !== review ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val files = roles.map { documents[it] ?: return }
        val permit = signature
        val fingerprint = trusted
        val maximum=NexusCreatorSpans.fromMiB(storageMiB)?:return
        if (approved != null && (permit == null || files != approved.documents || fingerprint != approved.trusted||
            approved.pin.maximumStorageBytes!=maximum)) return
        val signal = CancellationSignal()
        active = signal
        if (approved != null) draft.interrupted.value = false
        status = if (approved == null) "Checking originals and rights…" else "Rechecking the signed scope…"
        scope.launch {
            try {
                if (approved == null) {
                    val inspected = withContext(Dispatchers.IO) {
                        NexusVisualForeground.inspect(app, mode, files, fingerprint, signal,maximum)
                    }
                    signal.throwIfCanceled()
                    review = inspected
                    status = "The selected files match the prepared lesson. No learning has started."
                } else {
                    val result = withContext(Dispatchers.IO) {
                        val source = NexusVisualForeground.authorize(app, approved, checkNotNull(permit), signal)
                        NexusCreatorTraining.runFull(app, source, signal) { label ->
                            scope.launch { if (active === signal && !signal.isCanceled) status = label }
                        }
                    }
                    signal.throwIfCanceled()
                    require(result.get("job") == approved.pin.job && result.get("profile") == mode.code &&
                        result.get("approvalBinding") == approved.pin.binding && result.get("packageCreated") == false &&
                        result.get("qualityVerified") == false && result.get("accepted") == false)
                    val step = result.getInt("step")
                    require(step in 1..NexusVisualIntake.STEPS && result.get("complete") == (step == NexusVisualIntake.STEPS))
                    complete = step == NexusVisualIntake.STEPS
                    status = if (complete) "Private learning checkpoint saved. It is not a qualified edition. Check retained results for next steps."
                        else "Paused at step $step of ${NexusVisualIntake.STEPS}. Review the same lesson to resume."
                }
            } catch (e: CancellationException) { throw e }
            catch (_: LinkageError) { status = "The matching visual runtime could not load." }
            catch (failure: Exception) {
                status = when {
                    signal.isCanceled -> "Stopped. Use the same files and permission to resume at a verified checkpoint."
                    failure is NexusCreatorSpans.StorageUnavailable -> checkNotNull(failure.message)
                    approved == null -> "Couldn’t match this lesson. Check the selected originals, their permissions and the verified owner fingerprint."
                    else -> "Couldn’t start or resume this lesson. Check that the signed approval matches these exact files, limits and dates."
                }
            } finally {
                signal.cancel()
                if (active === signal) active = null
            }
        }
    }

    fun close() { if (active != null) active?.cancel() else exit(complete) }
    val current = review
    val idle = active == null && choosing == null
    LaunchedEffect(current, active, complete) { scroll.scrollTo(0) }
    Dialog(onDismissRequest = ::close, properties = DialogProperties(usePlatformDefaultWidth = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth()) {
                    Text(if (review == null) "Prepared visual lesson" else "Review visual lesson",
                        Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = ::close) { Text(if (active != null) "Stop" else if (complete) "Done" else "Close") }
                }
                if (status.isNotBlank()) Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                if (active != null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else if (!complete) Column(Modifier.weight(1f).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (current == null) {
                        Text("Choose the exact files supplied with the lesson. Don’t replace test examples with learning examples. Inspection won’t train, upload or approve anything.")
                        Text("The supplied PNGs must already match the lesson grid: 16–128 pixels per side, in steps of eight, up to 8,192 pixels. Nexus won’t resize them.",
                            color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodySmall)
                        OutlinedTextField(trusted, { value ->
                            val clean = value.trim().lowercase()
                            if (clean.length <= 64 && clean.all { it in "0123456789abcdef" }) trusted = clean
                        }, enabled = idle, singleLine = true, modifier = Modifier.fillMaxWidth(),
                            label = { Text("Verified owner fingerprint") },
                            supportingText = { Text("Use the 64-character fingerprint checked with the owner, not one taken on trust from the permissions file.") })
                        if (mode == Profile.RADIOMETRIC) TextButton(enabled = idle, onClick = {
                            third = !third
                            documents = documents - "fit-2"
                        }) { Text(if (third) "Use two views including target" else "Add a third calibrated view") }
                        for (role in roles) {
                            val label = visualRole(role)
                            OutlinedButton(enabled = idle, onClick = { choose(role) }, modifier = Modifier.fillMaxWidth()) {
                                Text(if (role in documents) "Change $label" else "Choose $label")
                            }
                            documents[role]?.let{Text(localVisualFileLabel(it),style=MaterialTheme.typography.bodySmall)}
                        }
                        val storage = NexusCreatorSpans.fromMiB(storageMiB)
                        Text(if(storage==null)"Choose a valid private storage limit."
                            else "Private storage limit · "+NexusCreatorSpans.label(storage))
                        TextButton(enabled=idle,onClick={advancedStorage=!advancedStorage}){
                            Text(if(advancedStorage)"Hide storage options" else "Storage options")
                        }
                        if(advancedStorage)NexusLearningStorageUi(storageMiB,{storageMiB=it},idle)
                        Button(enabled = idle && trusted.length == 64 && roles.all { it in documents }&&
                            NexusCreatorSpans.fromMiB(storageMiB)!=null, onClick = { run(null) }) {
                            Text("Inspect lesson on this phone")
                        }
                    } else {
                        Text(current.boundaries, style = MaterialTheme.typography.titleMedium)
                        Text("Permission: " + Date(current.notBefore) + " to " + Date(current.expires))
                        for (role in roles) Text(visualRole(role)+": "+localVisualFileLabel(documents.getValue(role)),
                            style=MaterialTheme.typography.bodyMedium)
                        Text("Up to ${NexusVisualIntake.STEPS} updates, using " + NexusCreatorSpans.label(current.pin.maximumStorageBytes) +
                            " of private learning storage. No upload or publication.")
                        val validNow = System.currentTimeMillis() in current.notBefore until current.expires
                        if(!validNow)Text("This permission isn’t current. Inspect a lesson with valid dates.",color=MaterialTheme.colorScheme.error)
                        OutlinedButton(enabled = idle && validNow, onClick = { choose("signature") }) {
                            Text(if (signature != null) "Change signed approval" else "Choose signed approval")
                        }
                        signature?.let { Text(localVisualFileLabel(it),style=MaterialTheme.typography.bodySmall) }
                        TextButton(enabled=idle,onClick={signingDetails=!signingDetails}){
                            Text(if(signingDetails)"Hide signing details" else "Signing details")
                        }
                        if(signingDetails){
                            Text("The owner signs the exact UTF-8 scope with P-256 / SHA-256 and supplies the detached DER signature. The scope contains private permission details and digests, not the original files.")
                            Text("Approval SHA-256: " + current.pin.binding,style=MaterialTheme.typography.bodySmall)
                            OutlinedButton(enabled = idle, onClick = {
                                val clip = ClipData.newPlainText("Private visual approval", current.pin.scope)
                                clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                                status = try {
                                    checkNotNull(app.getSystemService(ClipboardManager::class.java)).setPrimaryClip(clip)
                                    "Approval text copied. Do not add a trailing newline."
                                } catch (_: Exception) { "Could not copy this approval." }
                            }) { Text("Copy private approval text") }
                        }
                        Button(enabled = idle && validNow && signature != null, onClick = { run(current) }) {
                            Text("Approve and run on this phone")
                        }
                        TextButton(enabled = idle, onClick = {
                            review = null
                            signature = null
                            signingDetails = false
                            status = ""
                        }) { Text("Edit originals") }
                    }
                }
            }
        }
    }
}
