package com.asterion.nexus

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Only an explicit tap here can import. No URI, receipt, navigation argument or
 * saved instance state is an import grant. Inspecting a role never starts it. */
class NexusExecutablePackActivity : ComponentActivity() {
    private var running: CancellationSignal? = null

    private data class Shelf(
        val saved: List<NexusExecutablePack.Edition>,
        val damaged: Int,
        val bundled: NexusExecutablePack.Grant? = null,
        val bundleProblem: String? = null
    )

    // Only the APK's separately pinned public grant is read for the preview.
    // No receiver package is opened or published by visiting this screen.
    private fun readShelf(app: Context, signal: CancellationSignal): Shelf {
        signal.throwIfCanceled()
        var unavailable = 0
        val editions = NexusExecutablePack.installed(app) { unavailable++ }
        val shelf = Shelf(editions, unavailable)
        signal.throwIfCanceled()
        return try {
            if (!NexusExecutablePack.hasBundle()) shelf
            else shelf.copy(bundled = NexusExecutablePack.readBundledGrant(app, signal))
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            signal.throwIfCanceled()
            // Never substitute a hand-picked grant for a damaged APK grant.
            shelf.copy(bundleProblem = NexusExecutablePack.problem(e))
        }
    }

    private class LocalDocument : ActivityResultContracts.OpenDocument() {
        override fun createIntent(context: Context, input: Array<String>): Intent =
            super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { NexusSkin { Packs() } }
    }

    override fun onStop() {
        running?.cancel()
        super.onStop()
    }

    override fun onDestroy() {
        running?.cancel()
        super.onDestroy()
    }

    private fun size(bytes: Long) = Formatter.formatFileSize(this, bytes)

