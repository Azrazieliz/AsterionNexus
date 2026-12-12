package com.asterion.nexus

import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class SoundIssuance(val choice: NexusFirstSoundDecision.Selection,
                                 val review: NexusGenesisJobs.SoundReview)

/** Only reachable from this exact successful, operator-signed E05 preview. */
@Composable
internal fun NexusFirstSoundEditionEntry(signed: NexusGenesisJobs.SignedPairReview, preview: NexusGenesisSound.Summary,
                                         protect: (Uri) -> Unit, onIssued: () -> Unit) {
    if (signed.sha256 != preview.scopeSha256 || !NexusGenesisJobs.pairPreparationAvailable()) return
    key(signed, preview) {
        var open by remember { mutableStateOf(false) }
        OutlinedButton(onClick = { open = true }) { Text("Prepare or reopen Sound") }
        if (open) SoundEdition(signed, preview, protect, onIssued) { open = false }
    }
}

@Composable
private fun SoundEdition(signed: NexusGenesisJobs.SignedPairReview, preview: NexusGenesisSound.Summary,
                         protect: (Uri) -> Unit, onIssued: () -> Unit, close: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val decision = NexusFirstSoundDecision
    var owner by remember { mutableStateOf("") }
    var selected by remember { mutableStateOf<NexusFirstSoundDecision.Selection?>(null) }
    var saved by remember { mutableStateOf<NexusGenesisJobs.PreparedSound?>(null) }
    var running by remember { mutableStateOf<CancellationSignal?>(null) }
    var choosing by remember { mutableStateOf(false) }
    var status by remember { mutableStateOf("") }
    var issuance by remember { mutableStateOf<SoundIssuance?>(null) }
    var signer by remember { mutableStateOf<Uri?>(null) }
    var confirm by remember { mutableStateOf(false) }
    var details by remember { mutableStateOf(false) }
    var pendingApproval by remember { mutableStateOf<NexusGenesisJobs.PreparedSound?>(null) }
    var pendingSigner by remember { mutableStateOf<SoundIssuance?>(null) }

    fun resetIssue() {
        issuance = null
        signer = null
        confirm = false
        pendingApproval = null
        pendingSigner = null
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) {
            confirm = false
            signer = null
            running?.cancel()
        } }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); running?.cancel() }
    }

    fun <T> work(label: String, error: String, action: (CancellationSignal) -> T, done: (T) -> Unit) {
        if (running != null) return
        val signal = CancellationSignal()
        running = signal
        status = label
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) { signal.throwIfCanceled(); action(signal) }
                signal.throwIfCanceled()
                status = ""
                done(result)
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: LinkageError) { status = "This build cannot open the Files runtime." }
            catch (_: Exception) {
                status = if (signal.isCanceled) "Stopped. Reopen before trying another action." else error
            } finally { running = null }
        }
    }

    val permitPicker = rememberLauncherForActivityResult(NexusGenesisDocument()) { uri ->
        val requested = choosing
        choosing = false
        if (uri != null && requested && running == null) {
            protect(uri)
            val trusted = owner
            work("Checking the owner decision…", "Check the owner fingerprint, signed preparation, preview and expiry.", { signal ->
                val checked = decision.read(app, uri, trusted, signal)
                decision.prepare(signed, preview, checked.approval, System.currentTimeMillis())
                checked.selection
            }) { selected = it }
        }
    }

    fun retain(choice: NexusFirstSoundDecision.Selection, create: Boolean) {
        resetIssue()
        work(if (create) "Checking eleven earlier files and saving privately…" else "Reopening and verifying…",
            "Check the eleven previous files, approvals and expiry. A consumed permit can only reopen its original preparation.",
            { signal ->
                val checked = decision.read(app, choice.uri, choice.fingerprint, signal, choice)
                val permit = decision.prepare(signed, preview, checked.approval, System.currentTimeMillis())
                val result = if (create) NexusGenesisJobs.preparePair(app, signed.bytes(), signed.signature(),
                    signed.sha256, checked.approval, signal) else NexusGenesisJobs.reopenPair(app, signed.bytes(),
                    signed.signature(), signed.sha256, checked.approval, signal)
                decision.verify(result, preview, permit)
                result
            }) {
            saved = it
            status = "Private preparation verified. No edition issued."
        }
    }

    val issuancePicker = rememberLauncherForActivityResult(NexusGenesisDocument()) { uri ->
        val prepared = pendingApproval
        pendingApproval = null
        val preparation = selected
        if (uri != null && prepared != null && prepared == saved && preparation != null && running == null) {
            protect(uri)
            work("Checking the separate issuance decision…",
                "The issuance decision, owner or saved preparation could not be verified.", { signal ->
                decision.distinct(app, preparation.uri, uri)
                val first = decision.read(app, preparation.uri, preparation.fingerprint, signal, preparation)
                val second = decision.read(app, uri, preparation.fingerprint, signal)
                val now = System.currentTimeMillis()
                val permit = decision.prepare(signed, preview, first.approval, now)
                decision.verify(prepared, preview, permit)
                NexusGenesisSoundIssue.approve(permit, prepared, second.approval, now)
                val review = NexusGenesisJobs.reviewSound(app, signed.bytes(), signed.signature(), signed.sha256,
                    first.approval, second.approval, signal)
                decision.checkReview(prepared, preparation.fingerprint, second.selection.signedSha, review)
                SoundIssuance(second.selection, review)
            }) { issuance = it }
        }
    }

    val signerPicker = rememberLauncherForActivityResult(NexusGenesisDocument()) { uri ->
        val expected = pendingSigner
        pendingSigner = null
        if (uri != null && expected != null && expected == issuance && running == null && expected.review.stage == "new") {
            protect(uri)
            val preparation = checkNotNull(selected)
            work("Checking the separate signer selection…", "Select a different local signing document.", {
                decision.distinct(app, preparation.uri, expected.choice.uri, uri)
                uri
            }) { signer = it }
        }
    }

    fun issue(preparation: NexusFirstSoundDecision.Selection, reviewed: SoundIssuance) {
        val key = signer
        resetIssue()
        work("Checking the exact files and signed receipt…",
            "The action was not verified. Check the saved receipt and review the same approvals again.", { signal ->
            val stage = reviewed.review.stage
            require((stage == "new") == (key != null))
            decision.distinct(app, *listOfNotNull(preparation.uri, reviewed.choice.uri, key).toTypedArray())
            val first = decision.read(app, preparation.uri, preparation.fingerprint, signal, preparation)
            val second = decision.read(app, reviewed.choice.uri, preparation.fingerprint, signal, reviewed.choice)
            val permit = decision.prepare(signed, preview, first.approval, System.currentTimeMillis())
            decision.verify(reviewed.review.prepared, preview, permit)
            decision.checkReview(reviewed.review.prepared, preparation.fingerprint, second.selection.signedSha, reviewed.review)
            val result = NexusGenesisJobs.createSound(app, signed.bytes(), signed.signature(), signed.sha256,
                first.approval, second.approval, reviewed.review, key, signal)
            decision.arrival(reviewed.review, result)
        }) { onIssued() }
    }

    val idle = running == null && !choosing && pendingApproval == null && pendingSigner == null && !confirm
    val current = issuance
    val choice = selected
    val ready = saved
    AlertDialog(onDismissRequest = { if (idle) close() else running?.cancel() },
        title = { Text("Private Sound edition") },
        text = {
            Column(Modifier.fillMaxWidth().heightIn(max = 470.dp).verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text("Preparation checks K01–K07 and E01–E04. It uses this exact preview and never signs a package.")
                SelectionContainer {
                    Text("Scope: " + preview.scopeSha256 + "\nPlan: " + preview.planSha256,
                        style = MaterialTheme.typography.bodySmall)
                }
                TextButton(enabled = idle, onClick = { details = !details }) {
                    Text(if (details) "Hide scope details" else "Show scope for independent approval")
                }
                if (details) {
                    val raw = remember(signed) { NexusGenesisInput.exact(signed.bytes(), NexusGenesisPair.MAX_LOWERING) }
                    val expiry = remember(raw) { org.json.JSONObject(raw).getLong("expiresAtUtcMs") }
                    Text("Expires " + java.text.DateFormat.getDateTimeInstance().format(java.util.Date(expiry)) +
                        ". Keep this preview open. A new review creates a different scope.")
                    SelectionContainer { Text(raw, style = MaterialTheme.typography.bodySmall) }
                }
                if (choice == null) {
                    OutlinedTextField(value = owner, onValueChange = { value ->
                        val clean = value.trim().lowercase()
                        if (clean.length <= 64 && clean.all { it in "0123456789abcdef" }) owner = clean
                    }, enabled = idle, label = { Text("Owner fingerprint · SHA-256") },
                        supportingText = { Text("Obtain separately. Never enter a signing key.") })
                    Button(enabled = idle && owner.length == 64, onClick = {
                        choosing = true
                        try { permitPicker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
                        catch (_: Exception) { choosing = false; status = "Document picker unavailable." }
                    }) { Text("Check signed preparation") }
                } else {
                    SelectionContainer {
                        Text("Owner: " + choice.fingerprint + "\nPreparation: " + choice.signedSha,
                            style = MaterialTheme.typography.bodySmall)
                    }
                    if (ready == null) {
                        Text("Save " + preview.sourceBytes + " bytes privately. The permit is single-use, even if a save is interrupted.")
                        Button(enabled = idle, onClick = { retain(choice, true) }) { Text("Approve and save once") }
                    }
                    OutlinedButton(enabled = idle, onClick = { retain(choice, false) }) { Text("Reopen saved preparation") }
                    if (ready != null) SelectionContainer {
                        Text("Namespace: " + ready.namespace + "\nLineage: " + ready.lineageSha256 +
                            "\nVerification: " + ready.verificationSha256, style = MaterialTheme.typography.bodySmall)
                    }
                    if (ready != null) {
                        HorizontalDivider()
                        Text("Separate issuance decision", style = MaterialTheme.typography.titleSmall)
                        OutlinedButton(enabled = idle, onClick = {
                            resetIssue()
                            pendingApproval = ready
                            try { issuancePicker.launch(arrayOf("application/json", "text/plain", "application/octet-stream")) }
                            catch (_: Exception) { pendingApproval = null; status = "Document picker unavailable." }
                        }) { Text("Review signed issuance") }
                        if (current != null) {
                            val stage = NexusFirstGenesis.Stage.read(current.review.stage)
                            SelectionContainer {
                                Text("Grant: " + current.choice.signedSha + "\nPackage public key: " +
                                    current.review.packagePublicKey + "\nBinding: " + current.review.genesisSha256 +
                                    "\nLimit: " + current.review.maximumBytes + " bytes", style = MaterialTheme.typography.bodySmall)
                            }
                            if (stage.needsSigner) OutlinedButton(enabled = idle, onClick = {
                                signer = null
                                pendingSigner = current
                                try { signerPicker.launch(arrayOf("*/*")) }
                                catch (_: Exception) { pendingSigner = null; status = "Document picker unavailable." }
                            }) { Text(if (signer == null) "Choose separate package signer" else "Replace package signer") }
                            Button(enabled = idle && (stage.needsSigner == (signer != null)),
                                onClick = { confirm = true }) { Text(stage.title) }
                        }
                    }
                    TextButton(enabled = idle, onClick = { resetIssue(); selected = null; saved = null; status = "" }) {
                        Text("Change owner or preparation")
                    }
                }
                if (status.isNotBlank()) Text(status)
            }
        },
        confirmButton = { TextButton(onClick = { if (idle) close() else running?.cancel() }) {
            Text(if (idle) "Close" else "Stop")
        } })

    if (confirm && choice != null && current != null) {
        val stage = NexusFirstGenesis.Stage.read(current.review.stage)
        AlertDialog(onDismissRequest = { confirm = false }, title = { Text(stage.title + "?") },
            text = { Text(if (stage.needsSigner)
                "Use the selected Ed25519 signer once for this exact private Sound edition. The authorization can be consumed even if writing is interrupted. This does not publish or certify quality."
                else "Verify the existing signed Sound file and its receipt. No new signing or publication.") },
            confirmButton = { TextButton(onClick = { if (confirm) issue(choice, current) }) { Text(stage.title) } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
    }
}
