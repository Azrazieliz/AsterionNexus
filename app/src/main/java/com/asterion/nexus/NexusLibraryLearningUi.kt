package com.asterion.nexus

import android.app.Activity
import android.content.ActivityNotFoundException
import android.os.CancellationSignal
import android.os.OperationCanceledException
import android.text.format.Formatter
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.Checkbox
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.yield
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Entry point only for implemented Library component learners. No report,
 * approval preview, or signed receipt is treated as completed learning. */
internal object NexusLibraryLearningPresentation {
    private const val PRIVATE_LIMIT = 128L shl 20

    internal data class Budget(val originals: Int, val bytes: Long)

    fun budget(spendable: Long): Budget? {
        val safe = minOf(spendable, PRIVATE_LIMIT)
        if (safe < NexusCreatorSpans.MIN_BYTES) return null
        return Budget(minOf(NexusLibraryLearningApproval.MAX_ORIGINALS,
            NexusLibraryLearningApproval.BATCH_SIZE), safe)
    }

    // The Astra workspace uses an empty ID for Independent work. Direct tool
    // entry can also omit the project extra; neither is a project grant.
    fun supports(profile: String, project: String?,
                 storedLearningAvailable: (String) -> Boolean = NexusLibraryLearningExecution::supports): Boolean =
        project.isNullOrEmpty() && NexusLibraryLearningApproval.supports(profile) && storedLearningAvailable(profile)
}

/** Direct Library entry. This discovers installed study capabilities only;
 * the existing study screen still owns exact review, approval and Start. */
@Composable
internal fun NexusLibraryTrainChoice(host: Activity, onClose: () -> Unit) {
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    var closed by remember(host, lifecycle) { mutableStateOf(false) }
    var startFailed by remember(host, lifecycle) { mutableStateOf(false) }
    var chooseCloud by remember(host, lifecycle) { mutableStateOf(false) }
    var profiles by remember(host) { mutableStateOf<List<NexusLibraryLearningApproval.Profile>?>(null) }
    DisposableEffect(host, lifecycle) { onDispose { closed = true } }
    fun close() {
        if (closed) return
        closed = true
        onClose()
    }
    fun open(option: NexusLibraryLearningApproval.Profile) {
        if (closed || host.isFinishing || host.isDestroyed ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        // Claim the foreground click before Android dispatches startActivity.
        // Another queued tap, or a stale callback from the previous route,
        // must not open a second review Activity.
        closed = true
        startFailed = false
        try {
            host.startActivity(NexusExecutableLearningActivity.libraryStudy(host, option.code))
        } catch (failure: RuntimeException) {
            if (failure !is ActivityNotFoundException && failure !is SecurityException) throw failure
            closed = false
            startFailed = true
            return
        }
        onClose()
    }
    LaunchedEffect(host) {
        profiles = withContext(Dispatchers.IO) {
            NexusLibraryLearningApproval.Profile.entries.filter { option ->
                NexusLibraryLearningPresentation.supports(option.code, null)
            }
        }
    }
    if (chooseCloud) {
        NexusLibraryNativeTrainingChoice(host, "", ::close)
        return
    }
    AlertDialog(
        onDismissRequest = ::close,
        title = { Text("Train from Library") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = {
                    if (!closed && !host.isFinishing && !host.isDestroyed &&
                        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) chooseCloud = true
                }, enabled = !closed, modifier = Modifier.fillMaxWidth()) { Text("Train from TeraBox") }
                Text("Study originals already on this phone", style = MaterialTheme.typography.titleSmall)
                Text("Cloud-only originals aren’t supported by this on-device study. Use Train from TeraBox if your originals are in the cloud.")
                if (startFailed) Text("Couldn’t open this review. Try again.")
                val ready = profiles
                when {
                    ready == null -> Text("Checking available tools…")
                    ready.isEmpty() -> Text("No Library training tools are available on this installation.")
                    else -> ready.forEach { option ->
                        OutlinedButton(
                            onClick = { open(option) },
                            enabled = !closed,
                            modifier = Modifier.fillMaxWidth()
                        ) { Text(option.label) }
                    }
                }
            }
        },
        confirmButton = { TextButton(onClick = ::close) { Text("Cancel") } }
    )
}

