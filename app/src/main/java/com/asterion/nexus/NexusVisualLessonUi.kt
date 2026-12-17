package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.net.Uri
import android.os.CancellationSignal
import android.provider.DocumentsContract
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.asterion.nexus.NexusVisualLesson.Crop
import com.asterion.nexus.NexusVisualLesson.Frozen
import com.asterion.nexus.NexusVisualLesson.Line
import com.asterion.nexus.NexusVisualLesson.Problem
import com.asterion.nexus.NexusVisualLesson.Recipe
import com.asterion.nexus.NexusVisualLessonPermit.Approved
import com.asterion.nexus.NexusVisualLessonSource.Preview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.text.DateFormat
import java.util.Date

private tailrec fun visualActivity(c: Context): Activity? = when (c) {
    is Activity -> c
    is ContextWrapper -> if (c.baseContext === c) null else visualActivity(c.baseContext)
    else -> null
}

/** Start at a real storage folder rather than Recents, where even a
 * phone-local file can be returned as a short-lived media-provider URI.
 * The hint is not authority; every selected URI is still checked. */
private fun Intent.localPictures(): Intent = putExtra(Intent.EXTRA_LOCAL_ONLY, true)
    .putExtra(DocumentsContract.EXTRA_INITIAL_URI,
        DocumentsContract.buildDocumentUri("com.android.externalstorage.documents", "primary:Pictures"))

private class VisualPicture : ActivityResultContracts.OpenDocument() {
    override fun createIntent(context: Context, input: Array<String>) = super.createIntent(context, input).localPictures()
}

private class VisualReserves : ActivityResultContracts.OpenMultipleDocuments() {
    override fun createIntent(context: Context, input: Array<String>) = super.createIntent(context, input).localPictures()
}

internal enum class VisualLessonStep(val heading: String) {
    PICK("Choose your picture"), DETAIL("Choose the area"), EDIT("Draw a line"),
    REVIEW("Review your lesson"), SAVED("Saved on this phone")
}

private enum class VisualResume { CHECK_ORIGINAL, RESTORE_READ, CHECK_RESULTS }

/** Rotation can keep the bounded edit, never a checkbox, key operation,
 * raw held-out original or pending call to start the native runtime. */
internal class NexusPersonalVisualDraft : ViewModel() {
    var page by mutableStateOf<VisualLessonStep?>(null)
    var choosing by mutableStateOf<String?>(null)
    var source by mutableStateOf<Preview?>(null)
    var libraryLabel by mutableStateOf<String?>(null)
    var crop by mutableStateOf<Crop?>(null)
    var frame by mutableStateOf<NexusVisualFrame?>(null)
    var pixels by mutableStateOf<IntArray?>(null)
    var from by mutableStateOf<Int?>(null)
    var to by mutableStateOf<Int?>(null)
    var bending by mutableStateOf(false)
    var guide by mutableStateOf<Int?>(null)
    var ink by mutableIntStateOf(VISUAL_INK)
    var ambient by mutableStateOf<Int?>(null)
    var lamp by mutableStateOf<Int?>(null)
    var brighten by mutableStateOf<Boolean?>(null)
    var repair by mutableStateOf<Approved?>(null)
    var reserved by mutableStateOf<List<String>>(emptyList())
    var frozen by mutableStateOf<Frozen?>(null)
    var names by mutableStateOf<List<String>>(emptyList())
    var lesson by mutableStateOf<Recipe?>(null)
    var saved by mutableStateOf<Approved?>(null)
    var recording by mutableStateOf(false)
        private set
    var status by mutableStateOf("")
    var allowance by mutableStateOf((NexusCreatorSpans.LEGACY_BYTES shr 20).toString())

    /**
     * withContext can discard a successful IO return when the old screen
     * is cancelled. Remember only a completed, read-back vault write. The
     * finally runs on the caller's UI dispatcher before cancellation escapes;
     * a rotated screen shares the draft, never the request to start training.
     */
    suspend fun record(expected: Recipe, approval: Approved, persist: () -> Unit) {
        check(!recording && page == VisualLessonStep.REVIEW && saved == null &&
            lesson === expected && approval.recipe == expected)
        recording = true
        var committed = false
        try {
            withContext(Dispatchers.IO) {
                persist()
                committed = true
            }
        } finally {
            if (committed && page == VisualLessonStep.REVIEW && lesson === expected && saved == null) {
                saved = approval
                status = "Approval saved. Resume the approved lesson when ready."
            }
            recording = false
        }
    }

    fun clear() {
        page = null; choosing = null; source = null; libraryLabel = null; crop = null; pixels = null; frame = null
        bending = false; guide = null
        from = null; to = null; ink = VISUAL_INK; names = emptyList(); reserved = emptyList()
        lesson = null; saved = null; status = ""; repair = null; frozen = null
        ambient = null; lamp = null; brighten = null
        allowance = (NexusCreatorSpans.LEGACY_BYTES shr 20).toString()
    }