    @Composable private fun Packs() {
        val scope = rememberCoroutineScope()
        val app = applicationContext
        val colors = MaterialTheme.colorScheme
        val type = MaterialTheme.typography
        val list = rememberLazyListState()
        var shelf by remember { mutableStateOf<Shelf?>(null) }
        val saved = shelf?.saved
        val damaged = shelf?.damaged ?: 0
        val bundled = shelf?.bundled
        val bundleProblem = shelf?.bundleProblem
        val hasShelf = !saved.isNullOrEmpty() || bundled != null
        var active by remember { mutableStateOf<NexusExecutablePack.Edition?>(null) }
        var importing by remember { mutableStateOf(false) }
        var pack by remember { mutableStateOf<Uri?>(null) }
        var reviewed by remember { mutableStateOf<Pair<Uri, NexusExecutablePack.Grant>?>(null) }
        var busy by remember { mutableStateOf("") }
        var error by remember { mutableStateOf("") }
        var stopped by remember { mutableStateOf(false) }
        val idle = busy.isEmpty()
        val current = active
        val chosen = reviewed
        val source = pack

        fun clearInputs() {
            pack = null
            reviewed = null
            error = ""
            stopped = false
        }

        fun <T> work(label: String, read: (CancellationSignal, (String) -> Unit) -> T, done: (T) -> Unit) {
            if (running != null) return
            val signal = CancellationSignal()
            running = signal
            busy = label
            error = ""
            stopped = false
            scope.launch {
                try {
                    val result = withContext(Dispatchers.IO) {
                        read(signal) { message ->
                            runOnUiThread {
                                if (running === signal && !signal.isCanceled && !isDestroyed) busy = message.ifBlank { label }
                            }
                        }
                    }
                    signal.throwIfCanceled()
                    done(result)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: LinkageError) {
                    error = NexusExecutablePack.problem(e)
                } catch (e: Exception) {
                    if (signal.isCanceled) stopped = true
                    else error = NexusExecutablePack.problem(e)
                } finally {
                    if (running === signal) {
                        running = null
                        busy = ""
                    }
                }
            }
        }

        fun load() {
            clearInputs()
            active = null
            importing = false
            shelf = null
            work("Reading saved packs", { signal, _ -> readShelf(app, signal) }) { snapshot ->
                shelf = snapshot
                importing = snapshot.saved.isEmpty() && snapshot.bundled == null
            }
        }

        fun back() {
            when {
                running != null -> running?.cancel()
                active != null || (importing && hasShelf) -> load()
                else -> finish()
            }
        }

        BackHandler { back() }
        LaunchedEffect(Unit) { load() }
        LaunchedEffect(importing, current?.id, error, stopped) { list.scrollToItem(0) }

        val pickGrant = rememberLauncherForActivityResult(LocalDocument()) { uri ->
            if (uri != null && running == null && importing) {
                reviewed = null
                work("Checking the owner’s grant", { signal, _ ->
                    NexusExecutablePack.readGrant(app, uri, signal)
                }) { reviewed = uri to it }
            }
        }
        val pickPack = rememberLauncherForActivityResult(LocalDocument()) { uri ->
            if (uri != null && running == null && importing) {
                stopped = false
                error = ""
                pack = uri.takeIf { it.scheme == "content" }
                if (pack == null) error = "Choose a local document from Files."
            }
        }

        fun install() {
            val (grantUri, grant) = reviewed ?: return
            val uri = pack ?: return
            if (!importing || uri == grantUri) return
            work("Checking the pack against your grant", { signal, progress ->
                NexusExecutablePack.install(app, uri, grantUri, grant, signal, progress)
            }) { edition ->
                clearInputs()
                active = edition
                importing = false
            }
        }

        fun installBundled(grant: NexusExecutablePack.Grant) {
            if (running != null || importing || active != null || shelf?.bundled !== grant) return
            work("Checking the bundled Executables", { signal, progress ->
                NexusExecutablePack.installBundled(app, grant, signal, progress)
            }) { edition ->
                clearInputs()
                active = edition
            }
        }

        fun check(id: String) {
            work("Reopening all nine signed files", { signal, progress ->
                NexusExecutablePack.verify(app, id, signal, progress)
            }) { active = it }
        }

        Box(Modifier.fillMaxSize().safeDrawingPadding(), contentAlignment = Alignment.TopCenter) {
            Column(Modifier.widthIn(max = 640.dp).fillMaxSize()) {
                Row(Modifier.fillMaxWidth().padding(start = 18.dp, end = 8.dp, top = 8.dp, bottom = 8.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("ASTERION   /   OFFLINE", style = type.labelSmall, color = colors.primary)
                        Text("Executable packs", style = type.headlineSmall)
                    }
                    TextButton(onClick = { back() }) {
                        Text(when {
                            !idle -> "Stop"
                            current != null || importing && hasShelf -> "Packs"
                            else -> "Close"
                        })
                    }
                }
                if (!idle) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text(busy, Modifier.padding(16.dp).semantics { liveRegion = LiveRegionMode.Polite }, style = type.bodyMedium)
                }
                LazyColumn(Modifier.weight(1f).fillMaxWidth(), state = list,
                    contentPadding = PaddingValues(start = 16.dp, end = 16.dp, bottom = 28.dp),
                    verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    if (stopped || error.isNotEmpty()) item {
                        Surface(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite },
                            shape = MaterialTheme.shapes.large, color = if (stopped) colors.surfaceContainer else colors.errorContainer) {
                            Column(Modifier.padding(16.dp)) {
                                Text(if (stopped) "Stopped. Check saved packs before retrying." else error, style = type.bodyMedium)
                                TextButton(enabled = idle, onClick = { load() }) { Text("Refresh saved packs") }
                            }
                        }
                    }
                    if (bundleProblem != null && current == null) item {
                        Text("Bundled pack unavailable. $bundleProblem You can still import a separate pack from Files.",
                            style = type.bodyMedium, color = colors.error)
                    }
                    if (damaged > 0 && current == null) item {
                        Text("Unavailable packs: " + damaged + ". Their saved bytes have been kept. Check the original handoff before retrying.",
                            style = type.bodyMedium, color = colors.error)
                    }
                    when {
                        current != null -> {
                            item {
                                PackIdentity(current, true)
                                Text("Inspect any signed file. Running an operation needs separate permission and may require additional Knowledge or other files.",
                                    Modifier.padding(top = 12.dp), style = type.bodyMedium, color = colors.onSurfaceVariant)
                            }
                            items(current.files, key = { it.profile }) { entry ->
                                Role(entry, idle) {
                                    work("Opening " + entry.profile, { signal, _ ->
                                        signal.throwIfCanceled()
                                        NexusExecutablePack.opening(app, current.id, entry.profile)
                                    }) { startActivity(it) }
                                }
                            }
                        }
                        importing -> {
                            item {
                                Text("Bring all nine roles onto this phone", style = type.titleLarge)
                                Text("Select one pack and the owner’s separate public grant. The seven Knowledge files and existing editions stay untouched.",
                                    Modifier.padding(top = 6.dp), style = type.bodyMedium, color = colors.onSurfaceVariant)
                            }
                            item {
                                Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = colors.surfaceContainer) {
                                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text("01   /   OWNER GRANT", style = type.labelSmall, color = colors.primary)
                                        Text("Use the separate grant with public keys, limits and the signed K06 Motion check for File Creator. Never choose a private signing key.",
                                            style = type.bodyMedium)
                                        OutlinedButton(enabled = idle, onClick = { pickGrant.launch(arrayOf("*/*")) },
                                            modifier = Modifier.fillMaxWidth()) {
                                            Text(if (chosen == null) "Choose receiver grant" else "Replace receiver grant")
                                        }
                                        if (chosen != null) GrantPins(chosen.second)
                                    }
                                }
                            }
                            item {
                                Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = colors.surfaceContainer) {
                                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text("02   /   COMPANION PACK", style = type.labelSmall, color = colors.primary)
                                        Text(if (source == null) "Select the local pack once, not nine individual files."
                                            else "Pack selected. Nexus will check its bytes and every signed edition before saving the set.",
                                            style = type.bodyMedium)
                                        OutlinedButton(enabled = idle, onClick = { pickPack.launch(arrayOf("*/*")) },
                                            modifier = Modifier.fillMaxWidth()) {
                                            Text(if (source == null) "Choose pack" else "Replace selected pack")
                                        }
                                        if (source != null && source == chosen?.first) {
                                            Text("The grant and the pack must be different documents.", color = colors.error)
                                        }
                                    }
                                }
                            }
                            item {
                                Button(enabled = idle && source != null && chosen != null && source != chosen.first,
                                    onClick = { install() }, modifier = Modifier.fillMaxWidth()) { Text("Import all 9 Executables") }
                                Text("Private storage only. Import does not run or train any file.",
                                    Modifier.padding(top = 6.dp), style = type.bodySmall, color = colors.onSurfaceVariant)
                            }
                        }
                        saved != null -> {
                            if (bundled != null && saved.none { it.id == bundled.packSha256 }) item {
                                Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = colors.surfaceContainer) {
                                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                        Text("INCLUDED WITH NEXUS", style = type.labelSmall, color = colors.primary)
                                        Text("Nine Executables", style = type.titleLarge)
                                        Text("Nexus verifies the nine signatures and File Creator’s Motion evidence before saving a private copy. Installation does not run or train the files.",
                                            style = type.bodyMedium)
                                        GrantPins(bundled)
                                        Button(enabled = idle, onClick = { installBundled(bundled) },
                                            modifier = Modifier.fillMaxWidth()) { Text("Install bundled Executables") }
                                    }
                                }
                            }
                            item {
                                OutlinedButton(enabled = idle, onClick = { clearInputs(); importing = true },
                                    modifier = Modifier.fillMaxWidth()) { Text("Import a separate pack from Files") }
                                if (saved.isNotEmpty()) Text("Saved on this phone", Modifier.padding(top = 16.dp), style = type.titleLarge)
                            }
                            items(saved, key = { it.id }) { edition ->
                                PackIdentity(edition, false) {
                                    if (edition.id == bundled?.packSha256) {
                                        Text("Same pack ID as this build. Verify the saved files before opening.",
                                            style = type.bodySmall, color = colors.onSurfaceVariant)
                                    }
                                    Button(enabled = idle, onClick = { check(edition.id) },
                                        modifier = Modifier.fillMaxWidth()) { Text("Verify and open") }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    @Composable private fun GrantPins(grant: NexusExecutablePack.Grant) {
        val owner = grant.opening
        Text(owner.trust.getJSONObject("trustedKeys").length().toString() + " owner namespaces · " +
            size(owner.maximumStoreBytes) + " maximum", style = MaterialTheme.typography.labelLarge)
        Pin("Expected pack SHA-256", grant.packSha256)
        Text("Compare the fingerprint and public keys with the owner’s independent handoff.",
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        var details by remember(grant.grantSha256) { mutableStateOf(false) }
        TextButton(onClick = { details = !details }) { Text(if (details) "Hide fingerprints" else "Check grant, manifest and keys") }
        if (details) {
            Pin("Grant SHA-256", grant.grantSha256)
            Pin("Manifest SHA-256", grant.manifestSha256)
            val keys = owner.trust.getJSONObject("trustedKeys")
            val revoked = owner.trust.optJSONArray("revokedKeys")
            val epochs = owner.trust.optJSONObject("minimumEpochs")
            val namespaces = remember(grant.grantSha256) { keys.keys().asSequence().sorted().toList() }
            val revokedKeys = remember(grant.grantSha256) {
                revoked?.let { array -> (0 until array.length()).map { array.getString(it).lowercase() }.toSet() }.orEmpty()
            }
            var keyList by remember { mutableStateOf(false) }
            TextButton(onClick = { keyList = true }) { Text("Review public signing keys") }
            if (keyList) AlertDialog(
                onDismissRequest = { keyList = false },
                title = { Text("Public signing keys") },
                text = {
                    LazyColumn(Modifier.heightIn(max = 400.dp), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        items(namespaces) { namespace ->
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Pin("Owner namespace", namespace)
                                if (epochs?.has(namespace) == true) Text("Minimum epoch: " + epochs.getLong(namespace))
                                val entries = keys.getJSONArray(namespace)
                                for (i in 0 until entries.length()) {
                                    val key = entries.getString(i)
                                    Pin(if (key.lowercase() in revokedKeys) "Ed25519 · revoked" else "Ed25519", key)
                                }
                            }
                        }
                    }
                },
                confirmButton = { TextButton(onClick = { keyList = false }) { Text("Close") } }
            )
        }
    }

    @Composable private fun PackIdentity(edition: NexusExecutablePack.Edition, reopened: Boolean,
                                         action: @Composable () -> Unit = {}) {
        val t = MaterialTheme.typography
        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainer) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(if (reopened) "Signed files verified" else "Saved pack", style = t.titleMedium)
                Text(edition.files.size.toString() + " Executables · " + size(edition.files.sumOf { it.bytes }),
                    style = t.bodyMedium)
                Pin("Pack SHA-256", edition.id)
                if (reopened) Pin("Manifest SHA-256", edition.manifestSha256)
                action()
            }
        }
    }

    @Composable private fun Role(entry: NexusExecutablePack.Entry, enabled: Boolean, open: () -> Unit) {
        val type = MaterialTheme.typography
        val colors = MaterialTheme.colorScheme
        val name = NexusInitialBaselines.profiles.getValue(entry.profile)
        var details by remember(entry.sha256) { mutableStateOf(false) }
        Surface(Modifier.fillMaxWidth(), shape = MaterialTheme.shapes.large, color = colors.surfaceContainer) {
            Column {
                Row(Modifier.fillMaxWidth().clickable(enabled = enabled, onClickLabel = "Open " + name, onClick = open)
                    .padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text(entry.profile, fontFamily = FontFamily.Monospace, style = type.labelMedium, color = colors.primary)
                        Text(name, style = type.titleMedium)
                        Text(size(entry.bytes) + " · " + entry.operations.size + " operations", style = type.bodySmall,
                            color = colors.onSurfaceVariant)
                    }
                    Text("Open", style = type.labelLarge, color = colors.primary)
                }
                TextButton(enabled = enabled, onClick = { details = !details }) {
                    Text(if (details) "Hide identity" else "Revision " + entry.revision.take(12) + " · Show identity")
                }
                if (details) Column(Modifier.padding(start = 16.dp, end = 16.dp, bottom = 16.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Pin("Owner", entry.namespace)
                    Pin("Revision", entry.revision)
                    Pin("File SHA-256", entry.sha256)
                }
            }
        }
    }

    @Composable private fun Pin(label: String, value: String) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        SelectionContainer {
            Text(value, fontFamily = FontFamily.Monospace, style = MaterialTheme.typography.bodySmall)
        }
    }
}
