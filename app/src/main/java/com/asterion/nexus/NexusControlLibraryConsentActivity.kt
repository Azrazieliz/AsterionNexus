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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.util.concurrent.atomic.AtomicReference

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
        var character by remember { mutableStateOf<NexusControlSources.Pin?>(null) }
        var original by remember { mutableStateOf<NexusRegistry.Item?>(null) }
        var search by remember { mutableStateOf("") }
        var matches by remember { mutableStateOf<List<NexusRegistry.Item>>(emptyList()) }
        var busy by remember { mutableStateOf(true) }
        var error by remember { mutableStateOf("") }
        var confirm by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) {
            try { choices = withContext(Dispatchers.IO) { NexusControlSources.choices(applicationContext).take(64) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { error = "Nexus couldn’t read the retained Character list." }
            finally { busy = false }
        }
        ControlLibraryPane("Share selected Character knowledge", "Read only · 15 minutes") {
            Text("Control will get only the exact Character revision and any original you explicitly select here. This does not grant Library browsing or permission to write.")
            if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
            if (busy) Text("Checking Nexus…")
            if (!busy && choices.isEmpty()) Text("No compatible signed Character file is retained in Nexus.")
            choices.forEach { pin ->
                OutlinedButton(enabled = !busy, onClick = {
                    character = pin
                    original = null
                    matches = emptyList()
                }, modifier = Modifier.fillMaxWidth()) {
                    Text((if (character == pin) "Selected: " else "") + pin.label + " · " + pin.revision.take(12))
                }
            }
            if (character != null) {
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
                            item.displayName.take(100) + " · location " + item.locationId + " · " + item.sha256.take(8))
                    }
                }
                original?.let { row ->
                    Text("Related original: " + row.displayName.take(100) + " · location " + row.locationId)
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
            text = { Text(checkNotNull(character).label + (original?.let { "\n" + it.displayName } ?: "") +
                "\n\nRead access expires in 15 minutes and can be revoked in Nexus. No write permission is granted.") },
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
            text = { Text("Control / " + project + "\n\nUses the selected public signing trust. No overwrite or Library reading is allowed.") },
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
            LaunchedEffect(Unit) {
                try { approvals = withContext(Dispatchers.IO) { store.approvals() } }
                catch (e: CancellationException) { throw e }
                catch (_: Exception) { error = "Nexus couldn’t read its Control approvals." }
                finally { busy = false }
            }
            ControlLibraryPane("Control Library access", "Separate from embedded Asterion") {
                Text("Control starts a request from its own app. Nexus asks you to select the exact files or approve one separate creation.")
                Text("Revoking a scope stops new reads and future reads on open files. It cannot recall bytes Control already read.")
                if (error.isNotEmpty()) Text(error, color = MaterialTheme.colorScheme.error)
                if (busy) Text("Checking approvals…")
                if (!busy && approvals.isEmpty() && error.isEmpty()) Text("No active Control approvals.")
                approvals.forEach { record ->
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(14.dp)) {
                            val write = record.write
                            Text(if (write == null) "Read access · " + record.items.size + " selected items"
                                else "Create only · Control / " + write.projectId)
                            Text("Approval " + record.id.take(12) + if (record.consumed) " · authorization used" else "")
                            TextButton(enabled = !busy, onClick = { revoking = record }) { Text("Revoke") }
                        }
                    }
                }
                TextButton(onClick = { finish() }) { Text("Done") }
            }
            revoking?.let { row ->
                AlertDialog(
                    onDismissRequest = { revoking = null },
                    title = { Text("Revoke this Control approval?") },
                    text = { Text("Future access under this approval will stop. Nexus keeps the original files and any previously committed artifact.") },
                    confirmButton = { TextButton(onClick = {
                        revoking = null
                        busy = true
                        scope.launch {
                            try { approvals = withContext(Dispatchers.IO) { store.revokeId(row.id); store.approvals() } }
                            catch (e: CancellationException) { throw e }
                            catch (_: Exception) { error = "Nexus couldn’t revoke this approval." }
                            finally { busy = false }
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
