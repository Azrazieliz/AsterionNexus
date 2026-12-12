package com.asterion.nexus

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.CancellationSignal
import android.view.WindowManager
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date
import java.util.concurrent.atomic.AtomicReference

/** Owner-only text. Never put source pins, account metadata or public trust
 * documents in a result Intent or use an opaque approval ID as a file name. */
internal object ControlApprovalDetails {
    fun label(value: String) = value.filterNot {
        it.isISOControl() || it.category == CharCategory.FORMAT ||
            it.category == CharCategory.LINE_SEPARATOR || it.category == CharCategory.PARAGRAPH_SEPARATOR
    }.take(96).trim().ifEmpty { "Original" }

    fun summary(record: ControlApproval): String {
        val write = record.write
        if (write != null) {
            val right = if (record.consumed) "Creation used · Receipt only" else "Create one file"
            return right + " · Control / " + write.projectId +
                "\nSigning trust " + NexusCorpusProtocol.digest(write.trustJson).take(12)
        }
        return record.items.joinToString("\n") { item ->
            val name = try { label(NexusControlLibraryProvider.matched(item).label) }
            catch (_: Exception) { if (item.type == "K01") "Character" else "Original" }
            name + " · " + (if (item.type == "K01") "revision " + item.revision.take(12)
                else "revision " + item.revision.take(12) + " · SHA-256 " + item.sha256.take(12))
        }
    }
}

/** Public only for an authenticated startActivityForResult from the signed
 * Control app. Nothing in that Intent can approve, select or name a file. */
