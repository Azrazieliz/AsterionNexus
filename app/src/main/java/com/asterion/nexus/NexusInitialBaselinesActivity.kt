package com.asterion.nexus

import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import java.util.Locale
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject

/** Non-exported. Neither incoming Intents nor receipts ever activate compute.
 * Losing the activity drops all session grants, never the sealed first editions. */
class NexusInitialBaselinesActivity : ComponentActivity() {
    private val B = NexusInitialBaselines
    private val D = NexusBaselineDocuments
    private val M = NexusBaselineBenchmark
    private var running: CancellationSignal? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContent { NexusSkin { Editions() } }
    }
    override fun onStop() {
        running?.cancel()
        super.onStop()
    }
    override fun onDestroy() {
        running?.cancel()
        super.onDestroy()
    }
    private fun size(bytes: Long): String = when {
        bytes >= 1L.shl(30) -> String.format(Locale.ROOT, "%.2f GiB", bytes / 1073741824.0)
        bytes >= 1L.shl(20) -> String.format(Locale.ROOT, "%.1f MiB", bytes / 1048576.0)
        bytes >= 1024L -> String.format(Locale.ROOT, "%.1f KiB", bytes / 1024.0)
        else -> "$bytes B"
    }

    @Composable private fun Editions() {
        val scope = rememberCoroutineScope()
        val c = applicationContext
        val color = MaterialTheme.colorScheme
        val font = MaterialTheme.typography
        var receiving by remember { mutableStateOf(false) }
        var local by remember { mutableStateOf<Map<String, List<JSONObject>>?>(null) }
        val chosen = remember { mutableStateMapOf<String, JSONObject>() }
        var expanded by remember { mutableStateOf<String?>(null) }
        var grant by remember { mutableStateOf<Uri?>(null) }
        var handoff by remember { mutableStateOf<Uri?>(null) }
        var originals by remember { mutableStateOf<List<Uri>>(emptyList()) }
        var pin by remember { mutableStateOf("") }
        var plan by remember { mutableStateOf<NexusInitialBaselines.Plan?>(null) }
        var verified by remember { mutableStateOf<NexusInitialBaselines.Collection?>(null) }
        var trialUri by remember { mutableStateOf<Uri?>(null) }
        var trial by remember { mutableStateOf<NexusBaselineBenchmark.Trial?>(null) }
        var measured by remember { mutableStateOf<JSONObject?>(null) }
        var retained by remember { mutableStateOf<NexusBenchmarkArchive.Cases?>(null) }
        // Only deliberately selected counters are kept while the user
        // changes editions. No prior grants, case or raw result are reused.
        var reference by remember { mutableStateOf<NexusBenchmarkReadback?>(null) }
        var confirm by remember { mutableStateOf(false) }
        var pending by remember { mutableStateOf<String?>(null) }
        var busy by remember { mutableStateOf("") }
        var notice by remember { mutableStateOf("") }
        var failure by remember { mutableStateOf("") }
        val idle = busy.isEmpty()
        val checked = verified
        val approved = plan
        val current = trial
        val proof = measured?.getJSONObject("measurement")
        fun invalidate() {
            plan = null
            verified = null
            trialUri = null
            trial = null
            measured = null
            retained = null
            confirm = false
            pending = null
            failure = ""
            notice = ""
        }
        fun <T> work(label: String, task: (CancellationSignal) -> T, done: (T) -> Unit) {
            if (running != null) return
            val signal = CancellationSignal()
            running = signal
            failure = ""
            notice = ""
            busy = label
            scope.launch {
                try {
                    val result = withContext(Dispatchers.IO) { task(signal) }
                    signal.throwIfCanceled()
                    done(result)
                } catch (e: CancellationException) {
                    throw e
                } catch (_: LinkageError) {
                    failure = "The native runtime could not load. The preserved editions and results remain unchanged."
                } catch (e: Exception) {
                    failure = if (signal.isCanceled) "Stopped. Reopen with the same files to resume."
                        else e.message?.takeIf { it.isNotBlank() }?.replace(Regex("(/data/|content://)\\S+"), "[private]")
                            ?.take(220) ?: "Check the selected document, public keys and limits, then retry."
                } finally {
                    if (running === signal) { running = null; busy = "" }
                }
            }
        }
        fun browse(after: String?) {
            val cohort = verified ?: return
            work("Finding private measurements", { s -> NexusBenchmarkArchive.cases(c, cohort, after, s) }) {
                retained = it
                if (it.hashes.isEmpty()) notice = "No saved measurements in this selection."
            }
        }
        fun recover(hash: String) {
            val cohort = verified ?: return
            trial = null
            measured = null
            trialUri = null
            work("Checking the signature, frozen case and result", { s ->
                NexusBenchmarkArchive.recover(c, cohort, hash, s)
            }) { (selected, saved) ->
                trial = selected
                measured = saved
                retained = null
                notice = "Private result reopened. No operation was run."
            }
        }
        val all = arrayOf("*/*")
        val pickGrant = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) { invalidate(); grant = uri }
        }
        val pickManifest = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) { invalidate(); handoff = uri }
        }
        val pickPackages = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
            if (uris.isNotEmpty()) {
                invalidate()
                originals = if (uris.size <= 16) uris else {
                    failure = "Only select the sixteen originals in this handoff."
                    emptyList()
                }
            }
        }
        val pickCase = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            val editions = verified
            if (uri != null && editions != null) {
                trial = null
                trialUri = uri
                retained = null
                measured = null
                work("Checking frozen case", { signal ->
                    val selected = M.select(editions, D.parse(D.read(c, uri, signal, 1024L * 1024)))
                    selected to NexusBenchmarkArchive.reopen(c, editions, selected, signal)
                }) { (selected, old) ->
                    trial = selected
                    measured = old
                    if (old != null) notice = "Existing result reopened. No new work was run."
                }
            }
        }
        val save = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
            val content = pending
            pending = null
            if (uri != null && content != null) {
                val protected = listOfNotNull(grant, handoff, trialUri) + originals
                work("Writing and reopening export", { signal -> D.export(c, uri, protected, content, signal) }) {
                    notice = "Saved and verified against the exact exported bytes."
                }
            }
        }
        fun offer(name: String, value: String) {
            pending = value
            save.launch(name)
        }
        fun prepare() {
            val trust = grant ?: return
            val imported = receiving
            val external = handoff
            val digest = pin.trim()
            val selected = chosen.toMap()
            val files = originals
            invalidate()
            work("Binding the sixteen editions", { signal ->
                val doc = if (imported) D.parse(D.read(c, requireNotNull(external), signal, 64L * 1024))
                    else B.manifest(B.profiles.keys.map { selected.getValue(it) })
                val limits = D.parse(D.read(c, trust, signal))
                B.plan(doc, if (imported) digest else null, limits, if (imported) files else emptyList())
            }) { plan = it; expanded = null }
        }
        val roster = remember(approved) {
            approved?.let { B.rows(JSONObject(it.manifest)).associateBy { row -> row.getString("profile") } }.orEmpty()
        }
        val selectedCount = if (approved != null) roster.size else if (receiving) 0 else chosen.size
        val active = checked?.files?.associateBy { it.profile }.orEmpty()

        if (confirm && checked != null && current != null && proof == null) {
            AlertDialog(onDismissRequest = { confirm = false }, title = { Text("Measure this case once?") },
                text = {
                    Text(current.original.profile + " · " + current.operation.take(100) +
                        "\n\nRuns one read-only operation on the signed first edition. Preserves its inputs and raw result privately. " +
                        "No editing, learning, promotion or quality approval.")
                },
                confirmButton = { Button(onClick = {
                    confirm = false
                    work("Measuring " + current.original.profile, { signal -> M.measure(c, checked, current, signal) }) {
                        measured = it
                        retained = null
                        notice = "First measurement saved. Private input and result reopened."
                    }
                }) { Text("Run once") } },
                dismissButton = { TextButton(onClick = { confirm = false }) { Text("Cancel") } })
        }

        Surface(Modifier.fillMaxSize(), color = color.background) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
                Row(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Text("FILES   /   FIRST EDITIONS", style = font.labelSmall, color = color.primary)
                        Text(if (checked == null) "Preserve originals" else "First benchmark", style = font.headlineSmall)
                    }
                    TextButton(onClick = { finish() }) { Text("Close") }
                }
                if (!idle) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Row(Modifier.padding(horizontal = 18.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text(busy, Modifier.weight(1f), style = font.bodyMedium)
                        TextButton(onClick = { running?.cancel() }) { Text("Stop") }
                    }
                }
                if (failure.isNotEmpty() || notice.isNotEmpty()) {
                    Surface(color = if (failure.isEmpty()) color.secondaryContainer else color.errorContainer,
                        modifier = Modifier.fillMaxWidth().padding(horizontal = 14.dp), shape = MaterialTheme.shapes.medium) {
                        Text(failure.ifBlank { notice }, style = font.bodyMedium, modifier = Modifier.padding(14.dp))
                    }
                }
                LazyColumn(modifier = Modifier.weight(1f), contentPadding = PaddingValues(16.dp),
                    verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    item {
                        Surface(shape = MaterialTheme.shapes.extraLarge, color = color.primaryContainer, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(18.dp), verticalArrangement = Arrangement.spacedBy(9.dp)) {
                                Row(verticalAlignment = Alignment.CenterVertically) {
                                    Text(if (checked == null) "$selectedCount / 16" else "16 / 16", style = font.headlineMedium)
                                    Spacer(Modifier.width(14.dp))
                                    Text(if (checked != null) "Reopened and pinned" else if (approved != null) "Ready to verify" else "Selected",
                                        style = font.titleMedium)
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(3.dp)) {
                                    for (profile in B.profiles.keys) {
                                        val selected = profile in roster || (!receiving && profile in chosen.keys)
                                        Surface(Modifier.height(8.dp).weight(1f), shape = MaterialTheme.shapes.small,
                                            color = if (profile in active) color.primary else if (selected) color.tertiary
                                                else color.onPrimaryContainer.copy(alpha = 0.12f)) {}
                                    }
                                }
                                Text(when {
                                    checked != null -> "Seven knowledge files and nine executables. Only the signed originals are used."
                                    receiving -> "Match originals by their exact bytes. You can reuse verified private copies."
                                    else -> "Choose a local edition for each role. No package is run during verification."
                                }, style = font.bodyMedium)
                            }
                        }
                    }
                    reference?.let { before ->
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text("Reference · " + before.profile + " · " + before.revision.take(16), style = font.titleSmall)
                                Text("Counters only, until you close this screen. Verify another revision with the same owner, operation, inputs, seed and limits.",
                                    style = font.bodySmall)
                                TextButton(onClick = { reference = null }, enabled = idle) { Text("Clear comparison") }
                            }
                        }
                    }
                    if (checked == null) {
                        item {
                            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                                FilterChip(selected = !receiving, enabled = idle,
                                    onClick = { if (receiving) { invalidate(); receiving = false } },
                                    label = { Text("On device") })
                                FilterChip(selected = receiving, enabled = idle,
                                    onClick = { if (!receiving) { invalidate(); receiving = true } },
                                    label = { Text("Receive files") })
                            }
                        }
                        if (receiving) {
                            item {
                                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                                    OutlinedButton(onClick = { pickManifest.launch(all) }, enabled = idle, modifier = Modifier.fillMaxWidth()) {
                                        Text(if (handoff == null) "Choose Files manifest" else "Replace selected manifest")
                                    }
                                    OutlinedTextField(pin, onValueChange = { invalidate(); pin = it.trim().take(128) },
                                        enabled = idle, label = { Text("Independent SHA-256") }, modifier = Modifier.fillMaxWidth(),
                                        supportingText = { Text("Use the trusted handoff, not a digest from the selected file.") },
                                        maxLines = 3, textStyle = font.bodySmall.copy(fontFamily = FontFamily.Monospace))
                                    OutlinedButton(onClick = { pickPackages.launch(all) }, enabled = idle, modifier = Modifier.fillMaxWidth()) {
                                        Text(if (originals.isEmpty()) "Add original .asterion files" else "Replace " + originals.size + " selected files")
                                    }
                                    if (originals.isNotEmpty()) TextButton(onClick = { invalidate(); originals = emptyList() }, enabled = idle) {
                                        Text("Use retained copies only")
                                    }
                                }
                            }
                        } else {
                            item {
                                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text("Choose a complete edition", style = font.titleMedium)
                                    Text("The final File Creator receipt identifies its exact fifteen predecessors. Editions cannot be mixed.",
                                        style = font.bodySmall)
                                    OutlinedButton(onClick = {
                                        invalidate()
                                        chosen.clear()
                                        local = null
                                        work("Finding linked first editions", { signal ->
                                            val entries = NexusFirstFiles.entries(c).filter { !it.optBoolean("incomplete") }
                                            signal.throwIfCanceled()
                                            entries.groupBy { it.getString("profile") }
                                        }) { rows ->
                                            local = rows
                                            if (rows["E09"].isNullOrEmpty()) {
                                                notice = "No completed local chain yet. Return to First editions or receive a manifest."
                                            }
                                        }
                                    }, modifier = Modifier.fillMaxWidth(), enabled = idle) {
                                        Text(if (local == null) "Find local editions" else "Refresh local editions")
                                    }
                                }
                            }
                            val sources = local
                            if (sources != null) {
                                val creators = sources["E09"].orEmpty()
                                items(creators.size) { index ->
                                    val entry = creators[index]
                                    val selected = chosen["E09"]?.getString("revision") == entry.getString("revision")
                                    FilterChip(selected = selected, enabled = idle, onClick = {
                                        invalidate()
                                        chosen.clear()
                                        work("Checking predecessor chain", { signal ->
                                            signal.throwIfCanceled()
                                            B.chain(sources, entry)
                                        }) { records -> chosen.putAll(records) }
                                    }, label = { Text("E09 · " + entry.getString("revision").take(20), fontFamily = FontFamily.Monospace) })
                                }
                            }
                        }
                        item {
                            OutlinedButton(onClick = { pickGrant.launch(all) }, enabled = idle, modifier = Modifier.fillMaxWidth()) {
                                Text(if (grant == null) "Choose receiver trust and limits" else "Replace trust and limits")
                            }
                            Text("Separate owner public keys, resource limits and maximumStoreBytes. Never a signing key.",
                                style = font.bodySmall, color = color.onSurfaceVariant)
                        }
                        if (approved == null) item {
                            Button(onClick = { prepare() }, enabled = idle && grant != null &&
                                (if (receiving) handoff != null && NexusCorpusProtocol.sha.matches(pin) else chosen.size == 16),
                                modifier = Modifier.fillMaxWidth()) { Text("Review exact editions") }
                        } else item {
                            ElevatedCard(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                    Text("Receiver limits", style = font.titleMedium)
                                    Text("Stored set · " + size(approved.owner.maximumStoreBytes) +
                                        "\nPer file · " + size(approved.ceiling) +
                                        "\nNative memory · " + size(approved.owner.resources.getLong("memory_bytes")),
                                        style = font.bodyMedium)
                                    Text("Check the sixteen owners and revisions below. No execution or publication.",
                                        style = font.bodySmall)
                                    Button(onClick = {
                                        work("Opening signed originals", { signal ->
                                            B.verify(c, approved, signal) { progress ->
                                                runOnUiThread { if (running === signal) busy = progress }
                                            }
                                        }) { files ->
                                            verified = files
                                            expanded = null
                                            notice = "All sixteen signed originals reopened. No case has been run."
                                        }
                                    }, enabled = idle, modifier = Modifier.fillMaxWidth()) { Text("Verify and preserve all 16") }
                                }
                            }
                        }
                    } else {
                        item {
                            ElevatedCard(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text("Handoff SHA-256", style = font.titleMedium)
                                    SelectionContainer { Text(checked.plan.expected, fontFamily = FontFamily.Monospace, style = font.bodySmall) }
                                    Text("Share this digest separately. The manifest contains pins only. It grants no access.",
                                        style = font.bodySmall)
                                    OutlinedButton(onClick = { offer("initial-owned-baselines.json", checked.plan.manifest) },
                                        enabled = idle) { Text("Save Files manifest") }
                                }
                            }
                        }
                        item {
                            Column(verticalArrangement = Arrangement.spacedBy(7.dp)) {
                                Text("Measure one operation", style = font.titleLarge)
                                Text("Open any role below to save a case template. Supply its inputs, then select the completed JSON case.",
                                    style = font.bodyMedium)
                                OutlinedButton(onClick = { pickCase.launch(all) }, enabled = idle, modifier = Modifier.fillMaxWidth()) {
                                    Text(if (current == null) "Choose a frozen case" else "Choose another case")
                                }
                                TextButton(onClick = { browse(null) }, enabled = idle) {
                                    Text(if (retained == null) "Reopen a saved measurement" else "First saved cases")
                                }
                                retained?.let { page ->
                                    if (page.hashes.isNotEmpty()) {
                                        Text("Private cases · select a fingerprint to verify the exact saved input and result.",
                                            style = font.bodySmall)
                                        for (hash in page.hashes) OutlinedButton(onClick = { recover(hash) },
                                            enabled = idle, modifier = Modifier.fillMaxWidth()) {
                                            Text(hash, fontFamily = FontFamily.Monospace, style = font.bodySmall)
                                        }
                                        if (page.more) TextButton(onClick = { browse(page.hashes.last()) }, enabled = idle) {
                                            Text("Next saved cases")
                                        }
                                        TextButton(onClick = { retained = null }, enabled = idle) { Text("Hide saved cases") }
                                    }
                                }
                            }
                        }
                        if (current != null) item {
                            ElevatedCard(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Text(current.original.profile + " · " + current.operation, style = font.titleMedium)
                                    Text("Case · " + current.caseHash.take(20) + "\nSeed · " + current.seed.take(20),
                                        fontFamily = FontFamily.Monospace, style = font.bodySmall)
                                    if (proof == null) {
                                        val limits = checked.plan.owner.resources
                                        Text("One invocation · " + limits.getLong("work") + " work units\n" +
                                            size(limits.getLong("memory_bytes")) + " memory · " + size(limits.getLong("read_bytes")) + " reads",
                                            style = font.bodyMedium)
                                        Button(onClick = { confirm = true }, enabled = idle, modifier = Modifier.fillMaxWidth()) {
                                            Text("Review benchmark")
                                        }
                                    } else {
                                        val reading = remember(current, proof) { NexusBenchmarkReadback.from(current, proof) }
                                        Text(String.format(Locale.ROOT, "%.2f ms", reading.nanos / 1_000_000.0),
                                            style = font.headlineMedium, color = color.primary)
                                        Text("Invocation · " + reading.invocationWork + " work units (" +
                                            reading.fuel + " fuel + " + reading.hostWork + " host) · " + size(reading.invocationReads) + " read",
                                            style = font.bodyMedium)
                                        Text("Whole request · " + reading.requestWork + " / " + reading.workLimit +
                                            " work units · " + size(reading.requestReads) + " read · " + size(reading.responseBytes) + " response",
                                            style = font.bodyMedium)
                                        Text("Device signature confirms local integrity only. It does not establish quality or authorize learning.",
                                            style = font.bodySmall)
                                        val before = reference
                                        if (reading.policyHash == null) Text("This older result has no opening policy fingerprint. Its counters are retained, but not comparable.",
                                            style = font.bodySmall)
                                        else if (before == null) TextButton(onClick = { reference = reading }, enabled = idle) {
                                            Text("Keep counters to compare revisions")
                                        } else if (before.caseHash != reading.caseHash) {
                                            val mismatch = before.mismatch(reading)
                                            if (mismatch != null) Text("Not comparable · " + mismatch, style = font.bodyMedium)
                                            else {
                                                HorizontalDivider()
                                                Text("Matched request · reference → current", style = font.titleSmall)
                                                Text(String.format(Locale.ROOT, "%.2f → %.2f ms", before.nanos / 1_000_000.0,
                                                    reading.nanos / 1_000_000.0) +
                                                    "\nInvocation work · " + before.invocationWork + " → " + reading.invocationWork +
                                                    "\nWhole request · " + before.requestWork + " → " + reading.requestWork +
                                                    "\nBytes read · " + before.requestReads + " → " + reading.requestReads,
                                                    style = font.bodyMedium)
                                                Text("One run per revision. Timing and cost do not show whether training improved quality.",
                                                    style = font.bodySmall)
                                            }
                                        }
                                        OutlinedButton(onClick = {
                                            work("Reopening archive", { signal ->
                                                requireNotNull(NexusBenchmarkArchive.reopen(c, checked, current, signal))
                                            }) { fresh ->
                                                offer("first-" + current.original.profile + "-measurement.json", fresh.toString())
                                            }
                                        }, enabled = idle) { Text("Save signed metrics only") }
                                    }
                                }
                            }
                        }
                        item {
                            TextButton(onClick = { invalidate(); expanded = null }, enabled = idle) { Text("Change editions or authority") }
                        }
                    }
                    for ((profile, label) in B.profiles) {
                        if (profile == "K01" || profile == "E01") item {
                            Text(if (profile == "K01") "Knowledge  /  07" else "Executables  /  09", style = font.titleMedium,
                                modifier = Modifier.padding(top = 8.dp))
                        }
                        item(key = profile) {
                            val original = active[profile]
                            val selected = roster[profile] ?: if (receiving) null else chosen[profile]
                            Role(profile, label, selected, original, expanded == profile, idle,
                                onToggle = { expanded = if (expanded == profile) null else profile },
                                export = { operation ->
                                    if (checked != null && original != null) {
                                        offer("first-$profile-case.json", M.template(checked, original, operation))
                                    }
                                })
                        }
                    }
                }
            }
        }
    }

    @Composable private fun Role(profile: String, label: String, row: JSONObject?, original: NexusInitialBaselines.Original?,
                                 expanded: Boolean, idle: Boolean, onToggle: () -> Unit, export: (String) -> Unit) {
        val color = MaterialTheme.colorScheme
        val font = MaterialTheme.typography
        Surface(Modifier.fillMaxWidth(), color = color.surfaceContainer, shape = MaterialTheme.shapes.large) {
            Column {
                Row(Modifier.fillMaxWidth().clickable(enabled = idle && row != null, onClick = onToggle).padding(14.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    Surface(color = if (original != null) color.primaryContainer else color.surfaceContainerHighest,
                        shape = MaterialTheme.shapes.medium) {
                        Text(profile, fontFamily = FontFamily.Monospace, style = font.labelLarge, modifier = Modifier.padding(9.dp))
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(Modifier.weight(1f)) {
                        Text(label, style = font.titleSmall)
                        Text(when {
                            original != null -> "Verified · " + original.operations.size + " operations"
                            row != null -> "Selected · " + row.getString("revision").take(12)
                            else -> "No edition selected"
                        }, style = font.bodySmall, color = if (original != null) color.primary else color.onSurfaceVariant)
                    }
                    if (row != null) Text(if (expanded) "Hide" else "Open", style = font.labelLarge, color = color.primary)
                }
                if (expanded && row != null) {
                    Column(Modifier.padding(start = 14.dp, end = 14.dp, bottom = 14.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        SelectionContainer {
                            Text("Owner\n" + row.getString("namespace") + "\nRevision\n" + row.getString("revision") +
                                "\nOriginal SHA-256\n" + row.getString("candidateSha256"),
                                style = font.bodySmall, fontFamily = FontFamily.Monospace)
                        }
                        if (original != null) {
                            Text("Save a case template", style = font.labelLarge, color = color.primary)
                            for (operation in original.operations.keys) {
                                OutlinedButton(onClick = { export(operation) }, enabled = idle,
                                    modifier = Modifier.fillMaxWidth()) {
                                    Text(operation, maxLines = 3, overflow = TextOverflow.Ellipsis)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
