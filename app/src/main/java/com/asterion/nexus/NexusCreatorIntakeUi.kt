package com.asterion.nexus

import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.TextButton
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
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
    val group = mutableStateOf(false)
    val manual = mutableStateOf(false)
    val trusted = mutableStateOf<Uri?>(null)
    val paste = mutableStateOf(false)
    val repair = mutableStateOf<NexusCreatorResume.Recovery?>(null)
    val authoring = mutableStateOf(false)
    val imported = mutableStateOf(false)
    // Keep only the reason for this selection across pickers and rotation.
    // Losing an offer must not turn its documents into a private lesson.
    val purpose = mutableStateOf<NexusCreatorAdvance.Purpose?>(null)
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
    var group by draft.group
    var manual by draft.manual
    var trusted by draft.trusted
    var paste by draft.paste
    var repair by draft.repair
    var authoring by draft.authoring
    var imported by draft.imported
    var selectedPurpose by draft.purpose
    LaunchedEffect(draft) {
        selected.filterNotNull().forEach(protect)
        trusted?.let(protect)
        repair?.chosen?.forEach { protect(Uri.parse(it)) }
    }
    fun clearDraft() {
        repair = null
        owner = ""
        trusted = null
        selected = List(4) { null }
        matchMedia = false
        group = false
        manual = false
        paste = false
        imported = false
        authoring = false
        selectedPurpose = null
    }
    var review by remember { mutableStateOf<NexusCreatorForeground.Review?>(null) }
    var active by remember { mutableStateOf<CancellationSignal?>(null) }
    var message by remember { mutableStateOf("") }
    var refresh by remember { mutableIntStateOf(0) }
    var latest by remember { mutableStateOf<NexusCreatorStudy.Selection?>(null) }
    var paused by remember { mutableStateOf<NexusCreatorResume.Address?>(null) }
    var another by remember { mutableStateOf(false) }
    var showMotionStudy by remember { mutableStateOf(false) }
    var needsWriting by remember { mutableStateOf(false) }
    var unavailable by remember { mutableStateOf(false) }
    var details by remember(review) { mutableStateOf(false) }
    val version=NexusPhoneBudget.version("E09")
    var checkedPurpose by remember(refresh,version) { mutableStateOf<NexusCreatorAdvance.Purpose?>(null) }
    var purposeProblem by remember(refresh,version) { mutableStateOf("") }
    LaunchedEffect(refresh,version) {
        try {
            val now=withContext(Dispatchers.IO){NexusImprovementCampaign.creatorOffer(app)}
            if(host !is NexusExecutableLearningActivity && now !is NexusCreatorAdvance.Private)
                purposeProblem="Continue the current improvement campaign in File Creator."
            else checkedPurpose=now
        }catch(cancel:CancellationException){throw cancel}
        catch(problem:NexusCreatorLessonSet.Problem){purposeProblem=checkNotNull(problem.message)}
        catch(_:Exception){purposeProblem="Could not verify Creator permissions. Check again before choosing lessons."}
        catch(_:LinkageError){purposeProblem="Creator permissions are unavailable on this phone."}
    }
    fun selectPurpose():NexusCreatorAdvance.Purpose? {
        val now=checkedPurpose ?: return null
        if(selectedPurpose!=null && selectedPurpose!=now)return null
        selectedPurpose=now
        return now
    }
    fun permits(purpose:NexusCreatorAdvance.Purpose):Boolean =
        selectedPurpose==purpose && checkedPurpose==purpose
    fun clearSelection() {
        clearDraft()
        review=null
        another=false
        message="Selection cleared. Saved checkpoints and file permissions are unchanged."
        refresh++
    }
    val cases=remember(review,selectedPurpose){NexusCreatorFollowUpDraft()}

    // Only the locator on entry. Full signed span and package readback is
    // expensive and requires the explicit foreground action below.
    LaunchedEffect(refresh, version) {
        latest = null
        paused = null
        unavailable = false
        try {
            latest = withContext(Dispatchers.IO) { NexusCreatorStudy.latest(app) }
            if (host is NexusExecutableLearningActivity)
                paused = withContext(Dispatchers.IO) { NexusCreatorResume.available(app) }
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

    val pickMedia = selected.size
    val pickSet = selected.size + 1
    val pickOwner = selected.size + 2
    val pickRepair = selected.size + 3
    val picker = rememberLauncherForActivityResult(NexusGenesisDocument()) { uri ->
        val index = picking
        picking = -1
        if (uri != null && (index in selected.indices || index == pickOwner) && active == null && review == null) {
            if (uri.scheme != "content" || uri.encodedAuthority != "com.android.externalstorage.documents" ||
                selected.withIndex().any { it.index != index && it.value == uri } ||
                index != pickOwner && uri == trusted) {
                message = "Choose separate local documents. Keep the owner’s public key apart from the lesson set."
            } else {
                if (index == pickOwner) {
                    trusted = uri
                    owner = ""
                    paste = false
                } else selected = selected.toMutableList().apply { set(index, uri) }
                protect(uri)
                message = ""
            }
        }
    }

    val originals = rememberLauncherForActivityResult(NexusCreatorDocuments()) { files ->
        val requested = picking
        picking = -1
        val request = repair
        if (requested == pickRepair && request != null && files.isNotEmpty() && active == null && review == null) {
            try {
                repair = request.select(files, protect)
                message = ""
            } catch (failure: NexusCreatorLessonSet.Problem) { message = checkNotNull(failure.message) }
        }
        if ((requested == pickSet || requested == pickMedia) && files.isNotEmpty() && active == null && review == null) {
            val sheet = selected.first()
            val batch = requested == pickSet
            if (files.size != (if (batch) 4 else 3) || (!batch && (sheet == null || sheet in files)) ||
                files.distinct().size != files.size || files.any {
                    it == trusted || it.scheme != "content" || it.encodedAuthority != "com.android.externalstorage.documents"
                }) {
                message = if (batch) "Choose the signed sheet, image, audio and video together from device storage. Choose the owner key separately."
                    else "Choose exactly three separate local originals, without the lesson sheet or key."
            } else {
                // Capture only URIs. Review authenticates the sheet first.
                files.forEach(protect)
                selected = if (batch) files.toList() else listOf(sheet) + files
                group = batch
                matchMedia = true
                message = ""
            }
        }
    }

    fun choose(index: Int) {
        if (index !in 0..pickRepair || active != null || review != null || picking != -1 ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        if (selectPurpose()==null) return
        picking = index
        try {
            if (index == pickSet || index == pickMedia || index == pickRepair) originals.launch(arrayOf("*/*"))
            else picker.launch(arrayOf("*/*"))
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
                message = "All 16 steps verified. ${checked.detail}"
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

    fun reviewPaused(address: NexusCreatorResume.Address, restore: NexusCreatorResume.Recovery? = null) {
        if (restore != null && (repair != restore || !restore.ready || restore.witness?.address != address)) return
        if (active != null || picking != -1 || review != null || address != paused ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val purpose=selectPurpose() as? NexusCreatorAdvance.Private ?: return
        val signal = CancellationSignal()
        active = signal
        message = "Checking the saved lesson set, current permission and signed progress…"
        scope.launch {
            try {
                val checked = withContext(Dispatchers.IO) {
                    NexusImprovementCampaign.checkCreatorPurpose(app,purpose)
                    NexusCreatorTraining.reviewPausedCreator(app, address, signal, restore).also {
                        NexusImprovementCampaign.checkCreatorPurpose(app,purpose,it.pin)
                    }
                }
                signal.throwIfCanceled()
                require(checked.resuming?.address == address && permits(purpose) && paused == address)
                checked.documents.forEach(protect)
                repair = null
                review = checked
                message = ""
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: LinkageError) { message = "The native Creator runtime could not load." }
            catch (failure: Exception) {
                message = when {
                    signal.isCanceled -> "Stopped checking. No learning was started."
                    failure is NexusCreatorResume.MissingAccess -> {
                        repair = failure.recovery
                        ""
                    }
                    failure is NexusCreatorLessonSet.Problem || failure is NexusCreatorSpans.StorageUnavailable ->
                        checkNotNull(failure.message)
                    else -> "Could not verify this selection and its saved progress. Restore the original documents and edition before resuming."
                }
                refresh++
            } finally {
                signal.cancel()
                if (active === signal) active = null
            }
        }
    }

    fun run(approved: NexusCreatorForeground.Review?) {
        val purpose=selectedPurpose ?: return
        if (!permits(purpose) || approved!=null && purpose is NexusCreatorAdvance.Offer) return
        val resumed = approved?.takeIf { it.resuming != null }
        if (resumed != null && (resumed.resuming?.address != paused || purpose !is NexusCreatorAdvance.Private)) return
        val personal = approved?.personal
        if (personal != null && (host !is NexusExecutableLearningActivity || purpose !is NexusCreatorAdvance.Private)) return
        val files = if (approved != null && (resumed != null || personal != null)) approved.documents else selected.filterNotNull()
        if (files.size != (if(personal==null)4 else NexusCreatorPersonalLesson.COUNT)) return
        val typed = resumed?.owner ?: owner
        val key = if (resumed != null) null else trusted
        val batch = group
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
                        NexusImprovementCampaign.checkCreatorPurpose(app,purpose)
                        val fingerprint = NexusCreatorLessonSet.owner(app, key, typed, files, signal)
                        val ordered = if (batch) NexusCreatorLessonSet.ordered(app, files, signal) else files
                        val checked=NexusCreatorForeground.inspect(app, ordered, fingerprint, signal, matchSelection)
                        NexusImprovementCampaign.checkCreatorPurpose(app,purpose,checked.pin)
                        checked to NexusCreatorStudy.latest(app)
                    }
                    signal.throwIfCanceled()
                    require(permits(purpose))
                    latest = retained
                    if (matchSelection) {
                        selected = checked.documents
                        matchMedia = false
                        group = false
                    }
                    if (retained?.matches(checked.pin) == true) {
                        message = "These lessons already have a completed checkpoint. Reopen it instead of submitting another run."
                    } else {
                        review = checked
                        message = ""
                    }
                } else {
                    val status = withContext(Dispatchers.IO) {
                        require(approved.documents==files)
                        if(personal==null) {
                            val fingerprint=NexusCreatorLessonSet.owner(app,key,typed,files,signal)
                            require(approved.owner==fingerprint)
                        } else NexusCreatorPersonalPermit.requireOrigin(app,personal.recipe)
                        val intake = approved.start(signal,remember=host is NexusExecutableLearningActivity,purpose=purpose)
                        val result = NexusCreatorTraining.runFull(app, intake, signal) { label ->
                            scope.launch { if (active === signal && !signal.isCanceled) message = label }
                        }
                        signal.throwIfCanceled()
                        require(result.get("profile") == "E09" && result.get("job") == approved.pin.job &&
                            result.get("approvalBinding") == approved.pin.binding && result.get("packageCreated") == false &&
                            result.get("qualityVerified") == false && result.get("accepted") == false)
                        val step = result.get("step") as Int
                        require(step in 4..16 && step % 4 == 0 && result.get("complete") == (step == 16))
                        val detail = if (step < 16) "Paused at step $step of 16. Review the same lessons to resume."
                        else {
                            intake.retained(app, result, signal)
                            "All 16 steps saved and verified. Check the saved study to see whether File Creator is ready for requests."
                        }
                        detail to (step == 16)
                    }
                    signal.throwIfCanceled()
                    message = status.first
                    if (status.second || host is NexusExecutableLearningActivity) {
                        clearDraft()
                        another = false
                    }
                    if (status.second) onAcquired()
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: LinkageError) {
                message = "The native Creator runtime could not load."
            } catch (failure: Exception) {
                message = when {
                    signal.isCanceled -> "Stopped. Review the same inputs to resume."
                    failure is NexusCreatorSpans.StorageUnavailable || failure is NexusCreatorLessonSet.Problem -> checkNotNull(failure.message)
                    approved == null -> "Check the trusted owner key, current permission and the original files that came with this sheet."
                    else -> "Could not verify or advance Creator. Restore the exact files and check permission before resuming."
                }
            } finally {
                signal.cancel()
                if (active === signal) active = null
                // The journal can commit before a later preparation or read fails.
                if (approved != null || review==null) refresh++
            }
        }
    }

    fun approveNext(approved:NexusCreatorForeground.Review,offer:NexusCreatorAdvance.Offer,
                    signedCases:List<NexusCreatorAdvance.Case>){
        if(active!=null||review!==approved||approved.resuming!=null||approved.personal!=null||!permits(offer)||picking != -1||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))return
        val documents=selected.filterNotNull()
        val typed=owner
        val key=trusted
        if(signedCases!=cases.cases())return
        val signal=CancellationSignal()
        active=signal
        message="Checking the next lessons, comparison and private storage limit…"
        scope.launch {
            try {
                message=withContext(Dispatchers.IO){
                    val fingerprint=NexusCreatorLessonSet.owner(app,key,typed,documents,signal)
                    require(approved.owner==fingerprint&&documents==approved.documents)
                    NexusImprovementCampaign.approveCreator(app,offer,approved,signedCases,signal)
                }
                review=null
                clearDraft()
            } catch(cancel:CancellationException){throw cancel}
            catch(_:LinkageError){message="The native Creator runtime is unavailable."}
            catch(failure:Exception){
                message=when {
                    signal.isCanceled -> "Stopped. Check the campaign for any saved approval."
                    failure is NexusCreatorAdvance.CaseConflict -> {
                        cases.revise(failure)
                        "Change "+cases.label(failure.slot)+" and check it again. Your other cases are still here."
                    }
                    failure is NexusCreatorLessonSet.Problem || failure is NexusCreatorSpans.StorageUnavailable ->
                        checkNotNull(failure.message)
                    else -> "Check the pending trial and lesson permissions in Advanced options → Improvement campaign."
                }
            } finally {
                signal.cancel()
                if(active===signal)active=null
                refresh++
            }
        }
    }

    val personalPurpose=selectedPurpose as? NexusCreatorAdvance.Private
    if (host is NexusExecutableLearningActivity && personalPurpose!=null && authoring && active==null && review==null) {
        NexusCreatorPersonalUi(host,protect,close={clearDraft();message="";refresh++}) { approved ->
            clearDraft()
            selectedPurpose=personalPurpose
            review=approved
            message=""
        }
        return
    }
    val current = review
    val now=checkedPurpose
    val chosen=selectedPurpose
    val free = active == null && picking == -1
    val picked = selected.none { it == null }
    val hasKey = trusted != null || NexusCorpusProtocol.sha.matches(owner) && owner.any { it != '0' }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (message.isNotBlank()) Text(message)
        if (active != null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            OutlinedButton(onClick = { active?.cancel() }) { Text("Stop") }
        } else if (now==null) {
            if(purposeProblem.isEmpty()){
                Text("Checking Creator permissions…")
                LinearProgressIndicator(Modifier.fillMaxWidth())
            }else{
                Text(purposeProblem)
                if(host is NexusExecutableLearningActivity)
                    Text("On this screen, open Advanced options → Improvement campaign.",style=MaterialTheme.typography.bodySmall)
                OutlinedButton(enabled=free,onClick={refresh++}) { Text("Check again") }
                if(chosen!=null)TextButton(enabled=free,onClick={clearSelection()}) { Text("Clear selection") }
            }
        } else if ((chosen!=null && chosen!=now) || (current!=null && chosen==null)) {
            Text("The campaign changed. These files can’t be used for a different request.")
            Button(enabled=free,onClick={clearSelection()}) { Text("Clear selection and start over") }
        } else if (current == null) {
            val empty = selected.all { it == null } && owner.isEmpty() && trusted == null
            if (empty && now is NexusCreatorAdvance.Private) paused?.let { address ->
                val request = repair
                if (request != null && request.witness?.address == address) {
                    NexusCreatorRestoreUi(request, free, pick = { choose(pickRepair) },
                        restore = { reviewPaused(address, request) }, cancel = { repair = null; message = "" })
                    return@Column
                }
                Button(enabled = free, onClick = { reviewPaused(address) }, modifier = Modifier.fillMaxWidth()) {
                    Text("Review paused Creator lessons")
                }
                Text("Checks the same originals on this phone. No learning until you approve.",
                    style = MaterialTheme.typography.bodySmall)
            }
            latest?.let { saved ->
                OutlinedButton(enabled = free, onClick = { reopen(saved) }) { Text("Check saved Creator study") }
                if (needsWriting && host !is NexusExecutableLearningActivity) Button(enabled = free, onClick = {
                    host.startActivity(NexusExecutableLearningActivity.intent(host, "E07")
                        .putExtra("project", (host as? android.app.Activity)?.intent?.getStringExtra("project")))
                }) { Text("Prepare Writing for production") }
            }
            if (unavailable) {
                Text("Creator learning history is unavailable. Check it before starting a new run.")
                OutlinedButton(enabled = free, onClick = { refresh++ }) { Text("Refresh history") }
            }
            if (empty && !another && now is NexusCreatorAdvance.Private && (latest != null || paused != null)) {
                TextButton(enabled = free, onClick = { another = true }) {
                    Text(if (paused == null) "Choose new lessons" else "Choose files again")
                }
                return@Column
            }
            if (host is NexusExecutableLearningActivity && now is NexusCreatorAdvance.Private && empty) {
                if (!imported) {
                    Text("Set up Creator learning",style=MaterialTheme.typography.titleMedium)
                    Text("Use the signed lesson set prepared for this run. Reviewing files does not start learning or approve a production edition.")
                    Button(enabled=free && !unavailable,onClick={
                        if(selectPurpose()==now){imported=true;message=""}
                    },modifier=Modifier.fillMaxWidth()) {
                        Text("Use signed Creator lessons")
                    }
                    TextButton(enabled=free,onClick={showMotionStudy=!showMotionStudy}){
                        Text(if(showMotionStudy)"Hide optional motion study" else "Optional digital motion study")
                    }
                    if(showMotionStudy){
                        Text("This separate exercise uses four digital frames and a stereo WAV you can use. It is not required for other Knowledge types and cannot approve a production edition.",
                            style=MaterialTheme.typography.bodySmall)
                        OutlinedButton(enabled=free && !unavailable,onClick={
                            if(selectPurpose()==now){authoring=true;message=""}
                        }){Text("Set up motion study")}
                    }
                    return@Column
                }
                TextButton(enabled=free,onClick={ clearDraft();message="" }) { Text("‹  Learning choices") }
            }
            if(now is NexusCreatorAdvance.Trial)Text(if(now.job==null)
                "Trial "+now.round+" needs new signed lessons. Personal motion stays outside campaigns."
                else "Trial "+now.round+" is in progress. Choose the exact approved lessons to resume.")
            if(now is NexusCreatorAdvance.Offer)Text("For trial "+now.round+", choose fresh lessons. They can start only after independent review, activation and a regression check of this trial.")
            Text("Choose the signed Creator lesson sheet and its matching image, audio and video observations. The sheet includes text and geometry.", style = MaterialTheme.typography.bodyMedium)
            if (!manual) {
                if (!picked) Button(enabled = free, modifier = Modifier.fillMaxWidth(), onClick = { choose(pickSet) }) {
                    Text("Choose four lesson files")
                } else OutlinedButton(enabled = free, modifier = Modifier.fillMaxWidth(), onClick = { choose(pickSet) }) {
                    Text("Four files selected · Change")
                }
            } else {
                val labels = listOf("signed lesson sheet", "image", "audio", "video")
                labels.forEachIndexed { index, role ->
                    if (index == 0 || !matchMedia) OutlinedButton(enabled = free, onClick = { choose(index) }) {
                        Text((if (selected[index] == null) "Choose " else "Change ") + role)
                    }
                    if (index == 0 && selected.first() != null) {
                        OutlinedButton(enabled = free, onClick = { choose(pickMedia) }) {
                            Text(if (matchMedia) "Change all three observations" else "Choose all three observations together")
                        }
                    }
                }
                if (matchMedia) TextButton(enabled = free, onClick = {
                    selected = listOf(selected.first(), null, null, null)
                    matchMedia = false
                }) { Text("Choose each observation separately") }
            }
            TextButton(enabled = free, onClick = {
                if (group) {
                    selected = List(4) { null }
                    group = false
                    matchMedia = false
                }
                manual = !manual
                message = ""
            }) { Text(when {
                manual -> "Choose all four together"
                group -> "Replace with individual files"
                else -> "Choose files separately"
            }) }
            if (picked) {
                Text("Use the owner’s public key or fingerprint from a separate, trusted source. Never choose a private key.",
                    style = MaterialTheme.typography.bodySmall)
                if (paste) OutlinedTextField(value = owner, onValueChange = { value ->
                    val normalized = value.trim().lowercase(java.util.Locale.ROOT)
                    owner = normalized.takeIf { it.length <= 64 && it.all { c -> c in "0123456789abcdef" } }.orEmpty()
                    message = ""
                }, enabled = free, singleLine = true, modifier = Modifier.fillMaxWidth(),
                    label = { Text("Owner fingerprint · SHA-256") })
                else OutlinedButton(enabled = free, modifier = Modifier.fillMaxWidth(), onClick = { choose(pickOwner) }) {
                    Text(if (trusted == null) "Choose trusted public key or fingerprint" else "Owner file selected · Change")
                }
                TextButton(enabled = free, onClick = {
                    paste = !paste
                    owner = ""
                    trusted = null
                    message = ""
                }) { Text(if (paste) "Use a public key file" else "Paste fingerprint instead") }
                if (hasKey) Button(enabled = free && !unavailable, modifier = Modifier.fillMaxWidth(),
                    onClick = { run(null) }) { Text("Review lessons") }
            }
            if (!empty) TextButton(enabled=free,onClick={clearSelection()}) { Text("Clear selection") }
            TextButton(enabled = free, onClick = { details = !details }) {
                Text(if (details) "Hide file details" else "Which files work?")
            }
            if (details) Text("This path uses an independently signed eight-lesson Creator sheet, not a finished .asterion file. Its observations must match the signed originals exactly: channel-first little-endian 32-bit samples from −1 to 1 (image 4 × 8 × 8, audio 2 × 256, video 4 × 4 × 8 × 8). Compressed media cannot replace them. The separate public key is P-256 DER or PEM, or use its 64-character fingerprint.", style = MaterialTheme.typography.bodySmall)
        } else {
            val kind = NexusAstraExecutables.knowledge.getValue(current.pin.derivative)
            Text("Eight verified lessons · $kind", style = MaterialTheme.typography.titleMedium)
            if(current.personal!=null) {
                val saved=current.personal.recipe
                Text(saved.marker+" · "+saved.instruction)
                Text(saved.image+" · "+saved.motion+" · "+saved.sound)
                Text(saved.basis.description+" · "+saved.fps+" fps · "+saved.audioMs+" ms into the recording",
                    style=MaterialTheme.typography.bodySmall)
                Text("Your phone verified the marks, recording and notes. The separate reserve stays excluded.")
            } else Text("The owner’s signature and all 13 source fingerprints match.", style = MaterialTheme.typography.bodyMedium)
            if (current.pin.derivative == "K06") Text("Motion covers digital animation only, not physical measurements.")
            Text("Signed limits: " + current.approval.limits)
            Text("Private storage: up to " + NexusCreatorSpans.label(current.approval.maximumStorageBytes) +
                ". Permission ends " + DateFormat.getDateTimeInstance().format(Date(current.approval.end)) +
                ". This is not a training time estimate.", style = MaterialTheme.typography.bodySmall)
            TextButton(onClick = { details = !details }) { Text(if (details) "Hide evidence" else "Review fingerprints and exclusions") }
            if (details) SelectionContainer {
                Text(buildString {
                    append("Owner: ").append(current.owner)
                    append("\nSelection: ").append(current.approval.scopeSha)
                    append("\nExcluded sources: ").append(current.approval.heldCount)
                    if(chosen is NexusCreatorAdvance.Offer){
                        append("\nParent: ").append(chosen.candidate)
                        append("\nComparison: ").append(chosen.comparison)
                    }
                    NexusCreatorIntake.media.forEach { role ->
                        append("\n").append(role).append(": ").append(current.approval.roots.getValue(role))
                    }
                }, style = MaterialTheme.typography.bodySmall)
            }
            val offer=chosen as? NexusCreatorAdvance.Offer
            val trial=chosen as? NexusCreatorAdvance.Trial
            val resume = current.resuming
            if ((current.personal!=null || resume!=null) && chosen !is NexusCreatorAdvance.Private ||
                resume != null && resume.address != paused) {
                Text("The saved request changed. Return to the current Creator selection before continuing.")
            } else if (offer == null) {
                if (resume != null) Text(when (resume.step) {
                    0 -> "Request verified. No completed learning steps yet."
                    16 -> "All 16 steps verified. Finish saving without repeating the training."
                    else -> "${resume.step} of 16 steps verified. Continue from this checkpoint."
                })
                Text("Learn on this phone in 16 steps, saving every four. Lessons, observations and progress stay private. Preparing requests needs Writing later. This does not certify quality or publish a file.")
                if(trial!=null)Text("Improvement trial "+trial.round+". "+if(trial.charging)
                    "This campaign can resume the same approved lessons while charging."
                    else "Continue learning in the foreground.")
                else if (host is NexusExecutableLearningActivity && resume == null)
                    Text(if(current.personal!=null)"Only you can resume this lesson. It can’t start a background campaign."
                        else "Nexus remembers document fingerprints for manual resume. A background campaign needs separate approval.",
                        style = MaterialTheme.typography.bodySmall)
                Button(onClick = { run(current) }, modifier = Modifier.fillMaxWidth()) {
                    Text(when (resume?.step) {
                        null -> when {
                            current.personal!=null -> "Start learning"
                            trial!=null -> if(trial.job==null)"Approve and start trial" else "Resume approved trial"
                            else -> "Approve and start or resume"
                        }
                        16 -> "Finish saving this study"
                        else -> "Approve and resume"
                    })
                }
            } else {
                Text("Prepare trial ${offer.round}",style=MaterialTheme.typography.titleMedium)
                Text("The current trial must pass all seven proposal checks, downstream comparison, activation and matched monitoring. Its cases and Illustration controls stay fixed.")
                Text("Add four new development cases. Your answers are not independent review evidence.")
                NexusCreatorFollowUpEditor(cases){entries->approveNext(current,offer,entries)}
            }
            OutlinedButton(onClick = { review = null }) { Text(if (resume==null&&current.personal==null) "Edit inputs" else "Back to Creator") }
        }
    }
}