class NexusControlLibraryConsentActivity : ComponentActivity() {
    private val grants get() = NexusControlGrants(noBackupFilesDir)
    private lateinit var principal: ControlPrincipal
    private var callerUid = -1
    private val expiry get() = System.currentTimeMillis() + 15 * 60_000L

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setResult(Activity.RESULT_CANCELED)
        val mode = intent?.action
        if (mode !in setOf(NexusControlLibraryProvider.APPROVE_READ, NexusControlLibraryProvider.APPROVE_WRITE) ||
            callingPackage != NexusControlCaller.PACKAGE) {
            finish()
            return
        }
        try {
            callerUid = packageManager.getPackageUid(NexusControlCaller.PACKAGE, 0)
            principal = NexusControlCaller.check(applicationContext, callerUid)
        } catch (_: Exception) {
            finish()
            return
        }
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.decorView.filterTouchesWhenObscured = true
        setContent { NexusSkin {
            if (mode == NexusControlLibraryProvider.APPROVE_READ) ReadConsent() else WriteConsent()
        } }
    }

    private fun scopeReady() {
        check(!isFinishing && !isDestroyed && callingPackage == NexusControlCaller.PACKAGE)
        check(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
        check(NexusControlCaller.check(applicationContext, callerUid) == principal)
    }

    private fun reply(token: String, expiresAt: Long) {
        setResult(Activity.RESULT_OK, Intent().putExtra(NexusControlLibraryProvider.SCOPE, token)
            .putExtra("contract", NexusControlLibraryProvider.CONTRACT)
            .putExtra("authority", packageName + ".control-library")
            .putExtra("expires_at_ms", expiresAt))
        finish()
    }

    private suspend fun deliver(create: (Long) -> String) {
        scopeReady()
        val expiresAt = expiry
        val pending = AtomicReference<String?>(null)
        try {
            val token = withContext(Dispatchers.IO) {
                ensureActive()
                create(expiresAt).also(pending::set)
            }
            scopeReady()
            reply(token, expiresAt)
            pending.set(null)
        } finally {
            pending.getAndSet(null)?.let { abandoned ->
                withContext(Dispatchers.IO + NonCancellable) { grants.revoke(abandoned) }
            }
        }
    }

    @Composable private fun ReadConsent() {
        val scope = rememberCoroutineScope()
        var choices by remember { mutableStateOf<List<NexusControlSources.Pin>>(emptyList()) }
        var page by remember { mutableIntStateOf(0) }
        var character by remember { mutableStateOf<NexusControlSources.Pin?>(null) }
        var original by remember { mutableStateOf<NexusRegistry.Item?>(null) }
        var search by remember { mutableStateOf("") }
        var matches by remember { mutableStateOf<List<NexusRegistry.Item>>(emptyList()) }
        var busy by remember { mutableStateOf(true) }
        var error by remember { mutableStateOf("") }
        var confirm by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            try { choices = withContext(Dispatchers.IO) { NexusControlSources.choices(applicationContext) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "Nexus couldn’t read the retained Character list." }
            finally { busy = false }
        }
        ControlLibraryPane("Share selected Character knowledge", "Read only · 15 minutes") {
            Text("Control will get only the exact Character revision and any original you explicitly select here. This does not grant Library browsing or permission to write.")
            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            if (busy) Text("Checking Nexus…")
            if (!busy && choices.isEmpty() && error.isEmpty()) Text("No compatible signed Character file is retained in Nexus.")
            if (choices.size > 12) {
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    TextButton(enabled = !busy && page > 0, onClick = { page = (page - 1).coerceAtLeast(0) }) { Text("Previous") }
                    TextButton(enabled = !busy && (page + 1) * 12 < choices.size,
                        onClick = { page = (page + 1).coerceAtMost((choices.size - 1) / 12) }) { Text("Next") }
                }
                Text("Characters " + (page * 12 + 1) + " to " + minOf(choices.size, (page + 1) * 12) +
                    " of " + choices.size)
            }
            choices.subList(page * 12, minOf(choices.size, (page + 1) * 12)).forEach { pin ->
                OutlinedButton(enabled = !busy, onClick = {
                    character = pin
                    original = null
                    matches = emptyList()
                }, modifier = Modifier.fillMaxWidth()) {
                    Text((if (character == pin) "Selected: " else "") + pin.label + " · " + pin.revision.take(12))
                }
            }
            character?.let { active ->
                Text("Selected: " + active.label + " · revision " + active.revision.take(12))
                Text("Related original (optional)", style = MaterialTheme.typography.titleMedium)
                OutlinedTextField(search, { search = it.take(100) }, label = { Text("Search registered files by name") },
                    singleLine = true, enabled = !busy, modifier = Modifier.fillMaxWidth())
                OutlinedButton(enabled = !busy && search.trim().length >= 2, onClick = {
                    val query = search.trim()
                    busy = true
                    error = ""
                    scope.launch {
                        try {
                            matches = withContext(Dispatchers.IO) { NexusRegistry(applicationContext).search(query, 24) }
                            if (matches.isEmpty()) error = "No registered original matched."
                        } catch (e: CancellationException) { throw e }
                        catch (_: Exception) { error = "Library search failed." }
                        finally { busy = false }
                    }
                }) { Text("Find originals") }
                matches.forEach { item ->
                    OutlinedButton(enabled = !busy, onClick = { original = item }, modifier = Modifier.fillMaxWidth()) {
                        Text((if (original?.locationId == item.locationId) "Selected: " else "") +
                            ControlApprovalDetails.label(item.displayName) + " · location " + item.locationId + " · " + item.sha256.take(12))
                    }
                }
                original?.let { row ->
                    Text("Related original: " + ControlApprovalDetails.label(row.displayName) + " · location " + row.locationId)
                    TextButton(onClick = { original = null }, enabled = !busy) { Text("Remove original from scope") }
                }
            }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(enabled = !busy && character != null, onClick = { confirm = true }) { Text("Review read access") }
                TextButton(onClick = { finish() }) { Text("Cancel") }
            }
        }
        if (confirm) AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Allow these exact files?") },
            text = { Text(checkNotNull(character).let { it.label + "\nRevision " + it.revision.take(12) } +
                (original?.let { "\n\n" + ControlApprovalDetails.label(it.displayName) + "\nLocation " +
                    it.locationId + " · SHA-256 " + it.sha256.take(12) } ?: "") +
                "\n\nRead access expires in 15 minutes and can be revoked in Nexus. No write permission is granted.",
                modifier = Modifier.verticalScroll(rememberScrollState())) },
            confirmButton = { TextButton(onClick = {
                confirm = false
                val selected = checkNotNull(character)
                val related = original
                busy = true
                error = ""
                scope.launch {
                    try {
                        val pins = withContext(Dispatchers.IO) {
                            val call = kotlin.coroutines.coroutineContext
                            val live = { call.ensureActive() }
                            if (related == null) {
                                NexusControlSources.verify(applicationContext, selected, live)
                                listOf(selected)
                            } else listOf(selected, NexusControlSources.related(applicationContext, selected, related, live))
                        }
                        val items = pins.map { pin ->
                            ControlItem(pin.itemId, pin.revision, pin.sha256, pin.bytes, pin.type, pin.json().toString())
                        }
                        deliver { expiresAt -> grants.issueRead(principal, items, expiresAt) }
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = "Nexus couldn’t verify the selected revision or original. No access was granted." }
                    finally { busy = false }
                }
            }) { Text("Allow read access") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Back") } }
        )
    }

    @Composable private fun WriteConsent() {
        val scope = rememberCoroutineScope()
        var project by remember { mutableStateOf("") }
        var trust by remember { mutableStateOf<String?>(null) }
        var busy by remember { mutableStateOf(false) }
        var confirm by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf("") }
        val selectTrust = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
            if (uri != null) {
                busy = true
                error = ""
                trust = null
                scope.launch {
                    try {
                        trust = withContext(Dispatchers.IO) {
                            val raw = NexusNativeMigration.readText(applicationContext, uri, CancellationSignal(), 256 shl 10)
                            NexusNativeDocumentSession.validatedTrust(raw).toString()
                        }
                    } catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = "Select a valid public Asterion trust document, not a private key." }
                    finally { busy = false }
                }
            }
        }
        ControlLibraryPane("Allow one new Control artifact", "Create only · 15 minutes") {
            Text("Control can add one validated Knowledge file, up to 32 MiB, to its dedicated project collection. It cannot replace an existing file or gain read access.")
            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            OutlinedTextField(project, { project = it.take(64) }, label = { Text("Control project ID") },
                enabled = !busy, singleLine = true, modifier = Modifier.fillMaxWidth())
            Text("Use letters, numbers, underscores, or hyphens.")
            OutlinedButton(enabled = !busy, onClick = {
                selectTrust.launch(arrayOf("application/json", "text/plain", "application/octet-stream"))
            }) { Text(if (trust == null) "Select public signing trust" else "Replace selected signing trust") }
            Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Button(enabled = !busy && trust != null && project.matches(Regex("[A-Za-z0-9][A-Za-z0-9_-]{0,63}")),
                    onClick = { confirm = true }) { Text("Review create access") }
                TextButton(onClick = { finish() }) { Text("Cancel") }
            }
        }
        if (confirm) AlertDialog(
            onDismissRequest = { confirm = false },
            title = { Text("Allow one new file?") },
            text = { Text("Control / " + project + "\nSigning trust " +
                NexusCorpusProtocol.digest(checkNotNull(trust)).take(12) +
                "\n\nNo overwrite or Library reading is allowed.") },
            confirmButton = { TextButton(onClick = {
                confirm = false
                val write = ControlWrite(project, checkNotNull(trust), 32L shl 20)
                busy = true
                scope.launch {
                    try { deliver { expiresAt -> grants.issueWrite(principal, write, expiresAt) } }
                    catch (e: CancellationException) { throw e }
                    catch (_: Exception) { error = "Nexus couldn’t save the separate write approval." }
                    finally { busy = false }
                }
            }) { Text("Allow one creation") } },
            dismissButton = { TextButton(onClick = { confirm = false }) { Text("Back") } }
        )
    }
}

