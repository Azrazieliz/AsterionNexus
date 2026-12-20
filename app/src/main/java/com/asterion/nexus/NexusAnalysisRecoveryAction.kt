package com.asterion.nexus

import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Reopen the protected original only for the existing verified receiver
 * decision. Never promote an unapproved file or automatically allow WD ViT. */
@Composable
internal fun NexusAnalysisRecoveryAction() {
    val context = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var ticket by remember { mutableStateOf<NexusCoreAnalysisSelection.RestoreTicket?>(null) }
    var selected by remember { mutableStateOf<NexusCoreAnalysisSelection.RestoreTicket?>(null) }
    var active by remember { mutableStateOf<CancellationSignal?>(null) }
    var notice by remember { mutableStateOf<String?>(null) }
    var held by remember { mutableStateOf(false) }
    var missing by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    LaunchedEffect(context,revision) {
        val observed = withContext(Dispatchers.IO) {
            try { NexusCoreAnalysisSelection.state(context) to NexusCoreAnalysisSelection.restoreTicket(context) }
            catch (e:CancellationException) { throw e }
            catch (_:Exception) { null }
        }
        ticket = observed?.second
        held = observed?.first is NexusCoreAnalysisSelection.State.Held
        missing = observed?.first == NexusCoreAnalysisSelection.State.Unselected
    }
    DisposableEffect(context) { onDispose { active?.cancel() } }
    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val shown = selected
        selected = null
        if(uri != null && shown != null) {
            val cancel = CancellationSignal()
            active = cancel
            scope.launch {
                try {
                    withContext(Dispatchers.IO) {
                        NexusCoreAnalysisSelection.restoreApprovedPackage(context,uri,shown,cancel)
                    }
                    notice = "Approved Analysis file restored. Your progress is unchanged."
                } catch (e:CancellationException) {
                    throw e
                } catch (_:Exception) {
                    notice = "Could not restore the approved edition. Use the exact original for the saved approval and reopen Core if the run changed."
                } catch (_:LinkageError) {
                    notice = "The native Analysis runtime is unavailable. The saved approval is unchanged."
                } finally {
                    active = null
                    revision++
                }
            }
        }
    }
    val shown = ticket
    if(shown != null) {
        if(held) Text("The saved Analysis approval is intact. Restore its exact original to continue.",
            style=MaterialTheme.typography.bodyMedium)
        TextButton(enabled=active == null && selected == null,onClick={
            selected=shown
            pick.launch(arrayOf("*/*"))
        }) { Text("Restore approved Analysis file") }
    } else if(held) {
        Text("Core cannot verify the saved receiver approval. The exact owner Analysis file and its independently approved signed grant are required.",
            style=MaterialTheme.typography.bodyMedium)
    }
    if(missing) Text("No approved Asterion Analysis file is selected. Core needs the exact signed Analysis file and its independently approved receiver grant.",
        style=MaterialTheme.typography.bodyMedium)
    notice?.let { Text(it,style=MaterialTheme.typography.bodySmall) }
}
