package com.asterion.nexus

import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
private fun NexusSignedSpatialIntakeUi(profile: String, protect: (Uri) -> Unit, onAcquired: () -> Unit) {
    key(profile) {
        val app = LocalContext.current.applicationContext
        val lifecycle = LocalLifecycleOwner.current.lifecycle
        val scope = rememberCoroutineScope()
        val sources = remember { NexusSpatialIntake.sources(profile) }
        var docs by remember { mutableStateOf(List<Uri?>(sources.size) { null }) }
        var batch by remember { mutableStateOf<List<Uri>?>(null) }
        var manual by remember { mutableStateOf(false) }
        var owner by remember { mutableStateOf("") }
        var pick by remember { mutableStateOf<Int?>(null) }
        var reviewed by remember { mutableStateOf<NexusSpatialForeground?>(null) }
        var active by remember { mutableStateOf<CancellationSignal?>(null) }
        var asking by remember { mutableStateOf(false) }
        var status by remember { mutableStateOf("") }
        var complete by remember { mutableStateOf(false) }

        fun stop() { asking = false; active?.cancel() }
        DisposableEffect(lifecycle) {
            val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) stop() }
            lifecycle.addObserver(observer)
            onDispose { lifecycle.removeObserver(observer); stop() }
        }
        val picker = rememberLauncherForActivityResult(NexusGenesisDocument()) { uri ->
            val index = pick
            pick = null
            if (index != null && index in docs.indices && uri != null && active == null && !asking && reviewed == null) {
                if (uri.scheme != "content" || uri.encodedAuthority != "com.android.externalstorage.documents" ||
                    docs.withIndex().any { it.index != index && it.value == uri })
                    status = "Choose a distinct file in device storage."
                else {
                    protect(uri)
                    docs = docs.toMutableList().apply { set(index,uri) }
                    status = ""
                }
            }
        }
        val pickMany=rememberLauncherForActivityResult(NexusCreatorDocuments()){uris->
            if(pick == -1){
                pick=null
                if(uris.isNotEmpty() && active==null && !asking && reviewed==null){
                    if(uris.size!=sources.size || uris.distinct().size!=uris.size ||
                        uris.any{it.scheme!="content" || it.encodedAuthority!="com.android.externalstorage.documents"})
                        status="Choose all ${sources.size} distinct files from device storage."
                    else{
                        uris.forEach(protect)
                        batch=uris.toList()
                        docs=List(sources.size){null}
                        manual=false
                        status=""
                    }
                }
            }
        }
        fun confirm() {
            if (!asking || active != null || pick != null || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
            asking = false
            val group=batch
            val selected = group?:docs.filterNotNull()
            val trusted = owner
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
                        docs=checked.documents
                        batch=null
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
                        val step = result.getInt("step")
                        require(step in 0..16 && step % 4 == 0 && result.get("complete") == (step == 16))
                        complete = step == 16
                        status = if (complete) "16/16 updates retained. Private checkpoint only, not a released file."
                            else "$step/16 updates retained. Confirm again to resume."
                        if (complete) onAcquired()
                    }
                } catch (e: CancellationException) { throw e }
                catch (failure: Exception) {
                    status = if (signal.isCanceled) "Stopped. Recheck the same sources to resume."
                        else if (failure is NexusCreatorSpans.StorageUnavailable) checkNotNull(failure.message)
                        else if (source == null) "Check local read access, the owner fingerprint, signed scope, expiry and source hashes."
                        else "No new result confirmed. Check source dimensions, labels, permissions and the installed runtime."
                    reviewed = null
                } finally { if (active === signal) active = null }
            }
        }
        val current = reviewed
        val idle = active == null && pick == null && !asking
        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(if (profile == "E03") "Geometry · measured surface" else "Animation · digital frames",
                style = MaterialTheme.typography.titleMedium)
            if (current == null) {
                Text(if(profile=="E03")"Choose your measured rig, reference, depth and texture with the signed study files."
                    else "Choose your eight-frame clip and timing notes with the signed study files.")
                if(!manual)OutlinedButton(enabled=idle,modifier=Modifier.fillMaxWidth(),onClick={
                    pick=-1
                    try{pickMany.launch(arrayOf("*/*"))}
                    catch(_:Exception){pick=null;status="The system picker is unavailable."}
                }){
                    Text(if(batch==null)"Choose all ${sources.size} study files" else "Replace selected study files")
                }
                if(batch!=null)Text("${sources.size} selected. Nexus checks their roles from the signed scope.",
                    style=MaterialTheme.typography.bodySmall)
                TextButton(enabled=idle,onClick={
                    if(!manual && batch!=null)batch=null
                    manual=!manual
                }){Text(if(manual)"Choose as a group" else "Choose files individually")}
                if(manual)sources.forEachIndexed { index, item ->
                    OutlinedButton(onClick = {
                        pick = index
                        try{picker.launch(arrayOf("*/*"))}
                        catch(_:Exception){pick=null;status="The system picker is unavailable."}
                    },enabled = idle, modifier = Modifier.fillMaxWidth()) {
                        Text(item.label + if (docs[index] == null) "" else " · selected")
                    }
                }
                OutlinedTextField(owner,{ value->
                    val clean=value.trim().lowercase(java.util.Locale.ROOT)
                    if(clean.length<=64&&clean.all{it in "0123456789abcdef"}){owner=clean;status=""}
                },label = { Text("Trusted owner fingerprint") }, enabled = idle, singleLine = true,
                    modifier = Modifier.fillMaxWidth(), supportingText = { Text("Use the SHA-256 fingerprint you obtained separately.") })
            } else {
                Text("Signed limits: " + current.reviewed.limits)
                Text("Approved private learning storage: "+NexusCreatorSpans.label(current.maximumStorageBytes))
                Text("Assignment " + current.binding.take(16) + " · valid until " +
                    java.util.Date(current.reviewed.expires).toString(),style = MaterialTheme.typography.bodySmall)
                sources.indices.drop(3).forEach { index ->
                    Text(sources[index].role + " · " + current.reviewed.hashes[index].take(16),style = MaterialTheme.typography.bodySmall)
                }
                TextButton(onClick = { reviewed = null; manual=true; complete = false; status = "" },enabled = idle) { Text("Change selection") }
            }
            if (active != null) OutlinedButton(onClick = ::stop) { Text("Stop") }
            else if (!complete) Button(onClick = { asking = true }, enabled = idle &&
                (batch!=null || docs.all { it != null }) && NexusCorpusProtocol.sha.matches(owner)) {
                Text(if (current == null) "Review local sources" else "Start or resume private learning")
            }
            if (status.isNotBlank()) Text(status,style = MaterialTheme.typography.bodyMedium)
        }
        if (asking) AlertDialog(onDismissRequest = { asking = false },
            title = { Text(if (current == null) "Inspect selected files?" else "Authorize private learning?") },
            text = { Text(if (current == null) "Retain local read access and check these exact documents. This does not train a model."
                else "Confirm you hold the training rights. Retain the selected construction studies and run up to 16 updates on this device. No held-out media, publication or quality acceptance.") },
            confirmButton = { TextButton(onClick = ::confirm) { Text(if (current == null) "Inspect" else "Authorize") } },
            dismissButton = { TextButton(onClick = { asking = false }) { Text("Cancel") } })
    }
}

/** Ordinary authoring and approval lead the screen; the preserved detached
 * signed-study importer remains available for an existing advanced study. */
@Composable
internal fun NexusSpatialIntakeUi(profile: String, protect: (Uri) -> Unit, onAcquired: () -> Unit) {
    var imported by androidx.compose.runtime.saveable.rememberSaveable(profile) { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (imported) {
            TextButton(onClick = { imported = false }) { Text("‹  Create a lesson in Nexus") }
            NexusSignedSpatialIntakeUi(profile, protect, onAcquired)
        } else {
            NexusGuidedSpatialLessonUi(profile, protect, onAcquired)
            TextButton(onClick = { imported = true }) { Text("Import an existing signed study") }
        }
    }
}
