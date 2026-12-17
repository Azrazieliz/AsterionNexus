package com.asterion.nexus

import android.app.Activity
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.text.format.Formatter
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.NumberFormat

internal object NexusWholeLibraryReviewPresentation {
    fun supported(profile:String,project:String?,
                  scopeReady:(String)->Boolean=NexusWholeLibraryApproval::available,
                  driverReady:(String)->Boolean=NexusWholeLibraryLearningDriver::available):Boolean =
        project.isNullOrEmpty() && NexusLibraryLearningApproval.supports(profile) &&
            scopeReady(profile) && driverReady(profile)

    fun completedComponent(run:NexusWholeLibraryLearningController.Snapshot,approvalSha256:String,eligibleCount:Long):Boolean =
        run.phase==NexusWholeLibraryLearningController.Phase.COMPLETE &&
            run.approvalSha256==approvalSha256 && eligibleCount>0 &&
            run.eligibleOriginals==eligibleCount && run.verifiedOriginals==eligibleCount

    /** No manual parameter and no input count/file-size cap. The retained
     * learning allowance is derived from actual spendable device storage,
     * leaving half the unreserved space for reads and other work. */
    fun allowance(spendable:Long,pending:Long?=null):Long? {
        pending?.takeIf { it in NexusCreatorSpans.MIN_BYTES..spendable && it<=NexusCreatorSpans.STORAGE_LIMIT }
            ?.let { return it }
        val maximum=minOf(spendable.coerceAtLeast(0L)/2,NexusCreatorSpans.STORAGE_LIMIT)
        return maximum.takeIf { it>=NexusCreatorSpans.MIN_BYTES }
    }
}

private enum class LibraryReviewWork { OPEN, INVENTORY, APPROVE, WITHDRAW }

