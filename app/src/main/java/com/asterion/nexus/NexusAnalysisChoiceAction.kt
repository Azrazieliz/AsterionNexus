package com.asterion.nexus

import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** This is the owner Analysis choice in the existing Core Activity.
 * WD ViT, the general Models catalogue and the restore-only action are separate. */
@Composable
internal fun NexusAnalysisChoiceAction() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var shown by remember { mutableStateOf<NexusCoreAnalysisSelection.Screen?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(false) }
    var active by remember { mutableStateOf<CancellationSignal?>(null) }
    var refresh by remember { mutableIntStateOf(0) }
    var withdraw by remember { mutableStateOf<NexusCoreAnalysisSelection.LocalChoice?>(null) }
    var confirm by remember { mutableStateOf<AnalysisPicks?>(null) }
    val request = shown?.request
    val receipt = shown?.receipt
    var packageDoc by remember(request?.nonce) { mutableStateOf<Uri?>(null) }
    var grantDoc by remember(request?.nonce) { mutableStateOf<Uri?>(null) }
    var picking by remember { mutableStateOf<Pair<String, Boolean>?>(null) }

    LaunchedEffect(context, refresh) {
        while (true) {
            shown = withContext(Dispatchers.IO) { runCatching { NexusCoreAnalysisSelection.screen(context) }.getOrNull() }
            delay(if (shown?.request == null) 4_000L else 1_500L)
        }
    }
    DisposableEffect(context) { onDispose { active?.cancel() } }

    fun action(failure: String, operation: (CancellationSignal) -> String?) {
        if (busy) return
        val signal = CancellationSignal()
        active = signal
        busy = true
        notice = null
        scope.launch {
            try {
                notice = withContext(Dispatchers.IO) { operation(signal) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: OperationCanceledException) {
                notice = "Analysis verification cancelled. Your saved choice is unchanged."
            } catch (_: LinkageError) {
                notice = "The native Analysis runtime is unavailable. Your saved choice is unchanged."
            } catch (_: Exception) {
                notice = failure
            } finally {
                active = null
                busy = false
                refresh++
            }
        }
    }

    val packagePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val ticket = picking
        picking = null
        if (uri?.scheme == "content" && ticket == (shown?.receipt?.request?.nonce to true)) packageDoc = uri
    }
    val grantPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val ticket = picking
        picking = null
        if (uri?.scheme == "content" && ticket == (shown?.receipt?.request?.nonce to false)) grantDoc = uri
    }
    Text("Asterion Analysis", style = MaterialTheme.typography.titleMedium)
    val screen = shown
    if (screen == null) {
        Text("Checking Core’s independently approved Analysis selection.")
    } else {
        when (val choice = screen.choice.state) {
            is NexusCoreAnalysisSelection.State.Selected -> Text("Approved edition · " + choice.ref.edition.take(16))
            is NexusCoreAnalysisSelection.State.Held -> Text("Core kept the saved Analysis choice on hold.")
            NexusCoreAnalysisSelection.State.Unselected -> Text("No approved owner Analysis file is selected.")
        }
        if (request == null) {
            if (!screen.controlPeerPresent) {
                Text("The authorized Asterion Control app is required to approve a new Analysis edition.")
            } else if (!screen.canRequestReview) {
                Text("Core couldn’t start a review right now. Reopen Core to try again.")
            }
            TextButton(enabled = screen.canRequestReview && !busy && screen.choice.authority >= 0, onClick = {
                action("Could not request an independent review. Reopen Core and try again.") {
                    check(NexusCoreAnalysisSelection.requestControlApproval(context, screen.choice))
                    null // Show only the current request status, not a lingering success message.
                }
            }) { Text(if (screen.choice.canWithdraw) "Request a different Analysis edition" else "Request Analysis approval") }
        } else {
            if (receipt == null) {
                when {
                    !screen.controlPeerPresent -> Text("This request is pending, but the authorized Asterion Control app is not available.")
                    screen.openedInControl -> Text("Asterion Control opened this request. Independent approval is still pending.")
                    else -> Text("Asterion Control hasn’t opened this request yet. Open Analysis review in Control. If it isn’t listed, use a Control release that supports Analysis review.")
                }
            } else {
                Text("Independent approval received · grant " + receipt.grantSha.take(16))
                TextButton(enabled = !busy && picking == null, onClick = {
                    picking = receipt.request.nonce to true
                    if (runCatching { packagePicker.launch(arrayOf("*/*")) }.isFailure) picking = null
                }) { Text(if (packageDoc == null) "Choose Analysis .asterion file" else "Analysis file selected · Change") }
                TextButton(enabled = !busy && picking == null, onClick = {
                    picking = receipt.request.nonce to false
                    if (runCatching { grantPicker.launch(arrayOf("*/*")) }.isFailure) picking = null
                }) { Text(if (grantDoc == null) "Choose signed Analysis grant" else "Grant selected · Change") }
                val packageUri = packageDoc
                val grantUri = grantDoc
                Button(enabled = !busy && picking == null && packageUri != null && grantUri != null,
                    onClick = { if (packageUri != null && grantUri != null) confirm = AnalysisPicks(receipt, packageUri, grantUri) }) {
                    Text("Review and use Analysis")
                }
            }
            TextButton(enabled = !busy, onClick = {
                action("This approval request is no longer current.") {
                    check(NexusCoreAnalysisSelection.cancelRequest(context, request))
                    "Approval request cancelled. Your saved choice is unchanged."
                }
            }) { Text("Cancel approval request") }
        }
        if (screen.choice.canWithdraw) TextButton(enabled = !busy, onClick = { withdraw = screen.choice }) {
            Text("Withdraw Analysis approval")
        }
    }
    if (busy && active != null) TextButton(onClick = { active?.cancel() }) { Text("Cancel verification") }
    notice?.let { Text(it, style = MaterialTheme.typography.bodySmall) }

    confirm?.let { pick ->
        AlertDialog(onDismissRequest = { confirm = null }, title = { Text("Use the independently approved Analysis?") },
            text = { Text("Core will verify both selected documents. A saved run keeps its original edition and progress. To use a different edition, start a new run explicitly.") },
            confirmButton = { TextButton(enabled = !busy && receipt == pick.receipt, onClick = {
                confirm = null
                action("Analysis could not be verified. Use the exact independently approved file and signed grant. Your saved choice is unchanged.") { signal ->
                    checkNotNull(NexusCoreAnalysisSelection.select(context, pick.packageUri, pick.grantUri, pick.receipt, signal))
                    "Approved Analysis selected. Your saved work is unchanged."
                }
            }) { Text("Verify and use Analysis") } },
            dismissButton = { TextButton(onClick = { confirm = null }) { Text("Not now") } })
    }
    withdraw?.let { expected ->
        AlertDialog(onDismissRequest = { withdraw = null }, title = { Text("Withdraw this Analysis approval?") },
            text = { Text("Core will stop using this approval. Previous results and already saved progress stay in place. WD ViT is not enabled by this action.") },
            confirmButton = { TextButton(enabled = !busy && shown?.choice == expected, onClick = {
                withdraw = null
                action("Core changed while the dialog was open. No choice was withdrawn.") {
                    check(NexusCoreAnalysisSelection.withdraw(context, expected))
                    "Analysis approval withdrawn. Saved work is unchanged."
                }
            }) { Text("Withdraw approval") } },
            dismissButton = { TextButton(onClick = { withdraw = null }) { Text("Keep approval") } })
    }
}

private data class AnalysisPicks(
    val receipt: NexusCoreApproval.Receipt, val packageUri: Uri, val grantUri: Uri
)