    fun restoreAccess(approved: Approved, library: Boolean = false) {
        clear()
        repair = approved
        page = VisualLessonStep.PICK
        status = if (library) "Restore the exact original in Library, then check it again. The lesson stays saved."
            else "Reselect the exact learning picture to restore access. You won’t need the reserved files."
    }

    fun detail(window: Crop, selected: IntArray, whole: NexusVisualFrame? = null) {
        whole?.check(window)
        require(selected.size == window.width * window.height)
        crop = window; pixels = selected; frame = whole
        bending = false; guide = null
        from = null; to = null; lesson = null
        ambient = null; lamp = null; brighten = null
        status = ""
    }

    fun review(mode: NexusVisualIntake.Profile) {
        val image = checkNotNull(source)
        val a = checkNotNull(from)
        val b = checkNotNull(to)
        val stroke = if (mode == NexusVisualIntake.Profile.IMAGE)
            Line(a, b, ink, if (bending) checkNotNull(guide) else null) else null
        val light = if (mode == NexusVisualIntake.Profile.RADIOMETRIC)
            NexusVisualLight(checkNotNull(ambient), checkNotNull(lamp), a, b, checkNotNull(brighten)) else null
        val maximum = checkNotNull(NexusCreatorSpans.fromMiB(allowance))
        lesson = Recipe(image.uri.toString(), image.sha, checkNotNull(crop), stroke,
            reserved.toList(), System.currentTimeMillis(), maximum, light, frozen, frame)
        page = VisualLessonStep.REVIEW
        status = ""
    }
}