@Composable
internal fun NexusWholeLibraryReviewPage(
    host:Activity,profile:String,onFullVisualLesson:()->Unit,onExit:()->Unit
) {
    val app=host.applicationContext
    val owner=LocalLifecycleOwner.current.lifecycle
    val scope=rememberCoroutineScope()
    val controller=remember(profile,app,scope) { NexusWholeLibraryLearningController(app,profile,scope) }
    val run by controller.state.collectAsState()
    val approvalApi=NexusWholeLibraryApproval
    val counts=remember(profile) { MutableStateFlow(0L) }
    val reviewed by counts.collectAsState()
    val number=remember { NumberFormat.getIntegerInstance() }
    var resumed by remember(owner) { mutableStateOf(owner.currentState.isAtLeast(Lifecycle.State.RESUMED)) }
    var operation by remember(profile) { mutableStateOf<LibraryReviewWork?>(null) }
    var signal by remember(profile) { mutableStateOf<CancellationSignal?>(null) }
    var worker by remember(profile) { mutableStateOf<Job?>(null) }
    var promptOwnsFocus by remember(profile) { mutableStateOf(false) }
    var opened by remember(profile) { mutableStateOf(false) }
    var review by remember(profile) { mutableStateOf<NexusWholeLibraryApproval.LibraryReview?>(null) }
    var approvals by remember(profile) { mutableStateOf(emptyList<NexusWholeLibraryApproval.LibraryApproval>()) }
    var selected by rememberSaveable(profile) { mutableStateOf<String?>(null) }
    var message by remember(profile) { mutableStateOf<String?>(null) }
    var confirmWithdraw by remember(profile) { mutableStateOf<String?>(null) }
    var showSaved by rememberSaveable(profile) { mutableStateOf(false) }
    val current=approvals.firstOrNull { it.approvalSha256==selected }
    val available=NexusWholeLibraryReviewPresentation.supported(profile,null)
    val running=run.isWorking
    val canAct=available && resumed && operation==null && !running

    fun close() {
        signal?.cancel()
        controller.pause()
        onExit()
    }

    DisposableEffect(owner,controller) {
        controller.foreground(owner.currentState.isAtLeast(Lifecycle.State.RESUMED))
        val observer=LifecycleEventObserver { _,event ->
            when(event) {
                Lifecycle.Event.ON_RESUME -> {
                    resumed=true
                    controller.foreground(true)
                }
                Lifecycle.Event.ON_PAUSE,Lifecycle.Event.ON_STOP -> {
                    resumed=false
                    controller.foreground(false)
                    // The owner credential prompt can temporarily cover this
                    // Activity. Only that explicit authorization action stays open.
                    if(!promptOwnsFocus)signal?.cancel()
                }
                else -> Unit
            }
        }
        owner.addObserver(observer)
        onDispose {
            owner.removeObserver(observer)
            signal?.cancel()
            worker?.cancel()
            controller.close()
        }
    }

    BackHandler { close() }

    fun action(kind:LibraryReviewWork,body:suspend (CancellationSignal)->Unit) {
        if(!available||!resumed||operation!=null||controller.state.value.isWorking)return
        val stop=CancellationSignal()
        signal=stop
        operation=kind
        message=null
        worker=scope.launch {
            try {
                body(stop)
            } catch(_:OperationCanceledException) {
                if(resumed && (kind==LibraryReviewWork.OPEN||kind==LibraryReviewWork.INVENTORY))
                    message="Library review paused. Continue from the saved progress."
            } catch(canceled:CancellationException) {
                throw canceled
            } catch(problem:NexusLibraryLearningApproval.Unavailable) {
                message=problem.message
            } catch(_:Exception) {
                message=when(kind) {
                    LibraryReviewWork.APPROVE -> "Couldn't save the phone approval. No learning was started."
                    LibraryReviewWork.WITHDRAW -> "Couldn't withdraw this permission. Try again after learning pauses."
                    else -> "Couldn't review Library. Your originals and saved approvals were not changed."
                }
            } finally {
                if(signal===stop) {
                    operation=null
                    signal=null
                    worker=null
                    promptOwnsFocus=false
                }
            }
        }
    }

    suspend fun collectLocalRoster(stop:CancellationSignal):NexusWholeLibraryApproval.LibraryReview =
        withContext(Dispatchers.IO) {
            stop.throwIfCanceled()
            val spendable=NexusPhoneBudget.spendable(app.noBackupFilesDir)
            val pending=approvalApi.resumableReviewBudget(app,profile,stop)
            val maximum=NexusWholeLibraryReviewPresentation.allowance(spendable,pending)
                ?:throw NexusLibraryLearningApproval.Unavailable("Free some phone space to prepare Library learning.")
            approvalApi.reviewLibrary(app,profile,maximum,stop) { counts.value=it }
        }

    fun prepare() {
        action(LibraryReviewWork.INVENTORY) { stop ->
            counts.value=0L
            val exact=collectLocalRoster(stop)
            stop.throwIfCanceled()
            review=exact
        }
    }

    LaunchedEffect(profile,resumed,available) {
        if(!available||!resumed||opened||operation!=null)return@LaunchedEffect
        opened=true
        action(LibraryReviewWork.OPEN) { stop ->
            val saved=withContext(Dispatchers.IO) { approvalApi.activeLibrary(app,profile,stop) }
            stop.throwIfCanceled()
            approvals=saved
            val match=saved.firstOrNull { it.approvalSha256==selected } ?: saved.firstOrNull()
            if(match!=null) {
                selected=match.approvalSha256
                controller.inspect(match.approvalSha256)
            } else {
                val exact=collectLocalRoster(stop)
                stop.throwIfCanceled()
                review=exact
            }
        }
    }

    fun approveAndStart(shown:NexusWholeLibraryApproval.LibraryReview) {
        action(LibraryReviewWork.APPROVE) { stop ->
            val approval=approvalApi.approveLibrary(host,shown,stop) {
                promptOwnsFocus=true
            }
            stop.throwIfCanceled()
            approvals=listOf(approval)+approvals.filterNot { it.approvalSha256==approval.approvalSha256 }
            selected=approval.approvalSha256
            review=null
            // This is the exact affirmative action below, not an automatic
            // resume on opening the page or merely a saved consent receipt.
            // Controller owns foreground deferral across the credential prompt.
            if(!controller.start(approval.approvalSha256))
                message="Library permission was saved. Tap Start learning to begin."
        }
    }

    fun forgetPermission(exact:String) {
        action(LibraryReviewWork.WITHDRAW) { stop ->
            withContext(Dispatchers.IO) { approvalApi.revokeLibrary(app,exact,stop) }
            stop.throwIfCanceled()
            approvals=approvals.filterNot { it.approvalSha256==exact }
            if(selected==exact) {
                selected=approvals.firstOrNull()?.approvalSha256
                selected?.let { controller.inspect(it) }
            }
            message="Library permission withdrawn. Saved work and originals were kept."
        }
    }

    @Composable fun Status(text:String) {
        Text(text,Modifier.semantics { liveRegion=LiveRegionMode.Polite },style=MaterialTheme.typography.bodyMedium)
    }

    @Composable fun Explain(omitted:NexusWholeLibraryWire.Omissions) {
        if(omitted.total>0) {
            val categories=listOf(omitted.duplicates to "duplicate copies",
                omitted.cloudOnly to "cloud-only entries",omitted.generatedOrUnpublished to "generated or unfinished entries",
                omitted.unsupported to "other formats or invalid file sizes",omitted.unavailable to "originals not saved locally")
                .filter { it.first>0 }
            Text("Not included: "+categories.joinToString(", ") { (n,label) -> number.format(n)+" "+label }+".",
                style=MaterialTheme.typography.bodyMedium)
        }
    }

    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)) {
            TextButton(onClick=::close) { Text("‹  Learn") }
            Text("Train from Library",Modifier.semantics { heading() },style=MaterialTheme.typography.headlineSmall)
            if(!available) {
                Text("This installation doesn't support whole-Library learning.")
                return@Column
            }
            Text("Use the eligible PNG and JPEG originals already saved in Library. Nexus keeps the originals on this phone and learns from detail at their original resolution.")
            val shown=review
            when(operation) {
                LibraryReviewWork.OPEN,LibraryReviewWork.INVENTORY -> {
                    Status(if(reviewed>0L) "Checked "+number.format(reviewed)+" Library entries…" else "Checking Library…")
                    OutlinedButton(onClick={signal?.cancel()}) { Text("Pause review") }
                }
                LibraryReviewWork.APPROVE -> Status("Waiting for your phone approval…")
                LibraryReviewWork.WITHDRAW -> Status("Withdrawing this Library permission…")
                null -> Unit
            }
            message?.let { Status(it) }

            if(shown!=null) {
                Text(number.format(shown.eligibleCount)+" eligible originals",Modifier.semantics { heading() },
                    style=MaterialTheme.typography.titleLarge)
                Explain(shown.omissions)
                Text("Only the originals in this review are approved. New files are not added automatically. Nexus checks each approved original again before using it.")
                Text("Learning state can use up to "+Formatter.formatShortFileSize(app,shown.approvedStorageBytes)+
                    ". This saves private visual learning, not an activated generator. No uploads.")
                Button(onClick={approveAndStart(shown)},enabled=canAct,modifier=Modifier.fillMaxWidth()){
                    Text("Approve and start learning")
                }
                TextButton(onClick={review=null},enabled=canAct) { Text("Close review") }
            } else if(current!=null) {
                Text(number.format(current.eligibleCount)+" approved originals",Modifier.semantics { heading() },
                    style=MaterialTheme.typography.titleLarge)
                Explain(current.authority.manifest.omissions)
                if(run.approvalSha256==current.approvalSha256) {
                    if(run.verifiedOriginals>0L)
                        Status("Saved learning for "+number.format(run.verifiedOriginals)+" of "+number.format(current.eligibleCount)+" originals")
                    run.detail.takeIf { it.isNotBlank() }?.let { Status(it) }
                }
                if(running) {
                    val text=when(run.phase) {
                        NexusWholeLibraryLearningController.Phase.CHECKING -> "Cancel progress check"
                        NexusWholeLibraryLearningController.Phase.QUEUED -> "Cancel start"
                        NexusWholeLibraryLearningController.Phase.PAUSING -> "Pausing…"
                        else -> "Pause learning"
                    }
                    OutlinedButton(onClick={controller.pause()},enabled=run.phase!=NexusWholeLibraryLearningController.Phase.PAUSING) { Text(text) }
                } else if(run.approvalSha256!=current.approvalSha256||run.canResume) {
                    Button(onClick={
                        if(!controller.start(current.approvalSha256))
                            message="Couldn't start this session. Check its saved progress first."
                    },enabled=canAct,modifier=Modifier.fillMaxWidth()) {
                        Text(if(run.verifiedOriginals>0L&&run.approvalSha256==current.approvalSha256)
                            "Resume learning" else "Start learning")
                    }
                }
                if(NexusWholeLibraryReviewPresentation.completedComponent(run,current.approvalSha256,current.eligibleCount)) {
                    Text("This Library study saved a private component, not an image edition. " +
                        "The complete image lesson uses its own separately approved examples.")
                    Button(onClick=onFullVisualLesson,enabled=canAct,modifier=Modifier.fillMaxWidth()) {
                        Text("Open the complete image lesson")
                    }
                }
                TextButton(onClick={confirmWithdraw=current.approvalSha256},enabled=canAct) { Text("Withdraw permission") }
                if(approvals.size>1) {
                    TextButton(onClick={showSaved=!showSaved},enabled=canAct) {
                        Text(if(showSaved)"Hide saved approvals" else "Other saved approvals")
                    }
                    if(showSaved)approvals.filterNot { it.approvalSha256==selected }.forEach { saved ->
                        TextButton(onClick={selected=saved.approvalSha256;controller.inspect(saved.approvalSha256)},enabled=canAct) {
                            Text(number.format(saved.eligibleCount)+" originals · "+java.text.DateFormat.getDateInstance()
                                .format(java.util.Date(saved.approvedAtUtcMs)))
                        }
                    }
                }
                HorizontalDivider()
                TextButton(onClick=::prepare,enabled=canAct) { Text("Review current Library") }
            } else if(operation==null&&opened) {
                Button(onClick=::prepare,enabled=canAct,modifier=Modifier.fillMaxWidth()) { Text("Continue Library review") }
            }
        }
    }
    confirmWithdraw?.let { exact ->
        AlertDialog(onDismissRequest={confirmWithdraw=null},
            title={Text("Withdraw Library permission?")},
            text={Text("This approval will stop allowing further learning. It won't delete originals or saved checkpoints.")},
            confirmButton={TextButton(onClick={confirmWithdraw=null;forgetPermission(exact)}){Text("Withdraw")}},
            dismissButton={TextButton(onClick={confirmWithdraw=null}){Text("Keep permission")}})
    }
}
