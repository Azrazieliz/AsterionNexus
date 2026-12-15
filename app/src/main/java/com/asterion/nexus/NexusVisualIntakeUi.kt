package com.asterion.nexus

import android.content.ClipData
import android.content.ClipboardManager
import android.net.Uri
import android.os.CancellationSignal
import android.os.PersistableBundle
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
import com.asterion.nexus.NexusVisualIntake.Profile
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.Date

/** No enrollment or extraction on entry, picker return or scope inspection.
 * The detached signature is read only after explicit foreground consent. */
@Composable
internal fun NexusVisualIntakeUi(profile: String, protect: (Uri) -> Unit, onAcquired: () -> Unit) {
    if (!NexusFirstUse.canLearn(profile)) {
        Text("Image learning requires a compatible local projection runtime. Restore it before selecting originals.")
        return
    }
    val mode = Profile.entries.singleOrNull { it.code == profile } ?: return
    var show by remember(mode) { mutableStateOf(false) }
    Button(onClick = { show = true }, modifier = Modifier.fillMaxWidth()) {
        Text(if (mode == Profile.IMAGE) "Prepare a drawing run" else "Prepare a radiometric run")
    }
    if (show) VisualSelection(mode, protect) { complete ->
        show = false
        if (complete) onAcquired()
    }
}

