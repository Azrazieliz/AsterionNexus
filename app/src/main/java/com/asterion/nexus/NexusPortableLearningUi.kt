package com.asterion.nexus

import android.net.Uri
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.Closeable
import java.util.concurrent.atomic.AtomicReference

private enum class PortableLearningAction {
    EXPORT, EXPORT_PREDECESSOR, IMPORT;
    val exporting get() = this != IMPORT
}

/** Process-local ownership only. No password participates in saved UI state. */
private class PortableLearningPassword {
    private var value: CharArray? = null
    fun replace(next: CharArray) { clear(); value = next }
    fun take(): CharArray? = value.also { value = null }
    fun clear() { take()?.fill('\u0000') }
}

/** Closing the selected provider stream also interrupts blocked file IO. */
private class PortableLearningTransfer {
    val signal = CancellationSignal()
    private val opened = AtomicReference<Closeable?>(null)
    fun attach(stream: Closeable) {
        check(opened.compareAndSet(null, stream))
        if (signal.isCanceled) {
            runCatching { opened.getAndSet(null)?.close() }
            signal.throwIfCanceled()
        }
    }
    fun release(stream: Closeable) { opened.compareAndSet(stream, null) }
    fun cancel() {
        signal.cancel()
        runCatching { opened.getAndSet(null)?.close() }
    }
}