/** Keeps the existing single-study form reachable without enrolling anything. */
@Composable
internal fun NexusLibraryLearningEntry(onOpen: () -> Unit) {
    OutlinedButton(onClick = onOpen, modifier = Modifier.fillMaxWidth()) {
        Text("Study Library originals already on this phone")
    }
}

/** Unsigned review metadata only. An Activity recreation keeps the exact
 * older page and checkbox edits, not a loaded approval, start request, native
 * progress or a live operation. Process death requires another fresh review. */
internal class NexusLibraryLearningDraft:ViewModel() {
    val review=mutableStateOf<NexusLibraryLearningApproval.Review?>(null)
    val excluded=mutableStateOf<Set<Long>>(emptySet())
    val unreadable=mutableStateOf<Pair<String,Long>?>(null)
    private val olderPageState=mutableStateOf<NexusLibraryReviewCursor?>(null)
    val olderPage get()=olderPageState.value

    /** Called only after approval is durably reopened. A response for an
     * overtaken review must not replace the current page or its checkbox edits. */
    fun approvalSaved(visible:NexusLibraryLearningApproval.Review) {
        if(review.value!==visible)return
        olderPageState.value=visible.nextOlderPage()
        clearReview()
    }

    fun clearOlderPage(expected:NexusLibraryReviewCursor?=olderPage) {
        if(olderPageState.value===expected)olderPageState.value=null
    }

    /** A dismissed/restarted review or repeated stale callback cannot
     * publish into some other page. Never inherit teaching selections. */
    fun openedOlderPage(expected:NexusLibraryReviewCursor,opened:NexusLibraryLearningApproval.Review):Boolean {
        if(review.value!=null||olderPageState.value!==expected)return false
        require(opened.profile.code==expected.profile && opened.nameContains==expected.filter &&
            opened.maximumOriginals==expected.maximumOriginals && opened.approvedStorageBytes==expected.storageBytes &&
            opened.registryRevision==expected.registryRevision && opened.beforeLocationId==expected.beforeLocationId &&
            opened.previousApproval==null)
        excluded.value=emptySet()
        review.value=opened
        return true
    }

    fun clearReview() {
        review.value=null
        excluded.value=emptySet()
    }

    fun clear() {
        clearReview()
        clearOlderPage()
        unreadable.value=null
    }

    companion object {
        internal fun forProfile(owner:ViewModelStoreOwner,profile:String):NexusLibraryLearningDraft {
            require(NexusLibraryLearningApproval.supports(profile))
            return ViewModelProvider(owner)["nexus-library-review:$profile",NexusLibraryLearningDraft::class.java]
        }
    }
}