/** Local-only revocation. Never accept a Control Intent or reveal a token. */
class NexusControlLibraryManageActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        window.addFlags(WindowManager.LayoutParams.FLAG_SECURE)
        window.decorView.filterTouchesWhenObscured = true
        setContent { NexusSkin {
            val store = remember { NexusControlGrants(noBackupFilesDir) }
            val scope = rememberCoroutineScope()
            var approvals by remember { mutableStateOf<List<ControlApproval>>(emptyList()) }
            var busy by remember { mutableStateOf(true) }
            var error by remember { mutableStateOf("") }
            var revoking by remember { mutableStateOf<ControlApproval?>(null) }
            var refresh by remember { mutableIntStateOf(0) }
            var saving by remember { mutableStateOf(false) }
            DisposableEffect(lifecycle) {
                val listener = LifecycleEventObserver { _, event ->
                    if (event == Lifecycle.Event.ON_RESUME) refresh++
                }
                lifecycle.addObserver(listener)
                onDispose { lifecycle.removeObserver(listener) }
            }
            LaunchedEffect(refresh) {
                busy = true
                try {
                    approvals = withContext(Dispatchers.IO) { store.approvals() }
                    if (revoking !in approvals) revoking = null
                    error = ""
                }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) {
                    revoking = null
                    approvals = emptyList()
                    error = "Nexus couldn’t read its Control approvals."
                }
                finally { busy = false }
            }
            LaunchedEffect(approvals, busy, saving) {
                if (!busy && !saving) approvals.minOfOrNull { it.expiresAt }?.let { deadline ->
                    delay((deadline - System.currentTimeMillis()).coerceAtLeast(1L))
                    refresh++
                }
            }
            ControlLibraryPane("Control Library access", "Separate from embedded Asterion") {
                Text("Control starts a request from its own app. Nexus asks you to select the exact files or approve one separate creation.")
                Text("Revoking a scope stops new reads and future reads on open files. It cannot recall bytes Control already read.")
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                if (busy || saving) Text(if (saving) "Revoking access…" else "Checking approvals…")
                TextButton(enabled = !busy && !saving, onClick = { refresh++ }) { Text("Refresh approvals") }
                if (!busy && approvals.isEmpty() && error.isEmpty()) Text("No active Control approvals.")
                approvals.forEach { record ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp)) {
                            Text(if (record.write == null) "Read only" else "Control project",
                                style = MaterialTheme.typography.titleMedium)
                            Text(remember(record) { ControlApprovalDetails.summary(record) })
                            Text("Expires " + DateFormat.getTimeInstance().format(Date(record.expiresAt)) +
                                " · Approval " + record.id.take(12), style = MaterialTheme.typography.bodySmall)
                            TextButton(enabled = !busy && !saving, onClick = { revoking = record }) { Text("Revoke") }
                        }
                    }
                }
                TextButton(onClick = { finish() }) { Text("Done") }
            }
            revoking?.let { row ->
                AlertDialog(
                    onDismissRequest = { revoking = null },
                    title = { Text("Revoke this Control approval?") },
                    text = { Text(ControlApprovalDetails.summary(row) + "\n\nFuture access under this approval will stop. Nexus keeps the original files and any previously committed artifact.",
                        modifier = Modifier.verticalScroll(rememberScrollState())) },
                    confirmButton = { TextButton(enabled = !busy && !saving, onClick = {
                        revoking = null
                        saving = true
                        scope.launch {
                            try {
                                withContext(Dispatchers.IO) { store.revokeId(row.id) }
                                approvals = approvals.filterNot { it.id == row.id }
                                refresh++
                            }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { error = "Nexus couldn’t revoke this approval." }
                            finally { saving = false }
                        }
                    }) { Text("Revoke access") } },
                    dismissButton = { TextButton(onClick = { revoking = null }) { Text("Cancel") } }
                )
            }
        } }
    }
}

@Composable
private fun ControlLibraryPane(title: String, subtitle: String, content: @Composable () -> Unit) {
    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Text(title, style = MaterialTheme.typography.headlineSmall)
        Text(subtitle, style = MaterialTheme.typography.labelLarge)
        HorizontalDivider()
        content()
    }
}
