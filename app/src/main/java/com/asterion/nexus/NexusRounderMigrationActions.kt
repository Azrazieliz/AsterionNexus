package com.asterion.nexus

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
internal fun NexusRounderMigrationDialog(onClose: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val migration = remember { NexusRounderMigration(ctx) }
    val activity = remember(ctx) {
        generateSequence(ctx) { (it as? android.content.ContextWrapper)?.baseContext }
            .take(16).filterIsInstance<android.app.Activity>().firstOrNull()
    }
    var stagedSha by rememberSaveable { mutableStateOf<String?>(null) }
    var selectedSha by rememberSaveable { mutableStateOf<String?>(null) }
    var directoryEdge by rememberSaveable { mutableStateOf("") }
    var bookmarkEdge by rememberSaveable { mutableStateOf("") }
    var filter by rememberSaveable { mutableStateOf("") }
    var text by rememberSaveable { mutableStateOf("") }
    var recent by rememberSaveable { mutableStateOf(false) }

    var staged by remember { mutableStateOf<NexusRounderMigration.Staged?>(null) }
    var directory by remember { mutableStateOf<NexusRounderMigration.Window<NexusRounderMigration.Receipt>?>(null) }
    var snapshot by remember { mutableStateOf<NexusRounderMigration.Snapshot?>(null) }
    var selected by remember { mutableStateOf<NexusRounderMigration.Bookmark?>(null) }
    var bind by remember { mutableStateOf<NexusBookChoice?>(null) }
    var revoke by remember { mutableStateOf(false) }
    var refresh by remember { mutableIntStateOf(0) }
    var busy by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var status by remember { mutableStateOf("") }

    fun navigate(sha: String?) {
        selectedSha = sha; bookmarkEdge = ""; filter = ""; text = ""; recent = false
        snapshot = null; directory = null; status = ""; revoke = false; loading = true
        refresh++
    }

    LaunchedEffect(selectedSha, stagedSha, directoryEdge, bookmarkEdge, filter, refresh) {
        val retained = selectedSha
        val draft = stagedSha
        val boundary = if (retained == null) directoryEdge else bookmarkEdge
        val query = filter
        loading = true
        directory = null; snapshot = null; staged = null
        try {
            when {
                draft != null -> staged = withContext(Dispatchers.IO) { migration.staged(draft) }
                retained != null -> snapshot = withContext(Dispatchers.IO) { migration.snapshot(retained, boundary, query) }
                else -> directory = withContext(Dispatchers.IO) { migration.receipts(boundary) }
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { status = "Couldn’t read this snapshot. Other imports and your Library are unchanged." }
        finally { loading = false }
    }

    fun run(failure: String, action: suspend () -> Unit) {
        if (busy) return
        busy = true; status = ""
        scope.launch {
            try { action() }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { status = failure; refresh++ }
            finally { busy = false }
        }
    }

    val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri: Uri? ->
        if (uri != null) run("Choose a valid Rounder reader export of up to 4 MiB. Nothing was applied.") {
            val checked = withContext(Dispatchers.IO) { migration.stage(uri) }
            stagedSha = checked.sha
        }
    }

    val bookmark = selected
    if (bookmark != null) {
        val book = bind
        if (book == null) {
            NexusBookPicker("EPUB", if (bookmark.boundSha == null) bookmark.name.substringAfterLast('/').substringBeforeLast('.') else "",
                onClose = { selected = null }, requiredSha = bookmark.boundSha) { bind = it }
        } else {
            AlertDialog(onDismissRequest = { if (!busy) bind = null },
                title = { Text(if (bookmark.boundSha == null) "Link this bookmark?" else "Use this copy for reopening?") },
                text = {
                    LazyColumn(Modifier.heightIn(max = 340.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        item { Text(bookmark.name + " · imported chapter " + (bookmark.chapter + 1)) }
                        item { Text(book.title, style = MaterialTheme.typography.titleMedium) }
                        item { Text((book.remote?.let { "TeraBox · " + it.path } ?: "On device") + "\nSHA-256 " + book.sha) }
                        item { Text(if (bookmark.boundSha == null) "An existing Nexus bookmark cannot be overwritten."
                            else "Only the location changes. The edition must be identical. Your current reading position stays intact.") }
                        if (busy) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
                    }
                },
                confirmButton = { TextButton(enabled = !busy, onClick = {
                    run("Couldn’t link this exact edition. Check the selected EPUB, chapter and existing bookmark.") {
                        try {
                            withContext(Dispatchers.IO) { migration.bind(bookmark, book) }
                            status = "Linked to the verified edition."
                            refresh++
                        } finally { bind = null; selected = null }
                    }
                }) { Text(if (bookmark.boundSha == null) "Verify & link" else "Verify & use copy") } },
                dismissButton = { TextButton(enabled = !busy, onClick = { bind = null }) { Text("Back") } })
        }
        return
    }

    val focus = snapshot
    val preview = staged
    val retained = selectedSha
    val canAct = !busy && !loading

    fun back() {
        when {
            revoke -> revoke = false
            stagedSha != null -> { stagedSha = null; status = "" }
            retained != null -> navigate(null)
            else -> onClose()
        }
    }

    if (revoke && focus != null) {
        AlertDialog(onDismissRequest = { if (!busy) revoke = false }, title = { Text("Revoke this import?") },
            text = { Text(focus.retained.sha.take(12) + " · " + focus.retained.bookmarks +
                " unlinked bookmarks. Only the applied receipt is removed. The export and your books stay intact.") },
            confirmButton = { TextButton(enabled = !busy, onClick = {
                run("Revocation refused. Check whether a bookmark has been linked.") {
                    try {
                        withContext(Dispatchers.IO) { migration.rollback(focus.retained.sha) }
                        directoryEdge = ""; navigate(null); status = "Unlinked import revoked."
                    } finally { revoke = false }
                }
            }) { Text("Revoke import") } },
            dismissButton = { TextButton(enabled = !busy, onClick = { revoke = false }) { Text("Keep") } })
        return
    }

    AlertDialog(onDismissRequest = { if (!busy) back() },
        title = { Text(when {
            stagedSha != null -> "Review reader export"
            retained != null -> "Reading positions"
            else -> "Rounder imports"
        }) },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                if (status.isNotBlank()) Text(status)
                if (!canAct) LinearProgressIndicator(Modifier.fillMaxWidth())
                key(directoryEdge, retained, bookmarkEdge, filter) {
                    LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        when {
                            preview != null -> {
                                item { Text(preview.records.toString() + " records · " + preview.bookmarks + " bookmarks · " + preview.recent + " recent items") }
                                item { Text("SHA-256 " + preview.sha, style = MaterialTheme.typography.bodySmall) }
                                item { Text("Keep this export privately. Appearance settings stay in the snapshot. No book, account or permission is connected until you choose an exact Library copy.") }
                                item {
                                    Button(enabled = canAct, onClick = {
                                        run("Couldn’t apply this exact export. Check the snapshot before trying again.") {
                                            val applied = withContext(Dispatchers.IO) { migration.apply(preview) }
                                            stagedSha = null; directoryEdge = ""; navigate(applied.sha)
                                            status = "Export retained. Choose a bookmark to match its book."
                                        }
                                    }) { Text("Apply import") }
                                }
                            }
                            focus != null -> {
                                item { Text(focus.retained.bookmarks.toString() + " bookmarks · " + focus.retained.sha.take(12)) }
                                if (focus.recent.isNotEmpty()) item {
                                    TextButton(onClick = { recent = !recent }) {
                                        Text(if (recent) "Hide recent titles" else "Show recent titles (" + focus.recent.size + ")")
                                    }
                                }
                                if (recent) items(focus.recent) { title -> Text(title) }
                                item {
                                    OutlinedTextField(text, { text = it.take(180) }, singleLine = true, enabled = canAct,
                                        label = { Text("Find a bookmark") }, modifier = Modifier.fillMaxWidth())
                                    Row {
                                        TextButton(enabled = canAct, onClick = { filter = text; bookmarkEdge = "" }) { Text("Find") }
                                        TextButton(enabled = canAct, onClick = { filter = ""; text = ""; bookmarkEdge = "" }) { Text("Show all") }
                                    }
                                }
                                if (filter != text) item { Text("Choose Find to apply this title.") }
                                else {
                                    if (focus.bookmarks.rows.isEmpty()) item { Text("No bookmarks on this page.") }
                                    items(focus.bookmarks.rows, key = { it.key }) { row ->
                                        HorizontalDivider()
                                        Text(row.name, style = MaterialTheme.typography.titleSmall)
                                        Text("Imported chapter " + (row.chapter + 1) + " · " + (row.fraction * 100).toInt() + "%")
                                        row.boundSha?.let { Text("Linked edition · " + it.take(12), style = MaterialTheme.typography.bodySmall) }
                                        if (row.selection != null && activity != null) {
                                            TextButton(enabled = canAct, onClick = {
                                                run("This copy changed or is unavailable. Reconnect its account or choose an identical copy.") {
                                                    val item = withContext(Dispatchers.IO) { migration.reopen(row) }
                                                    if (!activity.isFinishing && !activity.isDestroyed)
                                                        NexusFileOpen.open(activity, NexusLibraryProvider.uriForItem(ctx, item), item.mime, item.displayName)
                                                }
                                            }) { Text("Read linked book") }
                                        }
                                        TextButton(enabled = canAct, onClick = { selected = row }) {
                                            Text(if (row.boundSha == null) "Match Library book" else if (row.selection == null)
                                                "Choose linked edition" else "Change location")
                                        }
                                    }
                                    item { PageActions(focus.bookmarks, canAct) { bookmarkEdge = it } }
                                }
                                if (!focus.bound) item {
                                    TextButton(enabled = canAct, onClick = { revoke = true }) { Text("Revoke unlinked import") }
                                }
                            }
                            retained == null && stagedSha == null -> {
                                item { Text("Import Rounder reader bookmarks. A filename is a hint, never proof of an edition.") }
                                item { Button(enabled = canAct, onClick = {
                                    picker.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
                                }) { Text("Select reader export") } }
                                directory?.let { page ->
                                    if (page.rows.isEmpty()) item { Text("No snapshots on this page.") }
                                    items(page.rows, key = { it.sha }) { row ->
                                        TextButton(enabled = canAct && row.records != null, onClick = { navigate(row.sha) }) {
                                            Column(Modifier.fillMaxWidth()) {
                                                Text(DateFormat.getDateTimeInstance().format(Date(row.accepted)))
                                                Text(if (row.records == null) "Receipt unavailable · " + row.sha.take(12)
                                                    else row.bookmarks.toString() + " bookmarks · " + row.recent + " recent · " + row.sha.take(12),
                                                    style = MaterialTheme.typography.bodySmall)
                                            }
                                        }
                                    }
                                    item { PageActions(page, canAct) { directoryEdge = it } }
                                }
                            }
                        }
                    }
                }
            }
        },
        confirmButton = { TextButton(enabled = !busy, onClick = ::back) {
            Text(if (stagedSha != null || retained != null) "Back" else "Close")
        } },
        dismissButton = { TextButton(enabled = canAct, onClick = { refresh++ }) { Text("Refresh") } })
}

@Composable
private fun PageActions(page: NexusRounderMigration.Window<*>, enabled: Boolean, move: (String) -> Unit) {
    if (page.previous != null || page.next != null) Row {
        TextButton(enabled = enabled && page.previous != null, onClick = { page.previous?.let(move) }) { Text("Previous") }
        TextButton(enabled = enabled && page.next != null, onClick = { page.next?.let(move) }) { Text("Next") }
    }
}
