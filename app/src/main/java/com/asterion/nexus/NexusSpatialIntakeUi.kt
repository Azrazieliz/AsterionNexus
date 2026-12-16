package com.asterion.nexus

import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Local inspection cannot start a run. Re-entry, rotation or a fresh
 * document selection never carries an old confirmation over to new bytes. */
@Composable
internal fun NexusSpatialIntakeUi(profile: String, protect: (Uri) -> Unit, onAcquired: () -> Unit) {
    key(profile) {
        val app = LocalContext.current.applicationContext
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val scope = rememberCoroutineScope()
        val sources = remember { NexusSpatialIntake.sources(profile) }
        val draft = rememberStudyPickerDraft(profile)
        val docs = sources.indices.map { draft.files[it] }
        val batch = draft.group.takeIf { it.isNotEmpty() && !draft.ordered }
        val available = remember { NexusFirstUse.canLearn(profile) }
        var reviewed by remember { mutableStateOf<NexusSpatialForeground?>(null) }
        var active by remember { mutableStateOf<CancellationSignal?>(null) }
        var asking by remember { mutableStateOf(false) }
        var status by remember { mutableStateOf("") }
        var step by remember { mutableIntStateOf(0) }
        var formats by remember { mutableStateOf(false) }

        fun stop() { asking = false; active?.cancel() }
        DisposableEffect(lifecycle) {
            val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) stop() }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer); stop() }
        }
        val picker = rememberLauncherForActivityResult(NexusGenesisDocument()) { uri ->
            val index = draft.picking
            draft.picking = null
            if (index != null && index in docs.indices && uri != null && active == null && !asking && reviewed == null) {
                if (uri.scheme != "content" || uri.encodedAuthority != "com.android.externalstorage.documents" ||
                    docs.withIndex().any { it.index != index && it.value == uri })
                    status = "Choose a distinct file in device storage."
                else {
                    protect(uri)
                    draft.set(index, uri)
                    step = 0
                    status = ""
                }
            }
        }
        val pickMany=rememberLauncherForActivityResult(NexusCreatorDocuments()){uris->
            if(draft.picking == -1){
                draft.picking=null
                if(uris.isNotEmpty() && active==null && !asking && reviewed==null){
                    if(uris.size!=sources.size || uris.distinct().size!=uris.size ||
                        uris.any{it.scheme!="content" || it.encodedAuthority!="com.android.externalstorage.documents"})
                        status="Choose all ${sources.size} distinct files from device storage."
                    else{
                        uris.forEach(protect)
                        draft.group = uris.toList()
                        draft.files = emptyMap()
                        draft.ordered = false
                        step = 0
                        status = ""
                    }
                }
            }
        }
        fun confirm() {
            if (!available || !asking || active != null || draft.picking != null || step == 16 ||
                !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
            asking = false
            val group=batch
            val selected = group ?: docs.filterNotNull().takeIf { draft.ordered } ?: return
            val trusted = draft.owner
            val source = reviewed
            if (selected.distinct().size != sources.size || !NexusCorpusProtocol.sha.matches(trusted)) return
            val signal = CancellationSignal()
            active = signal
            status = if (source == null) "Checking signature and originals…" else "Rechecking the approved sources…"
            scope.launch {
                try {
                    if (source == null) {
                        val checked = withContext(Dispatchers.IO) {
                            if(group==null)NexusSpatialForeground.inspect(app,profile,selected,trusted,signal)
                            else NexusSpatialForeground.inspectBatch(app,profile,group,trusted,signal)
                        }
                        signal.throwIfCanceled()
                        draft.files = checked.documents.withIndex().associate { it.index to it.value }
                        draft.group = emptyList()
                        draft.ordered = true
                        reviewed = checked
                        status = "Owner signature and local source hashes match."
                    } else {
                        val result = withContext(Dispatchers.IO) {
                            NexusCreatorTraining.runFull(app,source,signal) { message ->
                                scope.launch { if (active === signal && !signal.isCanceled) status = message }
                            }
                        }
                        signal.throwIfCanceled()
                        require(result.get("job") == source.job && result.get("profile") == profile &&
                            result.get("approvalBinding") == source.binding && result.getInt("steps") == 16 &&
                            result.get("accepted") == false && result.get("qualityVerified") == false &&
                            result.get("packageCreated") == false)
                        val saved = result.getInt("step")
                        require(saved in 4..16 && saved % 4 == 0 && result.get("complete") == (saved == 16))
                        step = saved
                        status = if (saved == 16) "All 16 updates saved. This is a private checkpoint."
                            else "Saved $saved of 16 updates. Resume with these same inputs."
                        if (saved == 16) onAcquired()
                    }
                } catch (e: CancellationException) { throw e }
                catch (failure: Exception) {
                    status = if (signal.isCanceled) "Stopped. Recheck the same sources to resume."
                        else if (failure is NexusCreatorSpans.StorageUnavailable) checkNotNull(failure.message)
                        else if (source == null) "Check local read access, the owner fingerprint, signed scope, expiry and source hashes."
                        else "No new result confirmed. Check source dimensions, labels, permissions and the installed runtime."
                    reviewed = null
                } catch (_: LinkageError) {
                    status = "This Nexus build could not open the required learning runtime."
                    reviewed = null
                } finally { signal.cancel(); if (active === signal) active = null }
            }
        }
        val current = reviewed
        val idle = active == null && draft.picking == null && !asking
        val ready = batch != null || (draft.ordered && docs.all { it != null })
        var details by remember(current?.job) { mutableStateOf(false) }

        OutlinedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                Text(if (profile == "E03") "Learn from a measured scene" else "Learn from an animation study",
                    style = MaterialTheme.typography.titleMedium)
                if (!available) {
                    Text("This build can’t start this lesson. Your retained results are separate.")
                } else if (active != null) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    OutlinedButton(onClick = ::stop) { Text("Stop at checkpoint") }
                } else if (current == null) {
                    Text(if (profile == "E03") "Use the signed study with its surface, rig, reference, depth and texture."
                        else "Use the signed study with its eight-frame clip, timing and corrections.")
                    if (!draft.ordered) OutlinedButton(enabled = idle, modifier = Modifier.fillMaxWidth(), onClick = {
                        draft.picking = -1
                        try { pickMany.launch(arrayOf("*/*")) }
                        catch (_: Exception) { draft.picking = null; status = "Could not open the local document picker." }
                    }) { Text(if (batch == null) "Choose the ${sources.size} study files" else "Replace selected study files") }
                    if (batch != null) Text("${sources.size} files selected. Nexus matches their roles against the signed study.",
                        style = MaterialTheme.typography.bodySmall)
                    if (draft.ordered) sources.forEachIndexed { index, item ->
                        OutlinedButton(enabled = idle, modifier = Modifier.fillMaxWidth(), onClick = {
                            draft.picking = index
                            try { picker.launch(arrayOf("*/*")) }
                            catch (_: Exception) { draft.picking = null; status = "Could not open the local document picker." }
                        }) { Text(item.label + if (docs[index] == null) "" else " · selected") }
                        docs[index]?.let { Text(localVisualFileLabel(it), style = MaterialTheme.typography.bodySmall) }
                    }
                    if (ready) {
                        OutlinedTextField(draft.owner, { value ->
                            val clean = value.trim().lowercase(java.util.Locale.ROOT)
                            if (clean.length <= 64 && clean.all { it in "0123456789abcdef" }) {
                                draft.owner = clean
                                status = ""
                            }
                        }, label = { Text("Trusted owner fingerprint") }, enabled = idle, singleLine = true,
                            modifier = Modifier.fillMaxWidth(),
                            supportingText = { Text("Paste the public fingerprint provided separately from the study.") })
                        Button(onClick = { asking = true }, enabled = idle && NexusCorpusProtocol.sha.matches(draft.owner)) {
                            Text("Review signed study")
                        }
                    }
                    TextButton(enabled = idle, onClick = { draft.ordered = !draft.ordered; status = "" }) {
                        Text(if (draft.ordered) "Choose as a group" else "Choose files individually")
                    }
                    TextButton(enabled = idle, onClick = { formats = !formats }) {
                        Text(if (formats) "Hide study requirements" else "Which files work?")
                    }
                    if (formats) Text(sources.joinToString("\n") { it.label }, style = MaterialTheme.typography.bodySmall)
                } else {
                    Text("Signed study and originals matched", style = MaterialTheme.typography.titleSmall)
                    Text(current.reviewed.limits)
                    Text("Approved private storage: " + NexusCreatorSpans.label(current.maximumStorageBytes))
                    Text("Valid until " + java.text.DateFormat.getDateTimeInstance().format(java.util.Date(current.reviewed.expires)),
                        style = MaterialTheme.typography.bodySmall)
                    if (step < 16) Button(onClick = { asking = true }, enabled = idle) {
                        Text(if (step > 0) "Resume lesson" else "Approve and learn")
                    }
                    TextButton(onClick = { reviewed = null; step = 0; status = "" }, enabled = idle) { Text("Edit inputs") }
                    TextButton(enabled = idle, onClick = { details = !details }) {
                        Text(if (details) "Hide technical details" else "Show technical details")
                    }
                    if (details) {
                        Text("Assignment " + current.binding.take(16), style = MaterialTheme.typography.bodySmall)
                        sources.indices.drop(3).forEach { index ->
                            Text(sources[index].role + " · " + current.reviewed.hashes[index].take(16),
                                style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                if (status.isNotBlank()) Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite },
                    style = MaterialTheme.typography.bodyMedium)
            }
        }
        if (asking) AlertDialog(onDismissRequest = { asking = false },
            title = { Text(if (current == null) "Review these study files?" else "Learn from these files on this phone?") },
            text = { Text(if (current == null) "Nexus will retain local read access and check these exact documents. No learning starts."
                else "Confirm you have the right to teach from these originals. Run up to 16 private updates. This does not publish or qualify an edition.") },
            confirmButton = { TextButton(onClick = ::confirm) { Text(if (current == null) "Review" else "Learn") } },
            dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel") } })
    }
}