@Composable
internal fun NexusVisualLessonUi(mode: NexusVisualIntake.Profile, protect: (Uri) -> Unit, acquired: () -> Unit) {
    val host = visualActivity(LocalContext.current)
    if (host == null) {
        Text("Open Learning inside Nexus to approve a visual lesson.")
        return
    }
    val app = host.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val draft = remember(host, mode) {
        if (host is androidx.activity.ComponentActivity) {
            // Both entry points own their draft, including the role of a
            // picker that was still open when the screen rotated.
            ViewModelProvider(host)["personal-visual-lesson:" + mode.code, NexusPersonalVisualDraft::class.java]
        } else NexusPersonalVisualDraft()
    }
    var active by remember { mutableStateOf<CancellationSignal?>(null) }
    var awaitingSystem by remember { mutableStateOf(false) }
    var chooseLibrary by remember { mutableStateOf(false) }
    var chooseLibraryReserve by remember { mutableStateOf(false) }
    var acknowledged by remember { mutableStateOf(false) }
    var next by remember(mode) { mutableStateOf<NexusVisualLessonVault.Page?>(null) }
    var before by remember(mode) { mutableStateOf<NexusVisualLessonVault.Cursor?>(null) }
    var blocked by remember(mode) { mutableStateOf<String?>(null) }
    val digital = mode == NexusVisualIntake.Profile.RADIOMETRIC
    var reload by remember { mutableIntStateOf(0) }
    var checking by remember { mutableStateOf(true) }
    val idle = active == null && !draft.recording && draft.choosing == null && !checking
    val current = draft.page

    LaunchedEffect(draft, draft.saved) { draft.saved?.let { protect(it.uri) } }
    LaunchedEffect(mode, reload, before, current == null, NexusPhoneBudget.version(mode.code)) {
        if (current != null) {
            checking = false
            return@LaunchedEffect
        }
        checking = true
        val signal = CancellationSignal()
        try {
            val anchor = before
            val (reason, page) = withContext(Dispatchers.IO) {
                NexusVisualLessonPermit.blocked(app, mode.code) to
                    NexusVisualLessonVault.page(app, mode.code, signal, anchor)
            }
            blocked = reason
            next = page
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) {
            next = null
            blocked = "Saved lessons couldn’t be checked. Wait for any active work, then try again."
        }
        finally { signal.cancel(); checking = false }
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME && draft.page == null && blocked != null) reload++
            if (event == Lifecycle.Event.ON_STOP) {
                acknowledged = false
                if (!awaitingSystem) active?.cancel()
            }
        }
        lifecycle.addObserver(observer)
        onDispose {
            lifecycle.removeObserver(observer)
            if (active != null && draft.page != VisualLessonStep.SAVED)
                draft.status = "Interrupted. Review the lesson before continuing."
            active?.cancel()
        }
    }

    fun foreground() = lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && !host.isFinishing && !host.isDestroyed
    fun work(label: String, action: suspend (CancellationSignal) -> Unit) {
        if (active != null || draft.recording || draft.choosing != null) return
        val signal = CancellationSignal()
        active = signal
        draft.status = label
        scope.launch {
            try {
                action(signal)
            } catch (e: CancellationException) { throw e }
            catch (_: LinkageError) { draft.status = "The matching visual runtime could not load on this phone." }
            catch (e: Exception) {
                val reason = NexusResidentBudget.journalRefusal(e)
                draft.status = when {
                    signal.isCanceled -> "Stopped. A signed checkpoint, if reached, stays on this phone."
                    e is Problem -> checkNotNull(e.message)
                    e is NexusLessonCustody.Busy -> checkNotNull(e.message)
                    e is NexusCreatorSpans.StorageUnavailable -> checkNotNull(e.message)
                    e is NexusPhoneBudget.NotReady -> e.reason.explanation
                    reason == NexusResidentBudget.Refusal.MEMORY -> "Not enough working memory. Close other apps and retry this lesson."
                    reason == NexusResidentBudget.Refusal.HEAT -> "Let the phone cool, then resume the same lesson."
                    reason == NexusResidentBudget.Refusal.POWER -> "Charge the phone, then resume the same lesson."
                    reason == NexusResidentBudget.Refusal.BUSY -> "Another task is using the phone. Resume when it finishes."
                    reason == NexusResidentBudget.Refusal.UNAVAILABLE -> "The matching visual runtime is unavailable."
                    e is SecurityException -> "Access is unavailable. Choose the same original in device storage to restore it."
                    e is java.security.GeneralSecurityException -> "Phone approval is unavailable. Check your secure screen lock."
                    draft.saved != null -> "The signed lesson couldn’t advance. Check the original and any pending result before resuming."
                    else -> "Couldn’t verify these files. Choose local, unchanged originals under Internal storage or SD card."
                }
            } finally {
                signal.cancel()
                if (active === signal) active = null
                awaitingSystem = false
            }
        }
    }

    fun locate(uri: Uri, libraryLabel: String? = null) {
        work("Opening your picture…") { signal ->
            var pending: NexusVisualLessonSource.Opened? = null
            try {
                withContext(Dispatchers.IO) {
                    pending = NexusVisualLessonSource.openCentered(app, uri, mode.code, signal)
                }
                signal.throwIfCanceled()
                val opened = checkNotNull(pending)
                draft.detail(opened.crop, opened.pixels)
                draft.source = opened.preview
                pending = null
                draft.libraryLabel = libraryLabel
                draft.reserved = emptyList(); draft.names = emptyList(); draft.frozen = null
                draft.page = VisualLessonStep.DETAIL
            } finally { pending?.preview?.thumbnail?.recycle() }
        }
    }

    fun selectArea(area: Crop, frame: NexusVisualFrame?) {
        val image = draft.source ?: return
        if (!idle || draft.saved != null || draft.page != VisualLessonStep.DETAIL ||
            (area == draft.crop && frame == draft.frame) ||
            (frame != null && (digital || frame != image.frame || area != image.grid))) return
        work(if (frame == null) "Opening the original detail…" else "Reading the whole picture…") { signal ->
            val pixels = withContext(Dispatchers.IO) {
                NexusVisualLessonSource.detail(app, image.uri, image.sha, area, signal,
                    retained = false, frame = frame)
            }
            signal.throwIfCanceled()
            if (active === signal && draft.source === image && draft.page == VisualLessonStep.DETAIL)
                draft.detail(area, pixels, frame)
        }
    }

    fun reopen(saved: Approved, selected: Uri? = null) {
        if (saved.profile != mode.code) return
        draft.page = VisualLessonStep.PICK
        draft.repair = saved
        work("Checking the exact saved lesson…") { signal ->
            val (signed, restored) = withContext(Dispatchers.IO) {
                val pinned = NexusVisualLessonVault.load(app, saved.locator())
                val image = pinned.uri
                pinned.requireCurrentWindow(System.currentTimeMillis())
                if (selected != null) pinned.restoreRead(app, selected, signal)
                var pixels: IntArray? = null
                if (NexusVisualLessonSource.hasRead(app, image)) pinned.reopen(app, signal) { pixels = it }
                pinned to pixels
            }
            signal.throwIfCanceled()
            if (restored == null) {
                draft.restoreAccess(signed, NexusVisualLessonLibrary.ownsUri(app, signed.uri))
            } else {
                draft.saved = signed
                draft.lesson = signed.recipe
                draft.pixels = restored
                draft.page = VisualLessonStep.REVIEW
                draft.status = ""
                draft.repair = null
            }
        }
    }

    val picture = rememberLauncherForActivityResult(remember { VisualPicture() }) { uri ->
        val role = draft.choosing
        draft.choosing = null
        if (role != null && active == null && draft.page == VisualLessonStep.PICK) {
            if (uri != null && role == "new") locate(uri)
            else if (uri != null && role == "repair") draft.repair?.let { reopen(it, uri) }
            else if (draft.repair == null) draft.clear()
        }
    }
    fun reviewReserve(names:List<String>, open:(NexusVisualLessonSource.Preview,CancellationSignal)->List<String>) {
        val image=draft.source
        if(names.isEmpty() || active!=null || draft.page!=VisualLessonStep.EDIT || image==null)return
        work("Checking the originals to keep out of learning…") { signal ->
            val (fingerprints,frozen)=withContext(Dispatchers.IO) {
                val ids=open(image,signal)
                require(ids.size==names.size)
                val suite=NexusIntegratedExecutables.imageReview(app,mode.code)
                ids to Frozen.capture(suite,ids.toSet())
            }
            signal.throwIfCanceled()
            if(active!==signal || draft.source!==image || draft.page!=VisualLessonStep.EDIT)return@work
            val previous=frozen?.previous.orEmpty().toSet()
            draft.reserved=fingerprints.sorted()
            draft.frozen=frozen
            draft.names=names.mapIndexed { i,name ->
                if(fingerprints[i] in previous)"Previously reviewed · $name" else name
            }
            acknowledged=false
            draft.review(mode)
        }
    }

    val reserve = rememberLauncherForActivityResult(remember { VisualReserves() }) { files ->
        val expected=draft.choosing=="reserve"
        draft.choosing=null
        if(expected)reviewReserve(files.map(::localVisualFileLabel)){image,signal->
            NexusVisualLessonSource.reserve(app,files,image,signal)
        }
    }

    fun choose(role: String) {
        if (!idle || !foreground()) return
        if (role != "reserve") draft.page = VisualLessonStep.PICK
        draft.choosing = role
        draft.status = ""
        try {
            if (role == "reserve") reserve.launch(arrayOf("image/png"))
            else picture.launch(arrayOf("image/png", "image/jpeg"))
        } catch (_: Exception) {
            draft.choosing = null
            draft.status = "The local picture picker is unavailable. Nothing was selected."
        }
    }

    fun run() {
        val lesson = draft.lesson ?: return
        val shown = draft.pixels ?: return
        val prior = draft.saved
        if (!idle || !foreground() || (prior == null && !acknowledged) || lesson.profile != mode) return
        acknowledged = false
        work(if (prior == null) "Checking your lesson before phone approval…" else "Rechecking your saved lesson…") { signal ->
            if (prior != null) {
                val route = withContext(Dispatchers.IO) {
                    val receipt = NexusIntegratedExecutables.acquisition(app, prior.profile)
                    if (NexusVisualLessonVault.recorded(prior, receipt)) return@withContext VisualResume.CHECK_RESULTS
                    prior.requireCurrentWindow(System.currentTimeMillis())
                    NexusVisualLessonPermit.blocked(app, mode.code)?.let { throw Problem(it) }
                    if (NexusVisualLessonSource.hasRead(app, prior.uri)) VisualResume.CHECK_ORIGINAL else VisualResume.RESTORE_READ
                }
                signal.throwIfCanceled()
                if (active !== signal || draft.lesson !== lesson || draft.saved !== prior) return@work
                if (!foreground()) throw Problem("Return to the saved lesson and resume when ready.")
                when (route) {
                    VisualResume.RESTORE_READ -> {
                        draft.restoreAccess(prior, NexusVisualLessonLibrary.ownsUri(app, prior.uri))
                        return@work
                    }
                    VisualResume.CHECK_RESULTS -> {
                        draft.clear()
                        draft.status = "This lesson already has a recorded result. Check it before starting another."
                        next = null
                        before = null
                        reload++
                        acquired()
                        return@work
                    }
                    VisualResume.CHECK_ORIGINAL -> Unit
                }
            }
            val approval = prior ?: NexusVisualLessonPermit.approve(host, lesson, shown, signal) {
                if (!foreground() || active !== signal || draft.lesson !== lesson)
                    throw Problem("Return to the lesson and approve it again.")
                awaitingSystem = true
            }
            awaitingSystem = false
            if (!foreground()) withTimeoutOrNull(2500L) {
                lifecycle.currentStateFlow.first { it.isAtLeast(Lifecycle.State.RESUMED) }
            }
            signal.throwIfCanceled()
            if (!foreground() || active !== signal || draft.lesson !== lesson)
                throw Problem("Approval was interrupted. Review the lesson again.")
            if (prior == null) {
                draft.status = "Saving your phone approval…"
                draft.record(lesson, approval) { NexusVisualLessonPermit.retain(app, approval, signal) }
            }
            // Saving the pointer is not consent to continue after Stop,
            // a rotation, or replacement of this exact foreground review.
            signal.throwIfCanceled()
            if (!foreground() || active !== signal || draft.lesson !== lesson ||
                draft.saved !== approval || draft.page != VisualLessonStep.REVIEW)
                throw Problem("Approval saved. Resume the approved lesson when ready.")
            draft.status = "Reopening your approved edit…"
            val result = withContext(Dispatchers.IO) {
                val source = NexusVisualForeground.personal(app, approval, signal)
                NexusCreatorTraining.runFull(app, source, signal) { progress ->
                    scope.launch { if (active === signal && !signal.isCanceled) draft.status = progress }
                }
            }
            signal.throwIfCanceled()
            require(result.get("job") == approval.job && result.get("profile") == mode.code &&
                result.get("approvalBinding") == approval.binding && result.get("packageCreated") == false &&
                result.get("qualityVerified") == false && result.get("accepted") == false)
            val step = result.getInt("step")
            val end = NexusVisualIntake.STEPS
            require(step in 1..end && result.get("complete") == (step == end))
            if (step == end) {
                draft.page = VisualLessonStep.SAVED
                draft.status = "All $end learning updates were saved. This is a private checkpoint, not an independently qualified edition."
                next = null
                withContext(Dispatchers.IO) {
                    // A terminal receipt remains authoritative if pointer cleanup was interrupted.
                    try { NexusVisualLessonVault.finished(app, approval) } catch (_: Exception) { }
                }
            } else draft.status = "Paused after $step of $end updates. Resume this lesson when ready."
        }
    }

    fun leave() {
        val signal = active
        if (signal != null) { signal.cancel(); return }
        if (draft.choosing != null || draft.recording) return
        val done = draft.page == VisualLessonStep.SAVED
        acknowledged = false
        before = null
        draft.clear()
        reload++
        if (done) acquired()
    }

    Text(if (digital) "Make a virtual light study" else "Teach a line edit", style = MaterialTheme.typography.titleMedium)
    Text(if (digital)
        "Choose two colors from your picture and design a light panel. Nexus renders two exposures for a synthetic practice lesson. This doesn’t calibrate your camera."
        else "Draw on a whole picture or on an original-size detail. Use your own PNG or JPEG and set aside an unrelated PNG for checks.",
        color = MaterialTheme.colorScheme.onSurfaceVariant, style = MaterialTheme.typography.bodyMedium)
    if (current == null) {
        if (draft.status.isNotEmpty()) Text(draft.status)
        val reason = blocked
        if (checking) LinearProgressIndicator(Modifier.fillMaxWidth())
        else if (reason != null) {
            Text(reason, style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { reload++ }) { Text("Check again") }
        } else {
            next?.let { page ->
                val date = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT)
                    .format(Date(page.saved.recipe.start))
                Button(enabled = idle, onClick = { reopen(page.saved) }) { Text("Review paused lesson · $date") }
            }
            if (next == null && before != null) Text("No older approvals are still current.")
            if (before != null || next?.older == true) Row {
                if (before != null) TextButton(enabled = idle, onClick = { before = null }) { Text("Newest") }
                next?.takeIf { it.older }?.let { page ->
                    TextButton(enabled = idle, onClick = { before = page.cursor }) { Text("Older lesson") }
                }
            }
            Button(enabled = idle, onClick = { choose("new") }) {
                Text(if (digital) "Choose a palette picture" else "Choose a picture")
            }
            if (!digital) TextButton(enabled = idle && !chooseLibrary, onClick = {
                if (foreground()) chooseLibrary = true
            }) { Text("Choose from Library") }
            Text("For the device picker, choose Internal storage or SD card, not Recents.", style = MaterialTheme.typography.bodySmall)
        }
    }

    val libraryReserveSource=draft.source
    if(!digital && chooseLibraryReserve && current==VisualLessonStep.EDIT && libraryReserveSource!=null) {
        NexusVisualLessonReservePicker(libraryReserveSource.sha,close={chooseLibraryReserve=false}) { choices ->
            chooseLibraryReserve=false
            if(idle && foreground() && draft.source===libraryReserveSource) {
                reviewReserve(choices.map { it.label }) { image,signal ->
                    NexusVisualLessonSource.reserveFromLibrary(app,choices,image,signal)
                }
            }
        }
        return
    }

    if (!digital && chooseLibrary) {
        NexusVisualLessonLibraryPicker(close = { chooseLibrary = false }) { uri, label ->
            chooseLibrary = false
            if (idle && foreground() && (current == null || current == VisualLessonStep.PICK) && draft.repair == null) {
                draft.page = VisualLessonStep.PICK
                locate(uri, label)
            }
        }
        return
    }

    if (current == null || draft.choosing != null) return
    val scroll = rememberScrollState()
    LaunchedEffect(current, active) { scroll.scrollTo(0) }
    Dialog(onDismissRequest = ::leave, properties = DialogProperties(usePlatformDefaultWidth = false,
        securePolicy = SecureFlagPolicy.SecureOn)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    val heading = when {
                        digital && current == VisualLessonStep.EDIT -> "Design your light panel"
                        current == VisualLessonStep.DETAIL && draft.frame != null -> "Whole picture"
                        else -> current.heading
                    }
                    Text(heading, Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(enabled = active != null || !draft.recording, onClick = ::leave) {
                        Text(if (active != null) "Stop" else if (current == VisualLessonStep.SAVED) "Done" else "Close")
                    }
                }
                if (draft.status.isNotBlank()) Text(draft.status, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
                if (active != null || draft.recording) LinearProgressIndicator(Modifier.fillMaxWidth())
                else Column(Modifier.weight(1f).verticalScroll(scroll), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    when (current) {
                        VisualLessonStep.PICK -> {
                            val repair = draft.repair
                            if (repair != null && NexusVisualLessonLibrary.ownsUri(app, repair.uri)) {
                                Text("Saved Library original")
                                TextButton(enabled = idle, onClick = { reopen(repair) }) { Text("Check exact original again") }
                            } else if (repair != null) {
                                Text(localVisualFileLabel(repair.uri))
                                TextButton(enabled = idle, onClick = { choose("repair") }) { Text("Restore access to the same picture") }
                            } else {
                                Button(enabled = idle, onClick = { choose("new") }) { Text("Choose a picture") }
                                if (!digital) TextButton(enabled = idle, onClick = {
                                    if (foreground()) chooseLibrary = true
                                }) { Text("Choose from Library") }
                            }
                        }
                        VisualLessonStep.DETAIL -> VisualLessonArea(draft, digital, idle, ::selectArea)
                        VisualLessonStep.EDIT -> if (digital)
                            NexusVisualLightEditor(draft, idle, reserve = { choose("reserve") })
                        else VisualStrokeEditor(draft,idle,reserve={choose("reserve")},reserveLibrary={
                            if(idle && foreground())chooseLibraryReserve=true
                        })
                        VisualLessonStep.REVIEW -> VisualLessonReview(draft, idle, acknowledged, { acknowledged = it }, ::run)
                        VisualLessonStep.SAVED -> Button(onClick = ::leave) { Text("See next steps") }
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VisualLessonArea(draft: NexusPersonalVisualDraft, digital: Boolean, idle: Boolean,
                             choose: (Crop, NexusVisualFrame?) -> Unit) {
    val source = checkNotNull(draft.source)
    val crop = checkNotNull(draft.crop)
    val frame = draft.frame
    val reduced = source.width != crop.width || source.height != crop.height
    if (!digital) {
        NexusVisualOriginalPreview(source, crop.takeIf { frame == null }, idle, { choose(it, null) })
        if (frame != null) {
            Text(frame.summary(crop))
        } else {
            Text("This lesson uses " + crop.width + " × " + crop.height + " original pixels, starting at column " +
                (crop.x + 1) + ", row " + (crop.y + 1) + "." +
                (if (reduced) " The rest of the image is not used for this lesson." else ""),
                style = MaterialTheme.typography.bodyMedium)
            if (reduced) FlowRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                for ((label, dx, dy) in listOf(Triple("Left", -1, 0), Triple("Right", 1, 0),
                    Triple("Up", 0, -1), Triple("Down", 0, 1))) {
                    val area = source.frame.move(crop, dx, dy)
                    TextButton(enabled = idle && area != crop, onClick = { choose(area, null) }) { Text(label) }
                }
            }
        }
    } else {
        NexusVisualOriginalPreview(source, crop, idle, { choose(it, null) }, detailAction = "Move palette here")
        Text("Choose two colors from this ${crop.width} × ${crop.height} original-pixel area. " +
            "The photo is a palette, not a camera measurement.", style = MaterialTheme.typography.bodyMedium)
    }
    Button(enabled = idle, onClick = { draft.page = VisualLessonStep.EDIT; draft.status = "" }) {
        Text(if (digital) "Choose colors" else if (frame != null) "Use whole picture" else "Use this detail")
    }
    if (!digital && reduced) {
        if (frame == null) TextButton(enabled = idle, onClick = { choose(source.grid, source.frame) }) {
            Text("Switch to whole picture")
        } else TextButton(enabled = idle, onClick = {
            choose(source.centered(source.width / 2, source.height / 2), null)
        }) { Text("Choose an original-size detail") }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VisualStrokeEditor(draft:NexusPersonalVisualDraft,idle:Boolean,reserve:()->Unit,
                               reserveLibrary:()->Unit) {
    val crop = checkNotNull(draft.crop)
    val pixels = checkNotNull(draft.pixels)
    val start = draft.from
    val end = draft.to
    val bending = draft.bending
    val guide = draft.guide.takeIf { bending }
    val stroke = if (start != null && end != null && start != end) Line(start, end, draft.ink, guide) else null
    draft.frame?.takeIf { it.width != crop.width || it.height != crop.height }?.let {
        Text("Edits below use the ${crop.width} × ${crop.height} lesson grid. The original picture stays unchanged.",
            style = MaterialTheme.typography.bodySmall)
    }
    val edited = remember(crop, pixels, stroke) {
        try { stroke?.let { NexusVisualLesson.draw(crop, pixels, it) } } catch (_: Problem) { null }
    }
    Text(when {
        start == null -> "Pick an ink, then tap where the line should start."
        end == null -> "Now tap the end of your line."
        bending && guide == null -> "Tap off the line to pull it into a curve."
        bending && edited == null -> "Move the guide away from the straight line, or change the ink."
        bending -> "Tap again to adjust the curve. The guide ring isn’t part of the edit."
        edited == null -> "Try another ink or endpoint so the line changes the picture."
        else -> "Only the changed pixels can be edited. Everything else stays protected."
    })
    val label = when {
        bending -> "Move the curve guide"
        start == null || end != null -> "Choose the line’s start"
        else -> "Choose the line’s end"
    }
    NexusVisualLessonPixels(crop, edited?.after ?: pixels, label, Modifier.fillMaxWidth(),
        point = if (bending) guide else start.takeIf { edited == null }) { chosen ->
        draft.status = ""
        if (bending) draft.guide = chosen
        else if (end != null || start == null) {
            draft.from = chosen
            draft.to = null
        } else if (chosen != start) draft.to = chosen
        else draft.status = "Choose a different pixel for the end of the line."
    }
    NexusVisualLessonInks(draft.ink) { draft.ink = it }
    FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        if (end != null) TextButton(onClick = {
            draft.bending = !bending; draft.guide = null; draft.status = ""
        }) { Text(if (bending) "Straighten" else "Bend line") }
        TextButton(onClick = { draft.page = VisualLessonStep.DETAIL; draft.status = "" }) { Text("Change area") }
        TextButton(enabled = start != null, onClick = {
            draft.from = null; draft.to = null; draft.bending = false; draft.guide = null; draft.status = ""
        }) { Text("Clear line") }
    }
    if (edited != null && (!bending || guide != null))
        VisualReserveActions(draft,NexusVisualIntake.Profile.IMAGE,idle,reserve,reserveLibrary)
}

@Composable
internal fun VisualReserveActions(draft: NexusPersonalVisualDraft, mode: NexusVisualIntake.Profile,
                                  idle:Boolean,reserve:()->Unit,reserveLibrary:(()->Unit)?=null) {
    Text("Set aside an unrelated, unused PNG. If you froze a comparison, include all its references, even the ones checked before. Only fingerprints are saved here, not pictures or locations.",
        style = MaterialTheme.typography.bodyMedium)
    val valid = NexusCreatorSpans.fromMiB(draft.allowance) != null
    if(draft.reserved.isNotEmpty()) {
        Button(enabled=idle && valid,onClick={draft.review(mode)}) { Text("Review lesson") }
        if(reserveLibrary==null)TextButton(enabled=idle && valid,onClick=reserve) { Text("Change reserved images") }
        else TextButton(enabled=idle && valid,onClick=reserveLibrary) { Text("Change reserved images in Library") }
    } else if(reserveLibrary==null)Button(enabled=idle && valid,onClick=reserve) { Text("Choose images to reserve") }
    else Button(enabled=idle && valid,onClick=reserveLibrary) { Text("Set aside pictures from Library") }
    if(reserveLibrary!=null)TextButton(enabled=idle && valid,onClick=reserve) { Text("Choose from device files instead") }
    var settings by remember { mutableStateOf(!valid) }
    TextButton(onClick = { settings = !settings }) { Text(if (settings) "Hide storage options" else "Storage options") }
    if (settings) NexusLearningStorageUi(draft.allowance, { draft.allowance = it }, idle)
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun VisualLessonReview(draft: NexusPersonalVisualDraft, idle: Boolean, acknowledged: Boolean,
                               accept: (Boolean) -> Unit, start: () -> Unit) {
    val lesson = checkNotNull(draft.lesson)
    val pixels = checkNotNull(draft.pixels)
    val saved = draft.saved
    val teaching = remember(lesson, pixels) { lesson.teaching(pixels) }
    lesson.frame?.takeIf { it.width != lesson.crop.width || it.height != lesson.crop.height }?.let {
        Text("Before and after show the ${lesson.crop.width} × ${lesson.crop.height} lesson grid, not the original picture.",
            style = MaterialTheme.typography.bodySmall)
    }
    if (lesson.light != null) Text("Virtual light · " + if (lesson.light.brighten) "double brightness" else "half brightness",
        style = MaterialTheme.typography.titleMedium)
    else if (lesson.line?.guide != null) Text("Curved line", style = MaterialTheme.typography.titleMedium)
    var large by remember(lesson) { mutableStateOf(false) }
    var before by remember(lesson) { mutableStateOf(false) }
    if (large) {
        val show = if (before) teaching.pair.before else teaching.pair.after
        NexusVisualLessonPixels(lesson.crop, show, if (before) "Before" else "Your edit", Modifier.fillMaxWidth())
        FlowRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            TextButton(onClick = { before = !before }) { Text(if (before) "Show edit" else "Show before") }
            TextButton(onClick = { large = false }) { Text("Compare side by side") }
        }
    } else {
        NexusVisualLessonPair(lesson.crop, teaching.pair)
        TextButton(onClick = { large = true; before = false }) { Text("Compare larger") }
    }
    teaching.bracket?.let { other ->
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            NexusVisualLessonPixels(lesson.crop, other, "Second digital exposure", Modifier.width(94.dp))
            Text("Same virtual camera and edited scene, half the exposure. These are rendered practice images, not real camera measurements.",
                Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        }
    }
    val reference = Uri.parse(lesson.reference)
    val library = NexusVisualLessonLibrary.ownsUri(LocalContext.current, reference)
    val label = if (library) draft.libraryLabel ?: "Saved Library original" else localVisualFileLabel(reference)
    Text((if (lesson.light == null) "" else "Palette: ") + label + " · " +
        teaching.pair.coverage.count { it == 'E' } + " changed pixels", style = MaterialTheme.typography.bodyMedium)
    if (lesson.frame == null && lesson.light == null)
        Text("Original-size detail: " + lesson.crop.width + " × " + lesson.crop.height + " at column " +
            (lesson.crop.x + 1) + ", row " + (lesson.crop.y + 1) + ".", style = MaterialTheme.typography.bodyMedium)
    NexusVisualRetainedOriginal(lesson, draft.source, retained = saved != null, enabled = idle)
    Text("Reserved for later checks: " + lesson.reserved.size)
    lesson.frozen?.let { frozen ->
        Text(if (frozen.previous.isEmpty()) "Includes your frozen comparison."
            else "Your frozen comparison keeps " + frozen.previous.size +
                " previously reviewed references. They cannot count as new examples.",
            style = MaterialTheme.typography.bodySmall)
    }
    if (draft.names.isNotEmpty()) {
        var first by remember(lesson) { mutableIntStateOf(0) }
        val end = minOf(first + 5, draft.names.size)
        Text(draft.names.subList(first, end).joinToString("\n"),
            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (draft.names.size > 5) FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (first > 0) TextButton(onClick = { first = (first - 5).coerceAtLeast(0) }) { Text("Previous names") }
            if (end < draft.names.size) TextButton(onClick = { first = end }) { Text("Next names") }
        }
    }
    val keep = if (library) "Use this exact local Library original for this signed lesson only."
        else if (lesson.light != null) "Keep read access to the palette and save this digital study on the phone."
        else if (lesson.frame != null) "Keep read access to the original and save this whole-picture lesson on the phone."
        else "Keep read access to the teaching image and save its marked detail on this phone."
    Text(keep + " Up to " +
        NexusVisualIntake.STEPS + " updates, with a " + NexusCreatorSpans.label(lesson.maximum) +
        " storage limit. Learning approval expires " + DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
            .format(Date(lesson.expires)) + ". That’s not a training time estimate.", style = MaterialTheme.typography.bodyMedium)
    Text(lesson.purpose, style = MaterialTheme.typography.bodySmall)
    val current = lesson.current(System.currentTimeMillis())
    if (!current) Text(if (saved == null) "Edit and review this lesson again to set a new approval window."
        else "This approval is no longer current. Close it and review a new lesson.")
    if (saved == null && current) {
        Row(Modifier.fillMaxWidth().toggleable(acknowledged, enabled = idle, role = Role.Checkbox, onValueChange = accept),
            verticalAlignment = Alignment.CenterVertically) {
            Checkbox(checked = acknowledged, onCheckedChange = null, enabled = idle)
            Text(lesson.declaration, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
        }
        Button(enabled = idle && acknowledged, onClick = start) { Text("Approve and learn") }
    }
    if (saved == null) {
        TextButton(enabled = idle, onClick = {
            accept(false); draft.lesson = null; draft.page = VisualLessonStep.EDIT; draft.status = ""
        }) { Text("Edit lesson") }
    } else if (current) Button(enabled = idle, onClick = start) { Text("Resume approved lesson") }
}