@Composable
internal fun NexusLibraryLearningPage(
    host: ComponentActivity, profile: String, onTrainFromTeraBox: () -> Unit, onExit: () -> Unit
) {
    val app = host.applicationContext
    val mode = NexusLibraryLearningApproval.Profile.parse(profile)
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val reads = remember(profile) { arrayOfNulls<CancellationSignal>(2) }
    val draft=remember(host,profile){NexusLibraryLearningDraft.forProfile(host,profile)}
    var review by draft.review
    var excluded by draft.excluded
    var unreadable by draft.unreadable
    var approvals by remember(profile) { mutableStateOf<List<NexusLibraryLearningApproval.Approval>?>(null) }
    var unverifiedApprovals by remember(profile) { mutableIntStateOf(0) }
    var selected by rememberSaveable(profile) { mutableStateOf<String?>(null) }
    var signal by remember(profile) { mutableStateOf<CancellationSignal?>(null) }
    var busyText by remember(profile) { mutableStateOf("") }
    var notice by remember(profile) { mutableStateOf<String?>(null) }
    var loadError by remember(profile) { mutableStateOf(false) }
    var refreshVersion by remember(profile) { mutableIntStateOf(0) }
    var resumed by remember(lifecycle) {
        mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
    }
    var withdraw by remember(profile) { mutableStateOf<String?>(null) }
    var requestedStart by remember(profile) { mutableStateOf<String?>(null) }
    var running by remember(profile) { mutableStateOf<CancellationSignal?>(null) }
    var runJob by remember(profile) { mutableStateOf<Job?>(null) }
    var runStatus by remember(profile) { mutableStateOf("") }
    var pausing by remember(profile) { mutableStateOf(false) }
    var progress by remember(profile, selected) { mutableStateOf<NexusLibraryLearningExecution.Checkpoint?>(null) }
    var progressError by remember(profile, selected) { mutableStateOf(false) }
    var progressLoaded by remember(profile, selected) { mutableStateOf(false) }
    val idle = signal == null && running == null
    val current = approvals?.firstOrNull { it.approvalSha256 == selected }

    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> resumed = true
                Lifecycle.Event.ON_PAUSE -> {
                    resumed = false
                    requestedStart = null
                    running?.cancel()
                    pausing = running != null
                    reads.forEach { it?.cancel() }
                }
                Lifecycle.Event.ON_STOP -> signal?.cancel()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            reads.forEach { it?.cancel() }
            signal?.cancel()
            running?.cancel()
        }
    }

    fun exit() {
        requestedStart = null
        running?.cancel()
        signal?.cancel()
        draft.clear()
        onExit()
    }
    BackHandler { exit() }

    LaunchedEffect(resumed, profile, refreshVersion, signal == null) {
        if (!resumed || signal != null) return@LaunchedEffect
        val read = CancellationSignal()
        reads[0] = read
        try {
            val choices = withContext(Dispatchers.IO) {
                NexusLibraryLearningApproval.active(app, profile, read)
            }
            val saved=choices.verified
            approvals = saved
            unverifiedApprovals=choices.unverified
            loadError = false
            selected=choices.keepSelection(selected)
            val automatic = requestedStart
            if (automatic != null && saved.none { it.approvalSha256 == automatic }) {
                requestedStart = null
                notice = "This approval wasn’t available to start. Refresh or review the scope again."
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: OperationCanceledException) {
            // Leaving this screen never changes a saved approval or worker.
        } catch (_: Exception) {
            loadError = true
        } finally {
            read.cancel()
            if (reads[0] === read) reads[0] = null
        }
    }

    LaunchedEffect(resumed, current?.approvalSha256, refreshVersion, idle) {
        val id = current?.approvalSha256 ?: return@LaunchedEffect
        if (!resumed || !idle) return@LaunchedEffect
        val read = CancellationSignal()
        reads[1] = read
        try {
            progress = withContext(Dispatchers.IO) { NexusLibraryLearningExecution.status(app, id, read) }
            progressError = false
            progressLoaded = true
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: OperationCanceledException) {
            // Foreground suspension leaves the last authenticated checkpoint intact.
        } catch (_: Exception) {
            progressError = true
        } finally {
            read.cancel()
            if (reads[1] === read) reads[1] = null
        }
    }

    fun pause() {
        requestedStart = null
        val work = running ?: return
        pausing = true
        work.cancel()
    }

    fun begin(id: String) {
        if (running != null || signal != null || current?.approvalSha256 != id || progress?.complete == true ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        requestedStart = null
        reads[1]?.cancel()
        val work = CancellationSignal()
        running = work
        pausing = false
        runStatus = "Checking the approved originals…"
        notice = null
        runJob = scope.launch {
            try {
                while (true) {
                    work.throwIfCanceled()
                    if (!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
                    val next = withContext(Dispatchers.IO) {
                        NexusLibraryLearningExecution.advance(app, id, work) { update ->
                            if (update.startsWith("Checking original ") || update.startsWith("Private component study · step ")) {
                                host.runOnUiThread {
                                    if (running === work && !work.isCanceled) runStatus = update
                                }
                            }
                        }
                    }
                    work.throwIfCanceled()
                    progress = next
                    if(unreadable?.first==id)unreadable=null
                    progressLoaded = true
                    progressError = false
                    runStatus = "Saved progress " + next.step + " of " + next.steps
                    if (next.complete) break
                    yield()
                }
                notice = "Private component checkpoint saved. It has not been activated for making or qualified."
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OperationCanceledException) {
                notice = "Paused. Continue from this approval when ready."
            } catch (bad: NexusLibraryLearningExecution.UnreadableOriginal) {
                unreadable=id to bad.locationId
                notice=bad.message
            } catch (unavailable: NexusLibraryLearningApproval.Unavailable) {
                notice = unavailable.message ?: "This approval no longer lets Nexus continue."
            } catch (invalid: IllegalArgumentException) {
                notice = safeLearningFailure(invalid.message)
            } catch (_: Exception) {
                notice = "Learning stopped. Saved work is kept. Review this approved group to choose which exact originals to use."
            } finally {
                if (running === work) {
                    running = null
                    runJob = null
                    pausing = false
                }
                refreshVersion++
            }
        }
    }

    LaunchedEffect(requestedStart, current?.approvalSha256, resumed, idle, loadError) {
        val id = requestedStart ?: return@LaunchedEffect
        if (resumed && idle && !loadError && current?.approvalSha256 == id) begin(id)
    }

    fun perform(label: String, failure: String, allowRunning: Boolean = false,
                action: suspend (CancellationSignal) -> Unit) {
        if (signal != null || (!allowRunning && running != null) ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val operation = CancellationSignal()
        signal = operation
        busyText = label
        notice = null
        scope.launch {
            try {
                action(operation)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (_: OperationCanceledException) {
                // A user-held pause is a durable runner command, not this UI cancellation.
            } catch (unavailable: NexusLibraryLearningApproval.Unavailable) {
                notice = unavailable.message ?: failure
            } catch (_: Exception) {
                notice = failure
            } finally {
                if (signal === operation) signal = null
                refreshVersion++
            }
        }
    }

    fun inspect(previous:NexusLibraryLearningApproval.Review?=null,newest:Boolean=false) {
        if(previous!=null && review!==previous)return
        perform("Checking local originals…", "Couldn’t review the Library. Open Library and try again.") { check ->
            val fromNewest=previous==null||newest
            if(fromNewest)draft.clearOlderPage()
            val reviewed=try{
                withContext(Dispatchers.IO) {
                    if(!fromNewest)NexusLibraryLearningApproval.older(app,checkNotNull(previous),check)
                    else {
                        val budget=NexusLibraryLearningPresentation.budget(NexusPhoneBudget.spendable(app.noBackupFilesDir))
                            ?: throw NexusLibraryLearningApproval.Unavailable("Free some phone storage and try again.")
                        NexusLibraryLearningApproval.review(app,profile,"",budget.originals,budget.bytes,check)
                    }
                }
            }catch(changed:NexusLibraryLearningApproval.CatalogueChanged){
                draft.clearOlderPage()
                throw changed
            }
            check.throwIfCanceled()
            if(previous==null || review===previous) {
                excluded=emptySet()
                review=reviewed
            }
        }
    }

    fun reviewFollowingGroup(cursor:NexusLibraryReviewCursor) {
        if(review!=null || draft.olderPage!==cursor || cursor.profile!=profile || loadError)return
        perform("Checking the next older originals…","Couldn’t open the next group. No approval was changed."){check->
            requestedStart=null
            val next=try{
                withContext(Dispatchers.IO){NexusLibraryLearningApproval.older(app,cursor,check)}
            }catch(changed:NexusLibraryLearningApproval.CatalogueChanged){
                draft.clearOlderPage(cursor)
                throw changed
            }
            check.throwIfCanceled()
            draft.openedOlderPage(cursor,next)
        }
    }

    fun reviewSameGroup(address:String) {
        if(current?.approvalSha256!=address || review!=null)return
        requestedStart=null
        perform("Checking the same approved originals…","Couldn’t review this exact group. No original was substituted."){check->
            val next=withContext(Dispatchers.IO){NexusLibraryLearningApproval.reviewApproved(app,address,check)}
            check.throwIfCanceled()
            if(selected==address && review==null) {
                val bad=unreadable?.takeIf{it.first==address}?.second
                excluded=next.entries.filter{it.pin.locationId==bad}.map{it.pin.locationId}.toSet()
                review=next
            }
        }
    }

    fun refreshReviewedGroup(previous:NexusLibraryLearningApproval.Review) {
        val address=previous.previousApproval?:return
        if(review!==previous || selected!=address || current?.approvalSha256!=address || loadError)return
        val excludedBefore=excluded
        requestedStart=null
        perform("Checking the same approved originals…","Couldn’t refresh this exact group. No original was substituted."){check->
            val next=withContext(Dispatchers.IO){NexusLibraryLearningApproval.reviewApproved(app,address,check)}
            check.throwIfCanceled()
            if(review===previous && selected==address) {
                excluded=NexusLibraryLearningApproval.refreshedGroupExclusions(previous,next,excludedBefore)
                review=next
                notice="Review refreshed. Check the selection before approving."
            }
        }
    }

    val checked = review
    val list = rememberLazyListState()
    LaunchedEffect(checked) { list.scrollToItem(0) }
    val included = checked?.entries.orEmpty().filterNot { it.pin.locationId in excluded }
    val approveEnabled = included.isNotEmpty() && idle && resumed && !loadError && approvals!=null
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding()) {
            LazyColumn(
                Modifier.weight(1f).fillMaxWidth().padding(horizontal = 18.dp),
                state = list,
                verticalArrangement = Arrangement.spacedBy(12.dp),
                contentPadding = androidx.compose.foundation.layout.PaddingValues(top = 8.dp, bottom = 24.dp)
            ) {
                item {
                    TextButton(onClick = ::exit) { Text("‹  Learning") }
                    Text(if(profile=="E06")"Study selected Library audio" else "Study selected Library images", Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
                    Text(mode.label + " · On-device copies", style = MaterialTheme.typography.titleMedium)
                    OutlinedButton(onClick = onTrainFromTeraBox, enabled = idle && resumed) {
                        Text("Train from TeraBox")
                    }
                    Text(if(profile=="E06")"Review an exact group of audio originals. This genuinely trains the existing native waveform and acoustic context component, not yet speech, singing or voice identity. Nothing is uploaded or activated automatically."
                        else "Review one small group of images already on this phone. This private study does not train on the whole Library. Nexus uses only the exact selected versions. Nothing is uploaded or activated automatically.")
                }
                item {
                    if (signal != null) Text(busyText, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                    notice?.let { Text(it, Modifier.semantics { liveRegion = LiveRegionMode.Polite }) }
                    if (loadError) {
                        Text("Saved Library approvals couldn’t be read. Learning controls are unavailable until they can be checked.")
                        TextButton(onClick = { refreshVersion++ }, enabled = idle && resumed) { Text("Refresh") }
                    } else if (approvals == null) {
                        Text("Checking saved approvals…")
                    } else {
                        if(unverifiedApprovals>0)
                            Text("Some saved approvals couldn’t be verified and can’t be used.")
                        if(selected!=null&&current==null)
                            Text("The selected approval isn’t available. Choose another verified approval or review new originals.")
                    }
                }
                if (checked == null) {
                    if (!loadError && current != null) {
                        item {
                            Title("Approved originals")
                            Text(sourceCount(current.sources.size) + " · Permission ends " +
                                java.text.DateFormat.getDateInstance().format(java.util.Date(current.expiresAtUtcMs)))
                            val saved = progress
                            if (running != null) {
                                Text(if (pausing) "Pausing at a safe boundary…" else runStatus,
                                    Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                                Text("Keep this screen open while it learns. Leaving pauses the run.")
                                OutlinedButton(onClick = ::pause, enabled = !pausing && signal == null) { Text("Pause") }
                            } else if (progressError) {
                                Text("Progress is temporarily unavailable. Last saved work is kept.")
                                TextButton(onClick = { refreshVersion++ }, enabled = idle && resumed) { Text("Refresh progress") }
                            } else if (!progressLoaded) {
                                Text("Checking the saved run…")
                            } else if (saved?.complete == true) {
                                Text("Private checkpoint saved. Not a ready-to-use generator or qualified edition.")
                            } else {
                                Text(if (saved == null) "Approved. No learning checkpoint yet."
                                    else "Saved progress " + saved.step + " of " + saved.steps)
                                Button(onClick = { begin(current.approvalSha256) }, enabled = idle && resumed) {
                                    Text(if (saved == null) "Start learning" else "Resume learning")
                                }
                            }
                            if(saved?.complete!=true)TextButton(onClick={reviewSameGroup(current.approvalSha256)},
                                enabled=idle && resumed) {
                                Text("Review this approved group")
                            }
                            TextButton(onClick = { withdraw = current.approvalSha256 }, enabled = signal == null && resumed) {
                                Text("Stop and withdraw approval")
                            }
                            HorizontalDivider(Modifier.padding(top = 8.dp))
                        }
                    }
                    val otherApprovals = if (loadError) emptyList() else approvals.orEmpty().filter {
                        it.approvalSha256 != selected
                    }
                    if (otherApprovals.isNotEmpty()) {
                        item { Title("Other saved approvals") }
                        itemsIndexed(otherApprovals, key = { _, saved -> saved.approvalSha256 }) { _, saved ->
                            TextButton(onClick = { selected = saved.approvalSha256 }, enabled = idle && resumed) {
                                Text(sourceCount(saved.sources.size) + " · Approved " +
                                    java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,
                                        java.text.DateFormat.SHORT).format(java.util.Date(saved.approvedAtUtcMs)))
                            }
                        }
                    }
                    item {
                        Title(if (current == null) "Review originals" else "Review a Library scope")
                        Text("Includes the newest eligible local " + mode.format + " originals registered in Library. "
                            + "It does not include cloud-only files, generated work, duplicates, other formats, "
                            + "files too large for this lesson, or files added after you approve. A changed or unavailable file is not replaced.")
                        Text(if(profile=="E06")"Audio is analyzed from its actual samples at a common clock, retaining exact original identity and clock. No transcript or voice identity is inferred." else "Images must be at least 8 × 8 pixels. Sampled regions must be opaque; transparent or unreadable images may stop the study. You can leave individual files out before approving.")
                        Text("This exercise helps the tool " + mode.objective + ". It saves a private component checkpoint, not a production result or qualified edition.")
                        val canReview=idle && resumed && !loadError && approvals!=null
                        val following=draft.olderPage
                        if(following!=null){
                            OutlinedButton(onClick={reviewFollowingGroup(following)},enabled=canReview){
                                Text("Review the next older originals")
                            }
                            Text("The next group needs its own approval and has a separate checkpoint.")
                        }
                        OutlinedButton(onClick = {inspect()}, enabled = canReview) {
                            Text(if(following==null)"Review local originals" else "Review from newest originals")
                        }
                    }
                } else {
                    item {
                        Title("Review the originals")
                        Text(included.size.toString() + " selected out of " + checked.count + " · " +
                            Formatter.formatShortFileSize(app, included.sumOf { it.pin.length }),
                            Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                        Text("Uncheck any file you don’t want Nexus to use. Only checked files will be approved.")
                        if(checked.previousApproval!=null) {
                            Text("This is a new review of the same original versions. The saved study and approval are unchanged.")
                            if(checked.unavailableOriginals>0)
                                Text(sourceCount(checked.unavailableOriginals)+" from the saved group can’t be reopened. No files replaced them.")
                            if(unreadable?.let{it.first==checked.previousApproval && it.second in excluded}==true)
                                Text("The file that couldn’t be read is unchecked. You can include it if you’ve restored it.")
                            TextButton(onClick={refreshReviewedGroup(checked)},
                                enabled=idle && resumed && !loadError && current?.approvalSha256==checked.previousApproval) {
                                Text("Refresh this approved group")
                            }
                        }
                        if (included.isEmpty()) Text("Include at least one original to continue.")
                        if(checked.selectionLimited || checked.beforeLocationId!=null) {
                            Text("Only the checked originals in this group will be approved.")
                            if(checked.selectionLimited)OutlinedButton(onClick={inspect(checked)},enabled=idle && resumed) {
                                Text("Browse older originals")
                            }
                            TextButton(onClick={inspect(checked,newest=true)},enabled=idle && resumed) {
                                Text("Refresh from newest originals")
                            }
                        }
                        if (excluded.isNotEmpty()) {
                            TextButton(onClick = {
                                if (signal == null && running == null && review === checked) excluded = emptySet()
                            }, enabled = idle && resumed) { Text("Include all shown") }
                        }
                        Text("Learn only from originals you have permission to use. Phone approval allows private "
                            + "component learning from your selection for up to 30 days. That is not a training time estimate.")
                    }
                    itemsIndexed(checked.entries, key = { _, row -> row.pin.locationId }) { index, row ->
                        val id = row.pin.locationId
                        val isIncluded = id !in excluded
                        Row(
                            Modifier.fillMaxWidth().toggleable(value = isIncluded, enabled = idle && resumed,
                                role = Role.Checkbox, onValueChange = { include ->
                                    if (signal == null && running == null && review === checked &&
                                        lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                                        excluded = if (include) excluded - id else excluded + id
                                    }
                                }).padding(vertical = 8.dp),
                            horizontalArrangement = Arrangement.spacedBy(12.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Checkbox(checked = isIncluded, onCheckedChange = null, enabled = idle && resumed)
                            Column(Modifier.weight(1f)) {
                                Text((index + 1).toString() + ". " + row.displayName)
                                Text(Formatter.formatShortFileSize(app, row.pin.length),
                                    style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
            }
            if (checked != null) {
                HorizontalDivider()
                Column(Modifier.fillMaxWidth().padding(horizontal = 18.dp, vertical = 6.dp),
                    verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Button(modifier = Modifier.fillMaxWidth(), enabled = approveEnabled, onClick = {
                        val selectedIds = if (review === checked) checked.entries.asSequence()
                            .filterNot { it.pin.locationId in excluded }.map { it.pin.locationId }.toSet()
                        else emptySet()
                        if (selectedIds.isNotEmpty()) perform("Waiting for phone approval…",
                            "Couldn’t confirm the run. Check saved approvals before trying again.") { check ->
                            val exact = checked.withSelected(selectedIds)
                            val approved = NexusLibraryLearningApproval.approve(host, exact, check) {
                                check.throwIfCanceled()
                                if (host.isFinishing || host.isDestroyed ||
                                    !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                                    throw OperationCanceledException()
                            }
                            selected = approved.approvalSha256
                            draft.approvalSaved(checked)
                            check.throwIfCanceled()
                            if (exact.previousApproval!=null || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                                notice = "Approval saved. Start learning when you’re ready."
                            } else {
                                requestedStart = approved.approvalSha256
                                notice = "Approval saved. Preparing to learn on this phone."
                            }
                        }
                    }) { Text(if(checked.previousApproval==null)"Approve and start learning" else "Approve revised group") }
                    TextButton(onClick = { draft.clearReview() }, enabled = idle) { Text("Cancel review") }
                }
            }
        }
    }
    withdraw?.let { id ->
        AlertDialog(
            onDismissRequest = { withdraw = null },
            title = { Text("Stop Library learning?") },
            text = { Text("This withdraws approval for the selected group. Your originals and saved private checkpoints stay on the phone.") },
            confirmButton = {
                TextButton(onClick = {
                    withdraw = null
                    perform("Withdrawing approval…", "Couldn’t confirm withdrawal. Refresh saved approvals.",
                        allowRunning = true) {
                        val advancing = runJob
                        pause()
                        // The confirmed denial must not be tied to the cancelled slice or UI signal.
                        withContext(NonCancellable) {
                            advancing?.join()
                            withContext(Dispatchers.IO) {
                                NexusLibraryLearningApproval.revoke(app, id, CancellationSignal())
                            }
                        }
                        if(selected==id)selected=null
                        notice = "Library learning approval withdrawn."
                        progress = null
                    }
                }) { Text("Stop and withdraw") }
            },
            dismissButton = { TextButton(onClick = { withdraw = null }) { Text("Keep approval") } }
        )
    }
}

private fun safeLearningFailure(reason: String?): String =
    when (reason) {
        "This visual component needs opaque image regions. No selected original was skipped." ->
            "An original has transparent sampled pixels. Review local originals and leave out the transparent file. Nothing was skipped."
        "An approved image changed during this learning slice. No file was substituted.",
        "An approved image observation changed. No sample was substituted." ->
            "An approved image changed. Review the current originals again; no substitute was used."
        else -> "Couldn’t learn from this group. Check the originals and phone storage, or review again and leave out an unsupported file."
    }

private fun sourceCount(count: Int): String = if (count == 1) "1 original" else "$count originals"

@Composable
private fun Title(text: String) {
    Text(text, Modifier.semantics { heading() }, style = MaterialTheme.typography.titleMedium)
}
