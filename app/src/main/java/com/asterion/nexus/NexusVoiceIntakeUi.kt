package com.asterion.nexus

import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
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

@Composable
internal fun NexusVoiceIntakeUi(protect: (Uri) -> Unit, onAcquired: () -> Unit) =
    NexusVoiceIntakeUi(protect, onAcquired, integrated = false)

@Composable
internal fun NexusVoiceIntakeUi(protect: (Uri) -> Unit, onAcquired: () -> Unit, integrated: Boolean) {
    val app = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val draft = rememberStudyPickerDraft("E06")
    val owner = draft.owner
    val selected = List(3) { draft.files[it] }
    var preview by remember(owner, selected[0]) { mutableStateOf<NexusAudioStudySheet.Preview?>(null) }
    var step by remember { mutableIntStateOf(0) }
    var formats by remember { mutableStateOf(false) }
    var review by remember { mutableStateOf<NexusVoiceForeground.Review?>(null) }
    var active by remember { mutableStateOf<CancellationSignal?>(null) }
    var message by remember { mutableStateOf("") }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_STOP) { active?.cancel(); review = null }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); active?.cancel() }
    }

    val picker = rememberLauncherForActivityResult(NexusGenesisDocument()) { uri ->
        val index = draft.picking
        draft.picking = null
        if (uri != null && index != null && index in selected.indices && active == null && review == null) {
            if (uri.scheme != "content" || uri.authority != "com.android.externalstorage.documents" ||
                selected.withIndex().any { it.index != index && it.value == uri }) {
                message = "Choose separate local documents."
            } else {
                draft.set(index, uri)
                step = 0
                protect(uri)
                message = ""
            }
        }
    }

    fun reopenSaved(){
        if(active!=null||draft.picking!=null||review!=null||!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))return
        val signal=CancellationSignal()
        active=signal
        message="Rechecking the saved Voice sheet and both exact recordings…"
        scope.launch{
            try{
                val restored=withContext(Dispatchers.IO){
                    val saved=NexusAudioStudySelection.load(app,"E06",signal)?:return@withContext null
                    val opened=NexusVoiceForeground.reopenReview(app,saved,signal)
                    val progress=NexusCreatorTraining.reviewedAudioStep(app,saved,signal)
                    require(opened.approval.current(System.currentTimeMillis()))
                    opened to progress
                }
                signal.throwIfCanceled()
                if(active===signal){
                    if(restored==null)message="No reviewed Voice studies have been retained yet."
                    else{
                        val (opened,progress)=restored
                        draft.set(0,opened.sheet)
                        draft.set(1,opened.speech)
                        draft.set(2,opened.singing)
                        draft.owner=opened.owner
                        review=opened
                        step=progress
                        message=if(progress>0)"Saved Voice step $progress of 16 verified. No learning started."
                            else "Exact Voice recordings reopened. No learning started."
                    }
                }
            }catch(cancelled:CancellationException){throw cancelled}
            catch(error:Exception){
                message=if(signal.isCanceled)"Reopen stopped. Current selection unchanged."
                    else NexusAudioReadiness.advice(error)?:"Could not reopen the exact Voice originals and run. Check access and whether the same signed sheet is still current."
            }catch(_:LinkageError){
                message="The native Voice runtime is unavailable. Saved studies are unchanged."
            }finally{signal.cancel();if(active===signal)active=null}
        }
    }

    fun run(approved: NexusVoiceForeground.Review?, sheetOnly: Boolean = false) {
        if (sheetOnly && (approved != null || !integrated)) return
        val sheet = selected[0] ?: return
        val speech = selected[1]
        val singing = selected[2]
        if (!sheetOnly && (speech == null || singing == null)) return
        val previewed = preview?.sheetSha
        val fingerprint = owner
        if (approved !== review || active != null || draft.picking != null || (approved != null && step == 16) ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val signal = CancellationSignal()
        active = signal
        review = null
        message = when {
            sheetOnly -> "Checking the owner signature and study limits…"
            approved == null -> "Checking permission and labels…"
            else -> "Rechecking both recordings…"
        }
        scope.launch {
            try {
                if (sheetOnly) {
                    val read = withContext(Dispatchers.IO) {
                        NexusAudioStudySheet.read(app, "E06", sheet, fingerprint, signal)
                    }
                    signal.throwIfCanceled()
                    preview = read
                    message = ""
                } else if (approved == null) {
                    val (checked,progress,kept)=withContext(Dispatchers.IO){
                        val opened=NexusVoiceForeground.inspect(app,sheet,fingerprint,requireNotNull(speech),
                            requireNotNull(singing),signal,previewed)
                        val saved=NexusAudioStudySelection.voice(opened)
                        val kept=!integrated||NexusAudioStudySelection.keep(app,saved,signal)
                        val latest=if(integrated)NexusCreatorTraining.reviewedAudioStep(app,saved,signal) else 0
                        require(opened.approval.current(System.currentTimeMillis()))
                        Triple(opened,latest,kept)
                    }
                    signal.throwIfCanceled()
                    review=checked
                    step=progress
                    message=if(!kept)"Review available now, but the reopen shortcut could not be saved."
                        else if(progress>0)"Saved Voice step $progress of 16 verified. No learning started."
                        else if(checked.pin.parent!=null)"The exact retained 48 kHz acoustic foundation will initialize compatible Voice parameters." else ""
                } else {
                    val result = withContext(Dispatchers.IO) {
                        require(approved.owner == fingerprint && approved.sheet == sheet &&
                            approved.speech == speech && approved.singing == singing)
                        val intake = approved.start(signal)
                        val receipt = NexusCreatorTraining.runFull(app, intake, signal) { label ->
                            scope.launch { if (active === signal && !signal.isCanceled) message = label }
                        }
                        if (integrated && receipt.get("complete") == true) {
                            // Reopen the signed terminal chain, without requiring the separate
                            // legacy pair-issuance ABI or mistaking an older active edition for this run.
                            NexusCreatorDrafts(app, approved.pin.job).exclusive {
                                val input = checkNotNull(NexusCreatorTraining.fullTerminal(app, approved.pin.job, "E06", signal))
                                require(input.profile == "E06" && input.job == approved.pin.job &&
                                    input.approval == approved.pin.binding && input.requestSha == receipt.getString("requestSha256") &&
                                    input.checkpointSha == receipt.getString("checkpointSha256"))
                            }
                            intake.recheck(app, signal)
                        }
                        receipt
                    }
                    signal.throwIfCanceled()
                    require(result.get("profile") == "E06" && result.get("job") == approved.pin.job &&
                        result.get("approvalBinding") == approved.pin.binding && result.get("packageCreated") == false &&
                        result.get("qualityVerified") == false && result.get("accepted") == false)
                    val saved = result.get("step") as Int
                    require(saved in 4..16 && saved % 4 == 0 && result.get("complete") == (saved == 16))
                    step = saved
                    review = approved
                    if (saved == 16) {
                        message = if (integrated) "Voice checkpoint verified. The workspace checks whether this edition can be used."
                        else "Voice checkpoint retained. No Executable was issued."
                        onAcquired()
                    } else message = "Saved $saved of 16 learning updates. Resume with these same recordings."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                message = if (sheetOnly) {
                    if (signal.isCanceled) "Sheet check stopped."
                    else "Could not verify this sheet. Check the independent owner fingerprint, dates and Voice study format."
                } else if (signal.isCanceled) "Stopped. Review the same inputs to resume."
                    else NexusAudioReadiness.advice(failure) ?: when {
                    approved == null -> "Check the owner fingerprint, performer permissions, WAVE clock and signed labels."
                    else -> "Could not verify or advance Voice. Review the recordings and current permission before resuming."
                }
            } catch (_: LinkageError) {
                message = "The native Voice runtime is unavailable. Reopen the same studies once it is installed."
            } finally {
                signal.cancel()
                if (active === signal) active = null
            }
        }
    }

    val current = review
    val free = active == null && draft.picking == null
    var evidence by remember(current?.pin?.job) { mutableStateOf(false) }
    val available = remember { NexusCreatorTraining.fullAvailable("E06") }
    val editor = if (integrated) rememberAudioDraft("E06") else null
    if (editor != null && editor.open) {
        NexusAudioExcerptEditor(editor, protect, preview)
        return
    }
    fun pick(index: Int) {
        if (!free || current != null || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        draft.picking = index
        try {
            picker.launch(if (index == 0) arrayOf("application/json", "text/plain", "application/octet-stream")
                else arrayOf("audio/*", "application/octet-stream"))
        } catch (_: Exception) {
            draft.picking = null
            message = "Could not open the local document picker."
        }
    }

    OutlinedCard(Modifier.fillMaxWidth()) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Learn from speech and singing", style = MaterialTheme.typography.titleMedium)
            if (!available) {
                Text("This build can’t start Voice learning. Your retained results are separate.")
            } else if (active != null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                OutlinedButton(onClick = { active?.cancel() }) { Text("Stop at checkpoint") }
            } else if (current == null) {
                Text("Choose the signed Voice study sheet, one speech recording and one sung recording.")
                if(integrated)TextButton(enabled=free,onClick=::reopenSaved){Text("Reopen reviewed Voice studies")}
                OutlinedButton(enabled = free, onClick = { pick(0) }) {
                    Text(if (selected[0] == null) "Choose signed study sheet" else "Replace study sheet")
                }
                selected[0]?.let { Text(localVisualFileLabel(it), style = MaterialTheme.typography.bodySmall) }
                if (selected[0] != null) {
                    OutlinedTextField(value = owner, onValueChange = { value ->
                        val clean = value.trim().lowercase(java.util.Locale.ROOT)
                        if (clean.length <= 64 && clean.all { it in "0123456789abcdef" }) {
                            draft.owner = clean
                            step = 0
                        }
                    }, enabled = free, modifier = Modifier.fillMaxWidth(), singleLine = true,
                        supportingText = { Text("Paste the public fingerprint provided separately from the sheet. Never use a private key.") },
                        label = { Text("Trusted owner fingerprint") })
                    if (integrated) AudioStudyPreview(preview, free && NexusCorpusProtocol.sha.matches(owner)) {
                        run(null, sheetOnly = true)
                    }
                    for ((i, role) in listOf("speech recording", "sung recording").withIndex()) {
                        val index = i + 1
                        OutlinedButton(enabled = free, onClick = { pick(index) }) {
                            Text((if (selected[index] == null) "Choose " else "Change ") + role)
                        }
                        selected[index]?.let { Text(localVisualFileLabel(it), style = MaterialTheme.typography.bodySmall) }
                    }
                    if (selected.none { it == null }) Button(enabled = free && NexusCorpusProtocol.sha.matches(owner),
                        onClick = { run(null) }) { Text("Review Voice studies") }
                }
                TextButton(enabled = free, onClick = { formats = !formats }) {
                    Text(if (formats) "Hide recording requirements" else "Which recordings work?")
                }
                if(formats){
                    val recommended=remember(formats){NexusVoiceIntake.directTier(NexusPhoneBudget.spendable(app.filesDir),NexusResidentBudget.unclaimed(app))}
                    val topology=preview?.voiceTopology?:recommended
                    val capacity=NexusVoiceIntake.capacity(topology)
                    if(capacity!=null)Text("Direct capacity: ${capacity.parameters} parameters. Checkpoint ${NexusCreatorSpans.label(capacity.checkpointBytes)}; a full rollback copy needs the same space. Actual native execution remains resource-admitted.",style=MaterialTheme.typography.bodySmall)
                    Text((if(preview?.voiceTopology==null)"Available candidate for a new signed study: " else "Selected study topology: ")+ " ${topology.rate} Hz, ${topology.channels} channel PCM16 WAV. Speech: up to ${topology.frames} actual frames; singing: exactly ${topology.frames}. Use the exact files and performer consent named in the signed sheet. Legacy signed 8 kHz studies remain supported.",style=MaterialTheme.typography.bodySmall)
                }
                if (editor != null) OutlinedButton(enabled = free, onClick = {
                    editor.begin(if(preview?.voiceTopology==NexusVoiceIntake.legacy)NexusAudioExcerpt.Kind.SPEECH else NexusAudioExcerpt.Kind.SPEECH_48K, selected.filterNotNull())
                }) { Text("Make a speech or singing excerpt") }
            } else {
                Text("Speech and singing matched", style = MaterialTheme.typography.titleSmall)
                Text("Signed restrictions: " + current.approval.boundaries)
                Text("Approved private storage: " + NexusCreatorSpans.label(current.approval.maximumStorageBytes))
                Text("Up to 16 local learning updates. No publishing or identity certification.")
                TextButton(onClick = { evidence = !evidence }) {
                    Text(if (evidence) "Hide technical details" else "Show technical details")
                }
                if (evidence) SelectionContainer {
                    Text("Speech SHA-256: " + current.pin.speech + "\nSinging SHA-256: " + current.pin.singing,
                        style = MaterialTheme.typography.bodySmall)
                }
                if (step < 16) Button(onClick = { run(current) }) {
                    Text(if (step > 0) "Resume Voice" else "Approve and learn Voice")
                }
                TextButton(onClick = { review = null; step = 0; message = "" }) { Text("Edit inputs") }
            }
            if (message.isNotBlank()) Text(message, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        }
    }
}
