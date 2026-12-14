package com.azrael.galleryflow

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.CancellationSignal
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.asterion.nexus.NexusSkin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** Both Kyora entries use this review. Opening this activity, returning from a
 * cancelled picker or restoring the process is never a fresh write request. */
class GalleryCatalogExportActivity : ComponentActivity() {
    companion object {
        fun open(activity: Activity, json: Boolean) {
            activity.startActivity(Intent(activity, GalleryCatalogExportActivity::class.java)
                .putExtra("catalog", if (json) CatalogFormat.JSON.name else CatalogFormat.CSV.name))
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val format = CatalogFormat.entries.find { it.name == intent.getStringExtra("catalog") }
        if (format == null) { finish(); return }
        setContent { NexusSkin { CatalogReview(format) { finish() } } }
    }
}

@Composable
private fun CatalogReview(format: CatalogFormat, close: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val manager = remember(format) { ExportManager(app, format) }
    val scope = rememberCoroutineScope()
    var pending by rememberSaveable { mutableStateOf<String?>(null) }
    var current by remember { mutableStateOf<ExportManager.Snapshot?>(null) }
    var confirming by remember { mutableStateOf<ExportManager.Snapshot?>(null) }
    var operation by remember { mutableStateOf<CancellationSignal?>(null) }
    var phase by remember { mutableStateOf("") }
    var message by remember { mutableStateOf("") }
    var ready by remember { mutableStateOf(false) }
    var revision by remember { mutableIntStateOf(0) }
    DisposableEffect(manager) { onDispose { operation?.cancel() } }

    LaunchedEffect(manager, revision) {
        if (operation != null) return@LaunchedEffect
        try {
            val ticket = withContext(Dispatchers.IO) { manager.snapshot() }
            if (operation == null) { current = ticket; ready = true }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { message = "The private snapshot is busy or unavailable. Refresh to check again." }
    }

    fun perform(label: String, work: (CancellationSignal) -> Unit) {
        if (operation != null) return
        val signal = CancellationSignal()
        phase = label; message = ""; ready = false; operation = signal
        scope.launch {
            try { withContext(Dispatchers.IO) { work(signal) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                message = if (signal.isCanceled) "Stopped. Check the snapshot before resuming."
                    else "Couldn’t finish. Check free space and the local file you selected. An interrupted copy needs the same unchanged document."
            } finally { operation = null; revision++ }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()) { result ->
        val expected = pending
        pending = null
        val data = result.data
        val target = data?.data
        if (result.resultCode != Activity.RESULT_OK) {
            message = "No document selected. The private snapshot is still available."
        } else if (expected == null || data == null || target == null ||
            data.clipData?.let { it.itemCount != 1 || it.getItemAt(0).uri != target } == true) {
            message = "Select one local document from this review. No copy was started."
        } else {
            perform("Copying and reopening the local document") { manager.publish(expected, target, data.flags, it) }
        }
    }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing)
        .verticalScroll(rememberScrollState()).padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("KYORA    /    " + format.name, style = MaterialTheme.typography.labelLarge,
            color = MaterialTheme.colorScheme.primary)
        Text(if (format == CatalogFormat.JSON) "Gallery catalog" else "Media inventory",
            style = MaterialTheme.typography.headlineMedium)
        Text(if (format == CatalogFormat.JSON)
            "Includes registration names, eligible site addresses, albums, tags, media details, aliases and event times. Re-import reviews registrations only and saves them paused."
            else "One row per media item, including filenames, identifiers and checksums. Formula-like cells are escaped for spreadsheets.")
        Text("Private until you choose a local document. No originals, media links, device paths, event payloads or account sessions are copied. A saved file is readable outside Nexus.",
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.primary)
        val running = operation
        val ticket = current
        if (running != null) {
            LinearProgressIndicator(modifier = Modifier.fillMaxWidth())
            Text(phase)
            OutlinedButton(onClick = { running.cancel() }) { Text("Stop") }
        } else if (!ready) {
            if (message.isBlank()) CircularProgressIndicator()
            else OutlinedButton(onClick = { message = ""; revision++ }) { Text("Refresh") }
        } else {
            if (ticket != null) {
                Card(Modifier.fillMaxWidth()) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(when {
                            ticket.verified -> "Copy verified at export"
                            ticket.destination != null -> "Copy not verified"
                            else -> "Snapshot ready"
                        }, style = MaterialTheme.typography.titleLarge)
                        Text(ticket.rows.toString() + " rows · " + Formatter.formatFileSize(app, ticket.bytes))
                        Text("Snapshot · " + DateFormat.getDateTimeInstance().format(Date(ticket.created)))
                        SelectionContainer { Text("SHA-256\n" + ticket.sha256, style = MaterialTheme.typography.bodySmall) }
                    }
                }
            }
            if (ticket == null || ticket.verified) {
                Button(onClick = { perform("Reading the catalog into private storage") { manager.prepare(ticket, it) } }) {
                    Text(if (ticket == null) "Prepare snapshot" else "Prepare a fresh snapshot")
                }
            } else {
                val resume = ticket.destination != null
                val title = "Nexus-gallery-" + ticket.id.take(12) + "." + format.suffix
                Text(if (resume) "Select the same document. Nexus checks its existing bytes before appending anything. The suggested name was $title."
                    else "Choose a new empty file. Nexus will reopen the saved copy and check every byte.")
                Button(onClick = {
                    val request = Intent(if (resume) Intent.ACTION_OPEN_DOCUMENT else Intent.ACTION_CREATE_DOCUMENT)
                        .addCategory(Intent.CATEGORY_OPENABLE)
                        .putExtra(Intent.EXTRA_LOCAL_ONLY, true)
                        .apply {
                            type = if (resume) "*/*" else format.mime
                            if (!resume) putExtra(Intent.EXTRA_TITLE, title)
                            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                        }
                    pending = ticket.pickerKey()
                    try { picker.launch(request) }
                    catch (_: Exception) { pending = null; message = "A local document picker isn’t available." }
                }, enabled = pending == null) {
                    Text(if (resume) "Resume in the same file" else "Choose location and save")
                }
                OutlinedButton(onClick = { confirming = ticket }, enabled = pending == null) {
                    Text("Discard private snapshot")
                }
            }
        }
        TextButton(onClick = close) { Text(if (running == null) "Back" else "Stop and go back") }
    }
    confirming?.let { shown ->
        AlertDialog(onDismissRequest = { confirming = null }, title = { Text("Discard this snapshot?") },
            text = { Text("Your catalog and any file outside Nexus will stay untouched. An interrupted file can no longer be resumed from this snapshot.") },
            confirmButton = { TextButton(onClick = {
                confirming = null
                perform("Discarding the private snapshot") { manager.discard(shown) }
            }) { Text("Discard") } }, dismissButton = { TextButton(onClick = { confirming = null }) { Text("Keep") } })
    }
}
