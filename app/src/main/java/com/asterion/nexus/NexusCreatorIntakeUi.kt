package com.asterion.nexus

import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.Button
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Text
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** Holds only an in-progress selection through rotation or a resized picker.
 * No document bytes, grants, consent, checkpoint status or running job. A
 * recreated screen must independently reopen and verify before approval. */
internal class NexusCreatorIntakeDraft : androidx.lifecycle.ViewModel() {
    val owner = mutableStateOf("")
    val selected = mutableStateOf(List<Uri?>(4) { null })
    val picking = mutableIntStateOf(-1)
    val matchMedia = mutableStateOf(false)
}

@Composable
internal fun NexusCreatorIntakeUi(protect: (Uri) -> Unit, onAcquired: () -> Unit = {}) {
    val host = LocalContext.current
    val app = host.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    // Legacy issuance can switch roles in place. Do not retain a draft
    // between such forms; only integrated E09 has its own learning activity.
    val draft = remember(host) {
        if (host is NexusExecutableLearningActivity)
            androidx.lifecycle.ViewModelProvider(host)[NexusCreatorIntakeDraft::class.java]
        else NexusCreatorIntakeDraft()
    }
    var owner by draft.owner
    var selected by draft.selected
    var picking by draft.picking
    var matchMedia by draft.matchMedia
    LaunchedEffect(draft) { selected.filterNotNull().forEach(protect) }
    var review by remember { mutableStateOf<NexusCreatorForeground.Review?>(null) }
    var active by remember { mutableStateOf<CancellationSignal?>(null) }
    var message by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    var latest by remember { mutableStateOf<NexusCreatorStudy.Selection?>(null) }
    var needsWriting by remember { mutableStateOf(false) }
    var unavailable by remember { mutableStateOf(false) }
    var followUp by remember { mutableStateOf<NexusCreatorAdvance.Offer?>(null) }
    val version=NexusPhoneBudget.version("E09")
    LaunchedEffect(refresh,version,review) {
        if(host is NexusExecutableLearningActivity){
            followUp=try { withContext(Dispatchers.IO){NexusImprovementCampaign.creatorOffer(app)} }
                catch(cancel:CancellationException){throw cancel}
                catch(_:Exception){null}
        }
    }
    var cases by remember(followUp){
        mutableStateOf(listOf("novel","novel","difficult","difficult").map{ NexusCreatorAdvance.Case(it) })
    }

    // Only the locator on entry. Full signed span and package readback is
    // expensive and requires the explicit foreground action below.
    LaunchedEffect(refresh) {
        latest = null
        unavailable = false
        try {
            latest = withContext(Dispatchers.IO) { NexusCreatorStudy.latest(app) }
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { unavailable = true }
        catch (_: LinkageError) { unavailable = true }
    }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) refresh++
            if (event == Lifecycle.Event.ON_STOP) {
                active?.cancel(); review = null; needsWriting = false; message = ""
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); active?.cancel() }
    }

    val picker = rememberLauncherForActivityResult(NexusGenesisDocument()) { uri ->
        val index = picking
        picking = -1
        if (uri != null && index in selected.indices && active == null && review == null) {
            if (uri.scheme != "content" || uri.authority != "com.android.externalstorage.documents" ||
                selected.withIndex().any { it.index != index && it.value == uri }) {
                message = "Choose separate local documents."
            } else {
                selected = selected.toMutableList().apply { set(index, uri) }
                protect(uri)
                message = ""
            }
        }
    }

    val originals = rememberLauncherForActivityResult(NexusCreatorDocuments()) { files ->
        val requested = picking == selected.size
        picking = -1
        if (requested && files.isNotEmpty() && active == null && review == null) {
            val sheet = selected.first()
            if (sheet == null || files.size != NexusCreatorIntake.media.size ||
                files.distinct().size != files.size || files.any {
                    it == sheet || it.scheme != "content" || it.authority != "com.android.externalstorage.documents"
                }) {
                message = "Choose exactly three separate local originals, without the lesson sheet."
            } else {
                // Do not read the selections until Review verifies the independent owner.
                files.forEach(protect)
                selected = listOf(sheet) + files
                matchMedia = true
                message = "Three files selected. Review will match each original to the signed sheet."
            }
        }
    }

    fun choose(index: Int) {
        if (index !in 0..selected.size || active != null || review != null || picking != -1 ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        picking = index
        try {
            if (index == selected.size) originals.launch(arrayOf("*/*"))
            else picker.launch(if (index == 0) arrayOf("application/json", "text/plain") else arrayOf("*/*"))
        } catch (_: Exception) {
            picking = -1
            message = "The local document picker is unavailable. Your selection has not changed."
        }
    }

    fun reopen(saved: NexusCreatorStudy.Selection) {
        if (active != null || picking != -1 || saved != latest ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val signal = CancellationSignal()
        active = signal
        needsWriting = false
        message = "Checking the signed request, all checkpoints and retained parameters…"
        scope.launch {
            try {
                val checked = withContext(Dispatchers.IO) { NexusCreatorStudy.reopen(app, saved, signal) }
                signal.throwIfCanceled()
                needsWriting = checked.needsWriting
                message = "Reopened 16 steps · ${checked.study.parameters} parameter tensors. " +
                    "Study revision: ${checked.study.revision}\n${checked.detail}"
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: LinkageError) { message = "The native Creator runtime could not load." }
            catch (_: Exception) {
                message = if (signal.isCanceled) "Reopening stopped."
                    else "Could not verify this study and its current status. No learning was started. Refresh before retrying."
                refresh++
            } finally {
                signal.cancel()
                if (active === signal) active = null
            }
        }
    }

    fun run(approved: NexusCreatorForeground.Review?) {
        val files = selected.filterNotNull()
        if (files.size != 4) return
        val fingerprint = owner
        val matchSelection = matchMedia
        if (approved !== review || active != null || picking != -1 ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val signal = CancellationSignal()
        active = signal
        review = null
        needsWriting = false
        message = if (approved == null) "Checking the signed lessons and three original files…" else "Rechecking the selection…"
        scope.launch {
            try {
                if (approved == null) {
                    val (checked, retained) = withContext(Dispatchers.IO) {
                        NexusCreatorForeground.inspect(app, files, fingerprint, signal, matchSelection) to NexusCreatorStudy.latest(app)
                    }
                    signal.throwIfCanceled()
                    latest = retained
                    if (matchSelection) {
                        selected = listOf(checked.sheet) + checked.media
                        matchMedia = false
                    }
                    if (retained?.matches(checked.pin) == true) {
                        message = "These lessons already have a completed checkpoint. Reopen it instead of submitting another run."
                    } else {
                        review = checked
                        message = ""
                    }
                } else {
                    val status = withContext(Dispatchers.IO) {
                        require(approved.owner == fingerprint && approved.sheet == files.first() &&
                            approved.media == files.drop(1))
                        val intake = approved.start(signal)
                        val result = NexusCreatorTraining.runFull(app, intake, signal) { label ->
                            scope.launch { if (active === signal && !signal.isCanceled) message = label }
                        }
                        signal.throwIfCanceled()
                        require(result.get("profile") == "E09" && result.get("job") == approved.pin.job &&
                            result.get("approvalBinding") == approved.pin.binding && result.get("packageCreated") == false &&
                            result.get("qualityVerified") == false && result.get("accepted") == false)
                        val step = result.get("step") as Int
                        require(step in 4..16 && step % 4 == 0 && result.get("complete") == (step == 16))
                        val detail = if (step < 16) "Paused at step $step of 16. Review the same inputs to resume."
                        else {
                            val study = intake.retained(app, result, signal)
                            "Reopened the private Creator study · 16 steps · ${study.parameters} parameter tensors. " +
                                "Study revision: ${study.revision}\nReopen the signed checkpoint to check which edition is usable."
                        }
                        detail to (step == 16)
                    }
                    signal.throwIfCanceled()
                    message = status.first
                    if (status.second) onAcquired()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: LinkageError) {
                message = "The native Creator runtime could not load."
            } catch (failure: Exception) {
                message = when {
                    signal.isCanceled -> "Stopped. Review the same inputs to resume."
                    failure is NexusCreatorSpans.StorageUnavailable -> checkNotNull(failure.message)
                    approved == null && matchSelection -> "Check the signed lesson sheet, owner key, permission dates and all three original hashes and sizes."
                    approved == null -> "Check the owner key, signed lessons, permission dates and exact raw file sizes."
                    else -> "Could not verify or advance Creator. Restore the exact files and check permission before resuming."
                }
            } finally {
                signal.cancel()
                if (active === signal) active = null
                // The journal can commit before a later preparation or read fails.
                if (approved != null) refresh++
            }
        }
    }

    fun approveNext(approved:NexusCreatorForeground.Review,offer:NexusCreatorAdvance.Offer){
        if(active!=null||review!==approved||followUp!=offer||picking != -1||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))return
        val documents=selected.filterNotNull()
        val fingerprint=owner
        val signedCases=cases.toList()
        val signal=CancellationSignal()
        active=signal
        message="Checking the next lessons, comparison and private storage limit…"
        scope.launch {
            try {
                message=withContext(Dispatchers.IO){
                    require(approved.owner==fingerprint&&documents==listOf(approved.sheet)+approved.media)
                    NexusImprovementCampaign.approveCreator(app,offer,approved,signedCases,signal)
                }
                review=null
                owner=""
                selected=List(4){null}
                matchMedia=false
            } catch(cancel:CancellationException){throw cancel}
            catch(_:LinkageError){message="The native Creator runtime is unavailable."}
            catch(_:Exception){
                message=if(signal.isCanceled)"Stopped. Check the campaign for any saved approval."
                    else "Check the pending trial, fresh source permissions and four distinct cases. Reopen Improvement campaign for the current status."
            } finally {
                signal.cancel()
                if(active===signal)active=null
                refresh++
            }
        }
    }

    val current = review
    val free = active == null && picking == -1
    Column {
        Text("Creator · Eight lessons", style = MaterialTheme.typography.titleMedium)
        if (message.isNotBlank()) Text(message)
        if (active != null) {
            OutlinedButton(onClick = { active?.cancel() }) { Text("Stop") }
        } else if (current == null) {
            latest?.let { saved ->
                Text("Recorded checkpoint ${saved.checkpoint.take(12)}", style = MaterialTheme.typography.bodyMedium)
                OutlinedButton(enabled = free, onClick = { reopen(saved) }) { Text("Reopen signed Creator study") }
                if (needsWriting) Button(enabled = free, onClick = {
                    host.startActivity(NexusExecutableLearningActivity.intent(host, "E07")
                        .putExtra("project", (host as? android.app.Activity)?.intent?.getStringExtra("project")))
                }) { Text("Open Writing learning") }
            }
            if (unavailable) {
                Text("Creator learning history is unavailable. Check it before starting a new run.")
                OutlinedButton(enabled = free, onClick = { refresh++ }) { Text("Refresh history") }
            }
            followUp?.let{Text("A Creator trial is in review. You can choose fresh lessons for trial ${it.round}. They will only start if the current trial is independently approved, activated and checked for regression.")}
            Text("The signed lesson sheet includes geometry and text. Choose its three separate originals as little-endian 32-bit floats in channel-first order, from −1 to 1. Compressed media won’t match.")
            OutlinedTextField(value = owner, onValueChange = { owner = it.trim().lowercase().take(65); message = "" }, enabled = free, singleLine = true,
                label = { Text("Independent owner key SHA-256") })
            for ((index, name) in listOf("signed Creator sheet", "image · 4 × 8 × 8",
                "audio · 2 × 256", "video · 4 × 4 × 8 × 8").withIndex()) {
                if (index != 0 && matchMedia) continue
                OutlinedButton(enabled = free, onClick = { choose(index) }) {
                    Text((if (selected[index] == null) "Choose " else "Change ") + name)
                }
                if (index == 0) {
                    OutlinedButton(enabled = free && selected.first() != null, onClick = { choose(selected.size) }) {
                        Text(if (matchMedia) "Change all three originals" else "Choose all three originals in any order")
                    }
                    if (matchMedia) Text("Image, audio and video will be matched by exact signed content, not filenames.")
                }
            }
            if (matchMedia) OutlinedButton(enabled = free, onClick = {
                selected = List<Uri?>(4) { if (it == 0) selected.first() else null }
                matchMedia = false
                message = ""
            }) { Text("Choose files individually instead") }
            Button(enabled = free && NexusCorpusProtocol.sha.matches(owner) && selected.none { it == null },
                onClick = { run(null) }) { Text("Review signed lessons") }
            if (owner.isNotEmpty() || selected.any { it != null }) OutlinedButton(enabled = free, onClick = {
                owner = ""
                selected = List<Uri?>(4) { null }
                matchMedia = false
                message = "Selection cleared. Saved checkpoints and file permissions are unchanged."
            }) { Text("Clear draft") }
        } else {
            Text("Construction · " + current.pin.derivative + " · 13 original sources")
            Text("Limits: " + current.approval.limits)
            Text("Approved private learning storage: "+NexusCreatorSpans.label(current.approval.maximumStorageBytes))
            Text("Expires " + DateFormat.getDateTimeInstance().format(Date(current.approval.end)) +
                " · excluded sources: " + current.approval.heldCount)
            Text("Selection SHA-256: " + current.approval.scopeSha, style = MaterialTheme.typography.bodySmall)
            val offer=followUp
            if(offer==null){
                Text("Start or resume 16 local steps. Retains the lessons, original observations and learned parameters privately. " +
                    "Checkpoints every four steps. With Writing available, Nexus can prepare a signed private File Creator revision. " +
                    "This does not certify its quality or authorize external publication.")
                Button(onClick = { run(current) }) { Text("Approve and acquire E09") }
            }else{
                Text("Prepare trial ${offer.round}",style=MaterialTheme.typography.titleMedium)
                Text("Only after ${offer.candidate.take(12)} passes all seven proposals, the downstream comparison, activation and matched monitoring. Keep every case and the Illustration controls from ${offer.comparison.take(12)}.")
                Text("Add four new development cases, not evaluator examples. Use one field/path=value per line. A relation can use field=@same other/path. K06 means digital motion only.")
                cases.forEachIndexed { index,case ->
                    fun edit(updated:NexusCreatorAdvance.Case){ cases=cases.toMutableList().apply{set(index,updated)} }
                    Text((if(case.purpose=="novel")"Unfamiliar" else "Difficult")+" "+(index%2+1))
                    OutlinedTextField(case.kind,{edit(case.copy(kind=it.trim().uppercase().take(3)))},
                        label={Text("Knowledge type K01 to K07")},singleLine=true)
                    OutlinedTextField(case.brief,{edit(case.copy(brief=it))},label={Text("Creator request")})
                    OutlinedTextField(case.expected,{edit(case.copy(expected=it))},label={Text("Expected fields or relations")})
                }
                Text("Approve one private 16-step job on this phone, four steps per charging window, under this sheet and campaign limit. No experimental settings carry over. The next trial still requires independent review. Allow activation only on verified gains. End the campaign to withdraw.")
                Button(enabled=cases.all{it.kind.matches(Regex("K0[1-7]"))&&it.brief.isNotBlank()&&it.expected.isNotBlank()},
                    onClick={approveNext(current,offer)}) { Text("Approve one conditional follow-up") }
            }
            OutlinedButton(onClick = { review = null }) { Text("Edit inputs") }
        }
    }
}
