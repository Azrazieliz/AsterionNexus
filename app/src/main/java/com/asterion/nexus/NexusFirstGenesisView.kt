package com.asterion.nexus

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.asterion.nexus.NexusGenesisJobs.Candidate
import com.asterion.nexus.NexusGenesisJobs.Permit
import com.asterion.nexus.NexusGenesisJobs.Review
import com.asterion.nexus.NexusFirstGenesis.Stage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

internal class NexusGenesisDocument : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

private data class Roster(val available: Boolean, val missing: List<String>, val damaged: Int,
                          val sources: List<Candidate>, val operator: String?, val writing: Boolean)
private data class Permission(val uri: Uri, val grant: Permit)
private enum class Consent { ENROLL, PREPARE, ISSUE }

/** Role selection is the only input accepted from another screen. A full
 * run must already exist in native private storage. No model, lowering,
 * chunks, lineage, or learning authority is accepted through this form. */
@Composable
internal fun NexusFirstGenesisPage(initial: String?, protect: (Uri) -> Unit,
                                    creativeOnly:Boolean=false,exit: (NexusPrivateReviewSource.Binding?) -> Unit) {
    var profile by remember { mutableStateOf(initial?.takeIf{!creativeOnly||it in NexusAstraCreatorChoices.executables}) }
    val chosen = profile
    var writing by remember { mutableStateOf(false) }
    var finished by remember(chosen) { mutableStateOf<Candidate?>(null) }
    if (chosen == "E07" && writing) {
        NexusFirstWritingPage(protect) { finished = it; writing = false }
        return
    }
    if (chosen != null) {
        key(chosen) { AttachedEdition(chosen, protect, { profile = null }, { writing = true }, finished, exit) }
        return
    }
    BackHandler { exit(null) }
    Surface(Modifier.fillMaxSize()) {
        LazyColumn(Modifier.fillMaxSize().safeDrawingPadding(), contentPadding = PaddingValues(18.dp)) {
            item {
                TextButton(onClick = { exit(null) }) { Text("‹  First editions") }
                Text("Historical first-edition benchmark", style = MaterialTheme.typography.headlineSmall)
                Text("This retained role sequence is for the original independent benchmark archive. Ordinary Executable preparation and signing use the permanent profile in Training without this roster.",
                    Modifier.padding(vertical = 12.dp), style = MaterialTheme.typography.bodyMedium)
            }
            items(NexusExecutableStream.roles.filter{!creativeOnly||it in NexusAstraCreatorChoices.executables}, key = { it }) { role ->
                HorizontalDivider()
                Row(Modifier.fillMaxWidth().clickable { profile = role }.heightIn(min = 56.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Text(role, color = MaterialTheme.colorScheme.primary)
                    Text(NexusInitialBaselines.profiles.getValue(role), Modifier.weight(1f).padding(horizontal = 16.dp),
                        style = MaterialTheme.typography.titleMedium)
                    Text("›")
                }
            }
        }
    }
}

@Composable
private fun AttachedEdition(profile: String, protect: (Uri) -> Unit, roles: () -> Unit,
                            acquireWriting: () -> Unit, finished: Candidate?, exit: (NexusPrivateReviewSource.Binding?) -> Unit) {
    val context = LocalContext.current
    val app = context.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val type = MaterialTheme.typography
    val scroll = rememberLazyListState()
    var roster by remember { mutableStateOf<Roster?>(null) }
    var selected by remember { mutableStateOf<Candidate?>(null) }
    var permission by remember { mutableStateOf<Permission?>(null) }
    var verified by remember { mutableStateOf<Review?>(null) }
    var signer by remember { mutableStateOf<Uri?>(null) }
    var choosingGrant by remember { mutableStateOf<Candidate?>(null) }
    var choosingSigner by remember { mutableStateOf<Review?>(null) }
    var consent by remember { mutableStateOf<Consent?>(null) }
    var running by remember { mutableStateOf<CancellationSignal?>(null) }
    var status by remember { mutableStateOf("") }
    var failure by remember { mutableStateOf("") }

    fun clearGrant() {
        permission = null
        verified = null
        signer = null
        choosingGrant = null
        choosingSigner = null
        consent = null
    }
    fun stop() {
        signer = null
        consent = null
        running?.cancel()
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) stop() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); stop() }
    }

    fun <T> work(label: String, problem: String, action: (CancellationSignal) -> T, done: (T) -> Unit) {
        if (running != null) return
        val signal = CancellationSignal()
        running = signal
        failure = ""
        status = label
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { signal.throwIfCanceled(); action(signal) }
                signal.throwIfCanceled()
                done(result)
            } catch (e: CancellationException) { throw e }
            catch (_: LinkageError) { failure = "The native first-edition runtime could not load." }
            catch (_: Exception) {
                failure = if (signal.isCanceled) "Stopped. Recheck this exact run to recover any private commit." else problem
            } finally {
                if (running === signal) {
                    if (failure.isNotBlank()) clearGrant()
                    status = ""
                    running = null
                }
            }
        }
    }

    fun refresh() {
        if (running != null) return
        clearGrant()
        selected = null
        roster = null
        work("Checking saved work", "Couldn’t read this device’s first-edition or acquisition records.", { signal ->
            val rows = NexusFirstFiles.entries(app)
            val missing = NexusFirstGenesis.missing(profile, rows)
            val available = NexusGenesisJobs.available()
            val sources = if (available) NexusFirstGenesis.choices(profile, NexusGenesisJobs.candidates(app, profile, signal))
                else emptyList()
            val operator = if (available && NexusGenesisJobs.singleJob(profile)) NexusGenesisJobs.operator(app, false) else null
            val writing = profile == "E07" && available && NexusCreatorTraining.fullWritingAvailable()
            Roster(available, missing, rows.count { it.optBoolean("incomplete") }, sources, operator, writing)
        }) { roster = it }
    }

    val grantPicker = rememberLauncherForActivityResult(NexusGenesisDocument()) { uri ->
        val requested = choosingGrant
        choosingGrant = null
        val pin = roster?.operator
        if (uri != null && pin != null && requested != null && requested == selected && running == null) {
            clearGrant()
            protect(uri)
            work("Reading the independent authorization", "Choose the current owner authorization for this exact run, operator and predecessor.", { signal ->
                require(uri.scheme == "content")
                NexusFirstGenesis.permit(requested, pin, NexusGenesisJobs.preview(app, requested, uri, signal))
            }) { permission = Permission(uri, it) }
        }
    }
    val signerPicker = rememberLauncherForActivityResult(NexusGenesisDocument()) { uri ->
        val expected = choosingSigner
        choosingSigner = null
        if (uri != null && expected != null && verified == expected && running == null && Stage.read(expected.stage).needsSigner) {
            signer = null
            protect(uri)
            if (uri.scheme == "content" && uri != permission?.uri) {
                signer = uri
                failure = ""
            } else failure = "Select the separate package-signing capability, not the authorization."
        }
    }

    fun confirm(action: Consent) {
        if (running != null || consent != action || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        consent = null
        val indexed = roster ?: return
        val source = selected ?: return
        if (!indexed.available || source !in indexed.sources || indexed.missing.isNotEmpty()) return
        if (action == Consent.ENROLL) {
            if (indexed.operator != null) return
            work("Enrolling the local operator", "Couldn’t enroll the device operator. No package was signed.", { signal ->
                signal.throwIfCanceled()
                checkNotNull(NexusGenesisJobs.operator(app, true))
            }) { roster = indexed.copy(operator = it) }
            return
        }
        val allowed = permission ?: return
        val grant = allowed.grant
        if (indexed.operator != grant.operatorSpkiPin) return
        if (action == Consent.PREPARE) {
            if (verified != null) return
            work("Building and verifying the private plan",
                "The full run, owner authorization, roster, or native plan could not be verified. No alternate source was used.",
                { signal ->
                    val result = NexusGenesisJobs.inspect(app, source, allowed.uri, signal, grant.grantSha256)
                    NexusFirstGenesis.review(source, grant, result)
                }) { verified = it }
            return
        }
        val reviewed = verified ?: return
        val key = signer
        if (Stage.read(reviewed.stage).needsSigner != (key != null)) return
        work("Checking the exact plan and signed edition",
            "The exact edition could not be confirmed. Recheck the same run and authorization before retrying.", { signal ->
                NexusFirstGenesis.review(source, grant, reviewed)
                val result = NexusGenesisJobs.create(app, reviewed, allowed.uri, key, signal)
                signal.throwIfCanceled()
                val pin = NexusFirstGenesis.arrival(reviewed, grant, result)
                require(NexusFirstGenesis.arrival(reviewed, grant, NexusFirstFiles.receipt(app, pin.key)) == pin)
                pin
            }) { exit(it) }
    }

    fun back() {
        when {
            running != null -> stop()
            selected != null -> { clearGrant(); selected = null; failure = "" }
            else -> roles()
        }
    }
    BackHandler { back() }
    LaunchedEffect(Unit) { refresh() }
    LaunchedEffect(selected, permission, verified, failure) { scroll.scrollToItem(0) }

    val idle = running == null && choosingGrant == null && choosingSigner == null
    val current = roster
    val source = selected
    val permit = permission?.grant
    val review = verified
    val stage = review?.let { Stage.read(it.stage) }
    val names = NexusInitialBaselines.profiles
    val before = NexusFirstGenesis.predecessors(profile)
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 18.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("BENCHMARK EDITION   /   $profile", Modifier.weight(1f), style = type.labelLarge,
                    color = MaterialTheme.colorScheme.primary)
                TextButton(onClick = ::back) {
                    Text(if (running != null) "Stop at boundary" else if (source == null) "Roles" else "Runs")
                }
            }
            Text(names.getValue(profile), style = type.headlineSmall)
            if (running != null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = type.bodyMedium)
            }
            LazyColumn(Modifier.weight(1f), state = scroll, contentPadding = PaddingValues(vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (failure.isNotBlank()) item {
                    Text(failure, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
                    TextButton(onClick = ::refresh, enabled = idle) { Text("Refresh saved work") }
                }
                if (current != null && source == null) {
                    item {
                        Text("Full acquisition", style = type.titleMedium)
                        Text(when {
                            profile == "E05" -> "This historical benchmark variant combines separate Sound and Writing runs. Ordinary Music can prepare its own complete audio acquisition in Training."
                            profile == "E09" && !NexusCreatorTraining.fullAvailable(profile) -> "This runtime lacks the private Creator interface. No new E09 run can start here."
                            profile == "E09" -> "The historical independent benchmark requires the exact 15 predecessor pins and its Motion observation. Ordinary File Creator learns and prepares from its own complete acquisition without them."
                            !NexusGenesisJobs.singleJob(profile) -> "This screen can’t create this Executable from one run. You can still open saved files in First editions."
                            !current.available -> "This runtime lacks native first-edition preparation or verification. It cannot turn a study into an Executable."
                            current.sources.isEmpty() -> "No complete $profile acquisition could be verified on this device. A component study or a signed plan alone is not enough."
                            current.missing.isNotEmpty() -> "Saved runs are listed below. The private prerequisites must be restored before you can continue."
                            else -> "Choose a retained run. This list does not authorize creation or establish quality."
                        }, style = type.bodyMedium)
                    }
                    item {
                        TextButton(onClick={
                            context.startActivity(NexusExecutableLearningActivity.training(context,profile))
                        },enabled=idle){Text("Open ordinary training")}
                    }
                    if (finished != null) item {
                        Text(if (finished in current.sources) "Your exact writing checkpoint is marked in the list below."
                            else "The selected writing checkpoint could not be independently reopened. No other run was selected.",
                            style = type.bodyMedium)
                    }
                    if (profile == "E07" && current.available) item {
                        if (current.writing) {
                            Button(enabled = idle, onClick = acquireWriting) { Text("Prepare or resume writing acquisition") }
                            Text("Start with four local text documents. This is separate from component studies. Earlier editions are required for signing, not for learning.",
                                style = type.bodySmall)
                        } else Text("This runtime cannot acquire the complete writing role.", style = type.bodyMedium)
                    }
                    if (current.available && idle) {
                        if (NexusCreatorTraining.fullAvailable(profile)) {
                            when (profile) {
                                "E01", "E02" -> item { NexusVisualIntakeUi(profile, protect, ::refresh) }
                                "E03", "E04" -> item { NexusSpatialIntakeUi(profile, protect, ::refresh) }
                                "E05" -> item { NexusSoundIntakeUi(protect, ::refresh) }
                                "E06" -> item { NexusVoiceIntakeUi(protect, ::refresh) }
                                "E08" -> item { NexusRecognitionIntakeUi(protect, ::refresh) }
                                "E09" -> item { NexusCreatorIntakeUi(protect) }
                            }
                        } else if (profile == "E01" || profile == "E02") item {
                            Text("This runtime cannot learn visual flow from the acquired codec. No new visual run can start here.",
                                style = type.bodyMedium)
                        }
                        if (profile in setOf("E01", "E02", "E03", "E04", "E05", "E06", "E08")) {
                            item { NexusFirstPairedEntry(profile, protect, ::refresh) }
                        }
                    }
                    item {
                        HorizontalDivider()
                        Text("Historical benchmark prerequisites", style = type.titleMedium, modifier = Modifier.padding(top = 12.dp))
                        Text(if (current.missing.isEmpty()) "Preceding roles indexed: " + before.size + ". Their exact signed chain must still be verified."
                            else "Not indexed: " + current.missing.joinToString(" · "), style = type.bodyMedium)
                        if (current.damaged > 0) Text("Unreadable receipts: " + current.damaged + ". Recover the original editions before continuing.")
                        if (profile == "E09") Text("The historical benchmark E09 signature requires its K06 Motion observation (D23 / G11). It is not an ordinary learning or production prerequisite.")
                        Text("The historical seven Knowledge receipts are benchmark evidence only. Ordinary Executables do not need to recreate this collection.", style = type.bodySmall)
                        TextButton(onClick = { exit(null) }, enabled = idle) { Text("View first editions") }
                    }
                    current.operator?.let { pin -> item { CreatorPin("Local operator · public key SHA-256", pin) } }
                    items(current.sources, key = { it.job }) { candidate ->
                        OutlinedButton(onClick = { selected = candidate; failure = "" }, enabled = idle && current.missing.isEmpty(),
                            modifier = Modifier.fillMaxWidth()) {
                            Text((if (candidate == finished) "Just checked · " else "Run ") + candidate.job.take(12) +
                                " · step " + candidate.step + " · " + candidate.checkpointSha256.take(12))
                        }
                    }
                    item { TextButton(onClick = ::refresh, enabled = idle) { Text("Refresh") } }
                } else if (current != null && source != null) {
                    item {
                        Text(when {
                            review != null -> "3  /  " + stage!!.title
                            permit != null -> "2  /  Prepare the private plan"
                            else -> "1  /  Authorize this run"
                        }, style = type.titleMedium)
                        Text("Retained step " + source.step + " · run " + source.job, style = type.bodyMedium)
                    }
                    if (current.operator == null) item {
                        Text("This device needs an operator key to sign the preparation record. Its public fingerprint must be approved independently.")
                        OutlinedButton(enabled = idle, onClick = { consent = Consent.ENROLL }) { Text("Review local enrollment") }
                    }
                    else item {
                        CreatorPin("Local operator · public key SHA-256", current.operator)
                        CreatorPin("Acquisition request", source.requestSha256)
                        CreatorPin("Retained checkpoint", source.checkpointSha256)
                        if (review == null) {
                            Text("Choose only the independent owner authorization. The native runtime reads the attached acquisition on this device.", style = type.bodyMedium)
                            OutlinedButton(enabled = idle, onClick = {
                                clearGrant()
                                choosingGrant = source
                                try { grantPicker.launch(arrayOf("*/*")) }
                                catch (_: Exception) { choosingGrant = null; failure = "The document picker is unavailable." }
                            }) { Text(if (permit == null) "Choose authorization" else "Replace authorization") }
                        }
                    }
                    if (permit != null) item {
                        Text("Owner namespace · " + permit.namespace, style = type.bodyMedium)
                        Text("Authority epoch " + permit.epoch + " · held-out originals " + permit.heldOutCount, style = type.bodyMedium)
                        Text("This policy allows private construction, product execution and independent evaluation. Only first-edition construction is requested here.",
                            style = type.bodySmall)
                        CreatorPin("Package signing public key", permit.packagePublicKey)
                        CreatorPin("Independent authorization", permit.grantSha256)
                        CreatorPin("Previous · " + before.last(), permit.predecessor)
                        permit.preCreatorDigest?.let { CreatorPin("K06 independent pre-Creator observation", it) }
                        Text("Byte limits · source " + permit.maximumSourceBytes + " · prior editions " + permit.maximumPriorBytes +
                            " · new file " + permit.maximumBytes, style = type.bodySmall)
                        if (review == null) Button(enabled = idle, onClick = { consent = Consent.PREPARE }) { Text("Review preparation") }
                    }
                    if (review != null && stage != null) item {
                        HorizontalDivider()
                        Text(review.components.joinToString(" · "), style = type.titleMedium)
                        Text("Parameters · " + review.parameterCount + "   /   source bytes · " + review.sourceBytes)
                        CreatorPin("Evidence signer · public key SHA-256", review.signerSha256)
                        CreatorPin("Model revision", review.modelRevision)
                        CreatorPin("Selector", review.selectorDigest)
                        CreatorPin("Verified lineage", review.lineageSha256)
                        CreatorPin("Private plan", review.planSha256)
                        if (stage.needsSigner) OutlinedButton(enabled = idle, onClick = {
                            signer = null
                            choosingSigner = review
                            try { signerPicker.launch(arrayOf("*/*")) }
                            catch (_: Exception) { choosingSigner = null; failure = "The document picker is unavailable." }
                        }) { Text(if (signer == null) "Choose package signer" else "Replace package signer") }
                        Button(enabled = idle && stage.needsSigner == (signer != null),
                            onClick = { consent = Consent.ISSUE }) { Text(stage.title) }
                    }
                }
            }
        }
    }

    consent?.let { action ->
        val title = when (action) {
            Consent.ENROLL -> "Enroll a local operator?"
            Consent.PREPARE -> "Prepare this acquisition?"
            Consent.ISSUE -> checkNotNull(stage).title + "?"
        }
        AlertDialog(onDismissRequest = { consent = null }, title = { Text(title) }, text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(profile + " · " + names.getValue(profile))
                Text(when (action) {
                    Consent.ENROLL -> "Create a non-exportable operator key on this device. It cannot sign an Executable or authorize its own use. The owner must approve its fingerprint separately."
                    Consent.PREPARE -> "Prepare local source spans and an operator-signed plan using only this verified run. Check the authorized predecessors and held-out separation. This does not sign a package."
                    Consent.ISSUE -> if (stage!!.needsSigner) "Use the selected signing capability for this exact private first edition. Independently reopen the signed bytes. Any existing edition must remain untouched."
                        else "Verify only the existing private file and its matching receipt. Recover an interrupted receipt if required. Do not sign or replace a file."
                })
                if (action != Consent.ENROLL) {
                    Text("Namespace · " + checkNotNull(permit).namespace)
                    CreatorPin("Source checkpoint", checkNotNull(source).checkpointSha256)
                    if (action == Consent.ISSUE) CreatorPin("Private plan", checkNotNull(review).planSha256)
                }
                Text("No training, publication, canonical write or benchmark.", style = type.bodySmall)
            }
        }, confirmButton = {
            Button(enabled = idle, onClick = { confirm(action) }) {
                Text(when (action) { Consent.ENROLL -> "Enroll"; Consent.PREPARE -> "Prepare privately"; Consent.ISSUE -> checkNotNull(stage).title })
            }
        }, dismissButton = { TextButton(onClick = { consent = null }) { Text("Cancel") } })
    }
}