@Composable
private fun VisualSelection(mode: Profile, protect: (Uri) -> Unit, exit: (Boolean) -> Unit) {
    val app = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    var documents by remember { mutableStateOf<Map<String, Uri>>(emptyMap()) }
    var third by remember { mutableStateOf(false) }
    var trusted by remember { mutableStateOf("") }
    var storageMiB by remember { mutableStateOf((NexusCreatorSpans.LEGACY_BYTES/(1L shl 20)).toString()) }
    var choosing by remember { mutableStateOf<String?>(null) }
    var review by remember { mutableStateOf<NexusVisualForeground.Review?>(null) }
    var active by remember { mutableStateOf<CancellationSignal?>(null) }
    var status by remember { mutableStateOf("") }
    var complete by remember { mutableStateOf(false) }
    val roles = NexusVisualRights.roles(mode, third) + "roster"

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) active?.cancel() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); active?.cancel() }
    }

    val picker = rememberLauncherForActivityResult(NexusGenesisDocument()) { uri ->
        val role = choosing
        choosing = null
        if (role != null && uri != null && active == null && !complete && (review == null) == (role != "signature")) {
            if (uri.scheme != "content" || uri.encodedAuthority != "com.android.externalstorage.documents" ||
                documents.any { it.key != role && it.value == uri }) {
                status = "Choose a separate file for each role from local device storage."
            } else {
                protect(uri)
                documents = documents + (role to uri)
                status = ""
            }
        }
    }

    fun run(approved: NexusVisualForeground.Review?) {
        if (active != null || choosing != null || complete || approved !== review ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val files = roles.map { documents[it] ?: return }
        val permit = documents["signature"]
        val fingerprint = trusted
        val maximum=NexusCreatorSpans.fromMiB(storageMiB)?:return
        if (approved != null && (permit == null || files != approved.documents || fingerprint != approved.trusted||
            approved.pin.maximumStorageBytes!=maximum)) return
        val signal = CancellationSignal()
        active = signal
        status = if (approved == null) "Checking originals and rights…" else "Rechecking the signed scope…"
        scope.launch {
            try {
                if (approved == null) {
                    val inspected = withContext(Dispatchers.IO) {
                        NexusVisualForeground.inspect(app, mode, files, fingerprint, signal,maximum)
                    }
                    signal.throwIfCanceled()
                    review = inspected
                    status = "The file hashes match. No learning has started."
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
                    status = if (complete) "Learning checkpoint saved. Open retained results for the comparison decision and trial state."
                        else "Paused at step $step of 12. Confirm the same scope to resume."
                }
            } catch (e: CancellationException) { throw e }
            catch (_: LinkageError) { status = "The matching visual runtime could not load." }
            catch (failure: Exception) {
                status = when {
                    signal.isCanceled -> "Stopped. Use the same files and permission to resume at a verified checkpoint."
                    failure is NexusCreatorSpans.StorageUnavailable -> checkNotNull(failure.message)
                    approved == null -> "Check local read access, owner fingerprint, rights roster, image grid and teaching data."
                    else -> "Could not verify or advance this run. Check the signature, time limits and exact original bytes."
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
                    Text(mode.code + "  /  Local originals", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = ::close) { Text(if (active != null) "Stop" else if (complete) "View runs" else "Close") }
                }
                if (status.isNotBlank()) Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                if (active != null) LinearProgressIndicator(Modifier.fillMaxWidth())
                else if (!complete) Column(Modifier.weight(1f).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    if (current == null) {
                        Text("Use matching RGBA PNGs with sides of 16–128 pixels in steps of eight and up to 8192 pixels total. Larger learning grids require more memory and cannot shrink. Use compact JSON. The annotation must identify protected and editable pixels. Supply only commitments for held-out files.")
                        OutlinedTextField(trusted, { value ->
                            val clean = value.trim().lowercase()
                            if (clean.length <= 64 && clean.all { it in "0123456789abcdef" }) trusted = clean
                        }, enabled = idle, singleLine = true, modifier = Modifier.fillMaxWidth(),
                            label = { Text("Independently trusted owner key SHA-256") })
                        if (mode == Profile.RADIOMETRIC) TextButton(enabled = idle, onClick = {
                            third = !third
                            documents = documents - "fit-2"
                        }) { Text(if (third) "Use two views including target" else "Add a third calibrated view") }
                        for (role in roles) {
                            val title = when (role) {
                                "roster" -> "Rights roster · nexus.visual-rights/1"
                                "fit-1" -> "Second calibrated view"
                                "fit-2" -> "Third calibrated view"
                                else -> role.replace('-', ' ').replaceFirstChar { it.uppercase() }
                            }
                            OutlinedButton(enabled = idle, onClick = {
                                choosing = role
                                picker.launch(if (role in setOf("source", "target", "fit-1", "fit-2")) arrayOf("image/png")
                                    else arrayOf("application/json", "text/plain", "application/octet-stream"))
                            }, modifier = Modifier.fillMaxWidth()) {
                                Text(if (role in documents) "Change · $title" else title)
                            }
                        }
                        NexusLearningStorageUi(storageMiB,{storageMiB=it},idle)
                        Button(enabled = idle && trusted.length == 64 && roles.all { it in documents }&&
                            NexusCreatorSpans.fromMiB(storageMiB)!=null, onClick = { run(null) }) {
                            Text("Retain local access and inspect")
                        }
                    } else {
                        Text(current.boundaries, style = MaterialTheme.typography.titleMedium)
                        Text("Valid from " + Date(current.notBefore) + " until " + Date(current.expires))
                        Text("Approval SHA-256: " + current.pin.binding)
                        Text("Have the owner sign the exact UTF-8 approval text with P-256 / SHA-256. It includes private permission details and hashes, not the originals.")
                        OutlinedButton(enabled = idle, onClick = {
                            val clip = ClipData.newPlainText("Private visual approval", current.pin.scope)
                            clip.description.extras = PersistableBundle().apply { putBoolean("android.content.extra.IS_SENSITIVE", true) }
                            status = try {
                                checkNotNull(app.getSystemService(ClipboardManager::class.java)).setPrimaryClip(clip)
                                "Approval text copied. Do not add a trailing newline."
                            } catch (_: Exception) { "Could not copy this approval." }
                        }) { Text("Copy private approval text") }
                        OutlinedButton(enabled = idle, onClick = {
                            choosing = "signature"
                            picker.launch(arrayOf("*/*"))
                        }) { Text(if ("signature" in documents) "Change signature" else "Select owner signature · DER") }
                        Text("Authorize up to 12 local updates and "+NexusCreatorSpans.label(current.pin.maximumStorageBytes)+
                            " of private learning storage. This exact limit is in the owner-signed scope.")
                        Button(enabled = idle && "signature" in documents, onClick = { run(current) }) {
                            Text("Approve and start or resume")
                        }
                        TextButton(enabled = idle, onClick = {
                            review = null
                            documents = documents - "signature"
                            status = ""
                        }) { Text("Edit originals") }
                    }
                }
            }
        }
    }
}