@Composable
internal fun NexusPortableLearningUi(profile: String) {
    val c = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val pendingPassword = remember(profile) { PortableLearningPassword() }
    var expanded by remember(profile) { mutableStateOf(false) }
    var selected by remember(profile) { mutableStateOf<String?>(null) }
    var selectionKnown by remember(profile) { mutableStateOf(false) }
    var selectionEpoch by remember(profile) { mutableIntStateOf(0) }
    var selecting by remember(profile) { mutableStateOf(false) }
    var pendingExport by remember(profile) { mutableStateOf<PortableLearningAction?>(null) }
    var clearing by remember(profile) { mutableStateOf(false) }
    var active by remember(profile) { mutableStateOf<PortableLearningTransfer?>(null) }
    var dialog by remember(profile) { mutableStateOf<PortableLearningAction?>(null) }
    var importDocument by remember(profile) { mutableStateOf<Uri?>(null) }
    var importMiB by remember(profile) { mutableStateOf("") }
    var password by remember(profile) { mutableStateOf("") }
    var repeated by remember(profile) { mutableStateOf("") }
    var message by remember(profile) { mutableStateOf("") }
    var problem by remember(profile) { mutableStateOf("") }

    fun clearForm() { password = ""; repeated = ""; dialog = null; importDocument = null }
    fun refreshSelection() {
        val epoch = ++selectionEpoch
        scope.launch {
            try {
                val current = withContext(Dispatchers.IO) { NexusPortableLearning.selected(c, profile) }
                if (selectionEpoch == epoch) { selected = current; selectionKnown = true }
            }
            catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) { if (selectionEpoch == epoch) { selectionKnown = false; problem = "The retained checkpoint selection could not be read." } }
        }
    }
    LaunchedEffect(profile) {
        val epoch = ++selectionEpoch
        try {
            val current = withContext(Dispatchers.IO) { NexusPortableLearning.selected(c, profile) }
            if (selectionEpoch == epoch) { selected = current; selectionKnown = true }
        }
        catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { if (selectionEpoch == epoch) { selectionKnown = false; problem = "The retained checkpoint selection could not be read." } }
    }
    DisposableEffect(profile, lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) {
                active?.cancel()
                // A user-launched document picker is the only pending action
                // allowed to retain the transient export password.
                if (!selecting) { pendingPassword.clear(); clearForm() }
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            active?.cancel()
            pendingPassword.clear()
            clearForm()
        }
    }

    fun transfer(action: PortableLearningAction, uri: Uri, secret: CharArray, byteLimit: Long? = null) {
        if (active != null || clearing) { secret.fill('\u0000'); return }
        val task = PortableLearningTransfer()
        ++selectionEpoch
        active = task
        problem = ""
        message = if (action.exporting) "Encrypting and exporting the learned checkpoint…"
            else "Decrypting and verifying the selected checkpoint…"
        val work = scope.launch {
            try {
                val imported = withContext(Dispatchers.IO) {
                    task.signal.throwIfCanceled()
                    val descriptor = checkNotNull(c.contentResolver.openFileDescriptor(uri,
                        if (action.exporting) "wt" else "r", task.signal))
                    if (action.exporting) {
                        ParcelFileDescriptor.AutoCloseOutputStream(descriptor).use { output ->
                            task.attach(output)
                            try { NexusPortableLearning.exportCheckpoint(c, profile, output, secret, task.signal,
                                predecessor = action == PortableLearningAction.EXPORT_PREDECESSOR) }
                            finally { task.release(output) }
                        }
                        null
                    } else {
                        ParcelFileDescriptor.AutoCloseInputStream(descriptor).use { input ->
                            task.attach(input)
                            try { NexusPortableLearning.importCheckpoint(c, profile, input, secret, task.signal, byteLimit) }
                            finally { task.release(input) }
                        }
                    }
                }
                task.signal.throwIfCanceled()
                if (active === task) {
                    if (action == PortableLearningAction.IMPORT) check(!imported.isNullOrBlank())
                    message = if (action.exporting) "Encrypted learning checkpoint saved."
                        else checkNotNull(imported)
                }
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: LinkageError) {
                problem = "The native checkpoint runtime could not load."
                message = if (action.exporting) "Treat the destination document as incomplete." else ""
            } catch (limited: NexusPortableLearning.Capacity) {
                problem = limited.message.orEmpty()
                message = if (action.exporting) "Treat the destination document as incomplete."
                    else "The retained selection is shown in this panel."
            } catch (_: Exception) {
                if (action.exporting) {
                    problem = if (task.signal.isCanceled) "Export stopped." else "The checkpoint could not be exported. Check destination access and the retained learned edition."
                    message = "Treat the destination document as incomplete; export again to a fresh document."
                } else {
                    problem = if (task.signal.isCanceled) "Import stopped." else "The checkpoint could not be verified and selected. Check the password, file and matching authenticated edition."
                    message = "The retained selection is shown in this panel."
                }
            } finally {
                secret.fill('\u0000')
                // An import may commit just before cancellation. Read the
                // actual retained selection rather than claiming rollback.
                try {
                    val current = withContext(NonCancellable + Dispatchers.IO) { NexusPortableLearning.selected(c, profile) }
                    if (active === task) { selected = current; selectionKnown = true }
                } catch (_: Exception) { if (active === task) selectionKnown = false }
                if (active === task) {
                    if (task.signal.isCanceled && problem.isBlank()) {
                        problem = if (action.exporting) "Export stopped." else "Import stopped."
                        message = if (action.exporting) "Treat the destination document as incomplete; export again to a fresh document."
                            else "The retained selection is shown in this panel."
                    }
                    active = null
                }
            }
        }
        // Also wipes a launch cancelled before its coroutine body starts.
        work.invokeOnCompletion { secret.fill('\u0000') }
    }

    val exportPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
        val secret = pendingPassword.take()
        val action = pendingExport
        pendingExport = null
        selecting = false
        if (uri == null || secret == null || action == null) {
            secret?.fill('\u0000')
            if (secret != null) message = "Export cancelled before writing."
        } else transfer(action, uri, secret)
    }
    val importPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        val expected = selecting
        selecting = false
        if (expected && uri != null && active == null && !clearing) {
            password = ""; repeated = ""; problem = ""; importDocument = uri
            dialog = PortableLearningAction.IMPORT
        }
    }

    val idle = active == null && !selecting && !clearing && dialog == null
    TextButton(enabled = idle, onClick = { expanded = !expanded; if (expanded) refreshSelection() }) {
        Text("Portable learning checkpoints")
    }
    if (!expanded) return
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text("Save or restore an encrypted learning checkpoint for $profile. It includes signed teaching metadata, learned parameters and optimizer history. Signing private keys are excluded.")
        Text("Import requires the exact matching authenticated edition already available in Nexus. When its historical learning journal is unavailable, the next approved recovery job can use this checkpoint. An intact local journal remains preferred. Native recovery and successor qualification are still required.",
            style = MaterialTheme.typography.bodySmall)
        Text(if (!selectionKnown) "Checkpoint selection is unavailable." else if (selected == null) "No imported checkpoint selected." else "An imported checkpoint is selected for $profile.",
            style = MaterialTheme.typography.bodyMedium)
        Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = idle, onClick = {
                pendingPassword.clear(); password = ""; repeated = ""; problem = ""; message = ""
                dialog = PortableLearningAction.EXPORT
            }) { Text("Export checkpoint") }
            OutlinedButton(modifier = Modifier.fillMaxWidth(), enabled = idle, onClick = {
                pendingPassword.clear(); clearForm(); problem = ""; message = ""; selecting = true
                try { importPicker.launch(arrayOf("application/octet-stream")) }
                catch (_: Exception) { selecting = false; problem = "The document picker is unavailable." }
            }) { Text("Import checkpoint") }
        }
        if (selected != null || !selectionKnown) TextButton(enabled = idle, onClick = {
            ++selectionEpoch; clearing = true; problem = ""; message = ""
            scope.launch {
                try {
                    withContext(Dispatchers.IO) { NexusPortableLearning.clearSelection(c, profile) }
                    selected = withContext(Dispatchers.IO) { NexusPortableLearning.selected(c, profile) }
                    selectionKnown = true
                    message = "Imported checkpoint selection cleared."
                } catch (cancel: CancellationException) { throw cancel }
                catch (_: Exception) { selectionKnown = false; problem = "The checkpoint selection could not be cleared." }
                finally { clearing = false }
            }
        }) { Text("Clear imported selection") }
        if (active != null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick = { active?.cancel(); message = "Stopping checkpoint transfer…" }) { Text("Stop transfer") }
        }
        if (selecting) Text("Choose a checkpoint document in the file picker.", style = MaterialTheme.typography.bodySmall)
        if (clearing) Text("Clearing checkpoint selection…", style = MaterialTheme.typography.bodySmall)
        if (message.isNotBlank()) Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        if (problem.isNotBlank()) Text(problem, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
    }

    val action = dialog
    if (action != null) {
        val exporting = action.exporting
        val valid = (exporting || importMiB.isBlank() || NexusCreatorSpans.fromMiB(importMiB)!=null) && password.length in 12..1024 && (!exporting || password == repeated)
        AlertDialog(onDismissRequest = { clearForm(); pendingPassword.clear() },
            title = { Text(if (exporting) "Encrypt learning checkpoint" else "Open encrypted checkpoint") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(if (exporting) "Choose a password for this export, then choose its destination." else "Enter the checkpoint password to verify it against the matching edition.")
                    if (exporting) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        Checkbox(checked=action == PortableLearningAction.EXPORT_PREDECESSOR,
                            onCheckedChange={dialog=if(it)PortableLearningAction.EXPORT_PREDECESSOR else PortableLearningAction.EXPORT})
                        Text("Save the accepted rollback checkpoint instead. The active edition stays unchanged.")
                    }
                    if (!exporting) OutlinedTextField(value=importMiB,onValueChange={importMiB=it.take(10)},
                        label={Text("Optional checkpoint size limit (MiB)")},singleLine=true,
                        supportingText={Text("Leave blank to use available phone storage. Nexus keeps the storage reserve and reuses verified spans.")})
                    OutlinedTextField(value = password, onValueChange = { if (it.length <= 1024) password = it },
                        label = { Text("Password") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password,
                            imeAction = if (exporting) ImeAction.Next else ImeAction.Done),
                        supportingText = { Text("12–1024 characters. The password is not saved.") })
                    if (exporting) OutlinedTextField(value = repeated, onValueChange = { if (it.length <= 1024) repeated = it },
                        label = { Text("Repeat password") }, singleLine = true, modifier = Modifier.fillMaxWidth(),
                        visualTransformation = PasswordVisualTransformation(),
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                        isError = repeated.isNotEmpty() && password != repeated)
                }
            },
            confirmButton = {
                TextButton(enabled = valid, onClick = {
                    val secret = password.toCharArray()
                    val source = importDocument
                    clearForm()
                    if (exporting) {
                        pendingPassword.replace(secret); pendingExport=action; selecting = true
                        val label=if(action==PortableLearningAction.EXPORT_PREDECESSOR)"predecessor" else "learning"
                        try { exportPicker.launch("Asterion-$profile-$label.checkpoint") }
                        catch (_: Exception) { selecting = false; pendingExport=null; pendingPassword.clear(); problem = "The document picker is unavailable." }
                    } else if (source != null) transfer(PortableLearningAction.IMPORT, source, secret, NexusCreatorSpans.fromMiB(importMiB))
                    else { secret.fill('\u0000'); problem = "Choose the checkpoint document again." }
                }) { Text(if (exporting) "Choose destination" else "Verify and select") }
            },
            dismissButton = { TextButton(onClick = { clearForm(); pendingPassword.clear() }) { Text("Cancel") } })
    }
}
