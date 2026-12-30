package com.asterion.nexus

import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.asterion.nexus.NexusFirstWriting.Progress
import com.asterion.nexus.NexusFirstWriting.Role
import com.asterion.nexus.NexusFirstWriting.Source
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private enum class WritingConsent { INSPECT, TRAIN }
private data class WritingReview(val selection: NexusCreatorWriting.Selection, val source: Source,
                                 val progress: Progress?, val shortcutSaved: Boolean = true,
                                 val importedCourse:NexusAuthoredWritingCourse.Selection?=null)

/** Only the document selected for each named role may be inspected. Creating
 * a new owner-authored file verifies that write, never authorizes learning.
 * Reopening the exact same four original files still requires inspection and
 * the ordinary foreground approval before any native continuation. */
@Composable
internal fun NexusFirstWritingPage(protect: (Uri) -> Unit, retained: NexusWritingDraft? = null,
                                   showAdvanced:Boolean=true,exit: (NexusGenesisJobs.Candidate?) -> Unit) {
    val app = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val list = rememberLazyListState()
    val type = MaterialTheme.typography
    val integrated = retained != null
    val draft = retained ?: remember { NexusWritingDraft() }
    var documents by draft.documents
    var composing by draft.editor
    var authored by draft.authored
    var reopened by draft.reopened
    var course by draft.course
    var reviewedHashes by draft.reviewedHashes
    var limits by draft.limits
    var storageMiB by draft.storageMiB
    var limitsVisible by remember{mutableStateOf(false)}
    val plainLimits=limits.trim().ifBlank{
        if(integrated)"Use these four exact examples for private on-phone learning only. This consent does not allow evaluation, sharing or publication." else ""
    }
    val scopeLimits=plainLimits+(course?.marker()?: "")
    var picking by draft.picking
    var consent by remember { mutableStateOf<WritingConsent?>(null) }
    var checked by remember { mutableStateOf<WritingReview?>(null) }
    var active by remember { mutableStateOf<CancellationSignal?>(null) }
    var status by remember { mutableStateOf("") }
    var error by remember { mutableStateOf("") }

    fun stop() {
        consent = null
        active?.cancel()
    }
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) stop() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); stop() }
    }

    val picker = rememberLauncherForActivityResult(NexusGenesisDocument()) { uri ->
        val role = picking
        picking = null
        if (uri != null && role != null && active == null && checked == null && consent == null) {
            when {
                uri.scheme != "content" || uri.authority != "com.android.externalstorage.documents" ->
                    error = "Choose a text file from internal storage or a local volume."
                documents.withIndex().any { it.index != role.ordinal && it.value == uri } ->
                    error = "Choose a different file for each writing task."
                else -> {
                    documents = documents.toMutableList().apply { set(role.ordinal, uri) }
                    authored = authored - role
                    reopened = null
                    course = null
                    reviewedHashes = reviewedHashes - role
                    protect(uri)
                    error = ""
                }
            }
        }
    }

    fun selectAuthored(saved: List<NexusWrittenOriginal>,page:NexusAuthoredWritingCourse.Selection?=null) {
        require(saved.size == Role.entries.size)
        documents = saved.map { it.uri }
        course=page
        authored = Role.entries.associateWith { saved[it.ordinal] }
        reopened = null
        reviewedHashes = emptyMap()
        saved.forEach { protect(it.uri) }
        error = ""
    }

    val editor = composing
    if (editor != null) {
        NexusWritingComposer(editor, documents.filterNotNull()) { saved ->
            if (saved.size == Role.entries.size) selectAuthored(saved,editor.course.value)
            composing = null
        }
        return
    }

    fun reopenAuthored(at:Int?=null) {
        if (active != null || consent != null || picking != null || checked != null ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val signal = CancellationSignal()
        active = signal
        status = "Checking the four saved Writing originals…"
        error = ""
        scope.launch {
            try {
                val (page,saved) = withContext(Dispatchers.IO) {
                    val selected=if(at==null)NexusAuthoredWritingCourse.reopen(app,signal) else NexusAuthoredWritingCourse.select(app,at,signal)
                    selected to (selected?.originals?:NexusPrivateWritingOriginals.reopenLesson(app, signal))
                }
                signal.throwIfCanceled()
                if (active === signal) {
                    if (saved == null) error = "No private Writing examples have been saved in Nexus yet."
                    else selectAuthored(saved,page)
                }
            } catch (cancel: CancellationException) { signal.cancel(); throw cancel }
            catch (_: Exception) {
                error = if (signal.isCanceled) "Stopped. Your current selection is unchanged."
                    else "The exact saved examples cannot be reopened. Your current selection and learning records are unchanged."
            } finally { if (active === signal) { active = null; status = "" } }
        }
    }

    fun reopenReview() {
        if (active != null || consent != null || picking != null || checked != null ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val lookup = CancellationSignal()
        active = lookup
        status = "Reading the last reviewed Writing selection…"
        error = ""
        scope.launch {
            try {
                val saved = withContext(Dispatchers.IO){NexusWritingReviewLocator.load(app,lookup)}
                lookup.throwIfCanceled()
                if(active===lookup&&saved!=null){
                    val refs=saved.references.map(Uri::parse)
                    documents=refs
                    limits=saved.boundaries
                    storageMiB=(saved.maximum/(1L shl 20)).toString()
                    authored=emptyMap()
                    reviewedHashes=Role.entries.associateWith{saved.hashes[it.ordinal]}
                    reopened=saved
                    course=null
                    refs.forEach(protect)
                }else if(active===lookup)error="No Writing selection has been reviewed and retained yet."
            }catch(cancel:CancellationException){lookup.cancel();throw cancel}
            catch(_:Exception){if(active===lookup&&!lookup.isCanceled)error="The saved Writing selection is unavailable. Your current originals and checkpoints are unchanged."}
            finally{if(active===lookup){active=null;status=""}}
        }
    }

    fun statusOf(source: Source, signal: CancellationSignal): Progress? =
        NexusCreatorTraining.fullWritingStatus(app, source.job, signal)?.let { NexusFirstWriting.read(source, it) }

    fun confirm(action: WritingConsent, choice: NexusLearningExperiment.WritingChoice?) {
        if (active != null || picking != null || consent != action ||
            !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        consent = null
        val reviewed = checked
        val inspecting = action == WritingConsent.INSPECT
        if (inspecting != (reviewed == null) || reviewed?.progress?.complete == true) return
        if (choice != null && (reviewed == null || reviewed.progress != null ||
                reviewed.source.binding != choice.binding || reviewed.source.job != choice.job ||
                reviewed.selection.maximumStorageBytes != choice.maximum)) return
        val originals = documents.filterNotNull()
        val written = authored
        val pinned = reviewedHashes
        val locator = reopened
        val boundaries = scopeLimits
        val maximum=NexusCreatorSpans.fromMiB(storageMiB)?:return
        if (originals.distinct().size != Role.entries.size || !NexusFirstWriting.validLimits(boundaries)) return
        val signal = CancellationSignal()
        active = signal
        status = if (inspecting) "Checking four original documents…" else "Rechecking the approved writing run…"
        error = ""
        scope.launch {
            try {
                val result = withContext(Dispatchers.IO) {
                    signal.throwIfCanceled()
                    require(NexusGenesisJobs.available() && NexusCreatorTraining.fullWritingAvailable())
                    if (reviewed == null) {
                        var importedCourse:NexusAuthoredWritingCourse.Selection?=null
                        val selection=if(locator!=null&&locator.sameInputs(originals.map(Uri::toString),boundaries,maximum)){
                            // A reopen is still an explicit inspection of the
                            // four exact sources; it never offers new grants
                            // or needs unspent storage to read old progress.
                            NexusWritingReviewLocator.restore(app,locator,signal)
                        }else{
                            for(uri in originals){
                                signal.throwIfCanceled()
                                NexusCreatorWriting.retainForInspection(app,uri)
                            }
                            if(written.isEmpty()&&pinned.isEmpty()&&locator==null&&originals.all{NexusCreatorWriting.local(app,it)})
                                importedCourse=NexusAuthoredWritingCourse.prepareExternal(app,originals,signal)
                            val page=importedCourse
                            if(page==null)NexusCreatorWriting.inspect(app,originals,boundaries,signal,maximum)
                            else NexusCreatorWriting.inspect(app,page.originals.map{it.uri},boundaries+page.marker(),signal,maximum)
                        }
                        val page=importedCourse
                        require(selection.originals == (page?.originals?.map{it.uri}?:originals)&&
                            selection.boundaries == boundaries+(page?.marker()?:""))
                        for ((role, document) in written) {
                            if (selection.originals[role.ordinal] != document.uri ||
                                selection.hashes[role.ordinal] != document.sha)
                                throw NexusCreatorWriting.Invalid("The authored " + role.title +
                                    " file changed. Reselect it explicitly to inspect the new text.")
                        }
                        for ((role,sha) in pinned) if(selection.hashes[role.ordinal]!=sha)
                            throw NexusCreatorWriting.Invalid("The reviewed " + role.title +
                                " original changed. To review a different revision, select it explicitly.")
                        val source = Source(selection.job, selection.hashes.toList(), selection.records, selection.binding)
                        val retainedProgress=statusOf(source,signal)
                        if(retainedProgress?.complete==true)NexusCreatorTraining.fullWritingStatus(app,source.job,signal)?.let{NexusAuthoredWritingCourse.terminal(app,selection,it,signal)}
                        var saved=true
                        if(integrated)try{NexusWritingReviewLocator.save(app,selection,signal)}
                        catch(cancelled:CancellationException){throw cancelled}
                        catch(_:Exception){signal.throwIfCanceled();saved=false}
                        WritingReview(selection,source,retainedProgress,saved,importedCourse)
                    } else {
                        val selection = reviewed.selection
                        require(selection.originals == originals && selection.boundaries == boundaries &&selection.maximumStorageBytes==maximum&&
                            reviewed.source == Source(selection.job, selection.hashes, selection.records, selection.binding))
                        require(statusOf(reviewed.source, signal) == reviewed.progress)
                        signal.throwIfCanceled()
                        val receipt = NexusCreatorWriting.run(app, selection, signal, choice = choice) { label ->
                            scope.launch {
                                if (active === signal && !signal.isCanceled) status = label
                            }
                        }
                        signal.throwIfCanceled()
                        val current = NexusFirstWriting.read(reviewed.source, receipt, reviewed.progress)
                        require(statusOf(reviewed.source, signal) == current)
                        reviewed.copy(progress = current)
                    }
                }
                signal.throwIfCanceled()
                result.importedCourse?.let{page->selectAuthored(page.originals,page)}
                checked = result.copy(importedCourse=null)
            } catch (e: CancellationException) { throw e }
            catch (e: NexusCreatorWriting.Invalid) { error = e.message ?: "Check the four writing records." }
            catch (_: LinkageError) { error = "The native writing runtime could not load." }
            catch (failure: Exception) {
                error = when {
                    signal.isCanceled -> "Stopped. Inspect the same originals and limits again to check the last saved step."
                    failure is NexusCreatorSpans.StorageUnavailable -> checkNotNull(failure.message)
                    inspecting -> "Could not verify the original documents or retained run. Check read access, file roles and record alignment."
                    else -> "This exact run could not be confirmed. Reinspect the same four originals and limits before resuming."
                }
            } finally {
                if (active === signal) {
                    if (error.isNotBlank()) checked = null
                    active = null
                    status = ""
                }
            }
        }
    }

    fun back() {
        when {
            active != null -> stop()
            checked != null -> { checked = null; error = "" }
            else -> exit(null)
        }
    }
    BackHandler { back() }
    LaunchedEffect(checked, error) { list.scrollToItem(0) }

    val idle = active == null && picking == null
    val viewed = checked
    val progress = viewed?.progress
    val allowed = documents.all { it != null } && NexusFirstWriting.validLimits(scopeLimits)&&NexusCreatorSpans.fromMiB(storageMiB)!=null
    Surface(Modifier.fillMaxSize()) {
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 18.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("E07   /   WRITING", Modifier.weight(1f), color = MaterialTheme.colorScheme.primary,
                    style = type.labelLarge)
                TextButton(onClick = ::back) {
                    Text(if (active != null) "Stop at boundary" else if (viewed != null) "Edit inputs"
                        else if (integrated) "Learning" else "Saved runs")
                }
            }
            Text(when {
                progress?.complete == true -> "Writing run retained"
                viewed != null -> "Review writing run"
                else -> "Full writing acquisition"
            }, style = type.headlineSmall)
            if(viewed?.shortcutSaved==false) Text("This review is available now, but its reopen shortcut could not be saved.",
                style=type.bodySmall)
            if (active != null) {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text(status, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, style = type.bodyMedium)
            }
            LazyColumn(Modifier.weight(1f), state = list, contentPadding = PaddingValues(vertical = 14.dp),
                verticalArrangement = Arrangement.spacedBy(14.dp)) {
                if (error.isNotBlank()) item {
                    Text(error, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
                }
                if (viewed == null) {
                    if (integrated) item {
                        OutlinedButton(enabled = idle && consent == null, onClick = { composing = NexusWritingDraft.Editor() }) {
                            Text("Write examples here")
                        }
                        TextButton(enabled = idle && consent == null, onClick = ::reopenReview) {
                            Text("Reopen last reviewed Writing run")
                        }
                        TextButton(enabled = idle && consent == null, onClick = {reopenAuthored()}) {
                            Text("Reopen saved Nexus examples")
                        }
                        course?.let{selected->
                            Text("Saved course · page ${selected.page+1} of ${selected.pages} · aligned records ${selected.first+1}–${selected.end} of ${selected.total}",style=type.bodySmall)
                            Row {
                                TextButton(enabled=idle&&consent==null&&selected.page>0,onClick={reopenAuthored(selected.page-1)}){Text("Previous course page")}
                                TextButton(enabled=idle&&consent==null&&selected.page+1<selected.pages,onClick={reopenAuthored(selected.page+1)}){Text("Next course page")}
                            }
                        }
                        if(reopened!=null)Text("Selection restored. Review its original documents before continuing.",
                            style=type.bodySmall)
                        Text("Save your own examples privately in Nexus or choose existing device files. Review the exact originals before approving learning.",
                            style = type.bodySmall)
                    }
                    item {
                        Text("When importing, use four different local UTF-8 text files, not a component study. Put complete aligned examples in each file, in the same order.", style = type.bodyMedium)
                        Text("Each bullet separates lines. Use complete UTF-8 fields, one per line. No headings, blank lines, byte-order mark or extra fields. Keep answers distinct from inputs.",
                            Modifier.padding(top = 6.dp), style = type.bodySmall)
                    }
                    items(Role.entries, key = { it.name }) { role ->
                        val uri = documents[role.ordinal]
                        HorizontalDivider()
                        Text("0" + (role.ordinal + 1) + "   " + role.title, Modifier.padding(top = 10.dp), style = type.titleMedium)
                        Text(role.lines, style = type.bodyMedium)
                        if (uri != null) {
                            // A label from the picker only. Do not query or open
                            // the original before explicit inspection consent.
                            val leaf = uri.lastPathSegment?.substringAfterLast('/')?.substringAfterLast(':')
                            Text(if (NexusPrivateWritingOriginals.owns(app, uri)) "Saved privately in Nexus"
                                else leaf?.takeIf(NexusFirstWriting::validLimits)?.take(96) ?: "Document selected",
                                style = type.bodySmall)
                            if (role in authored) Text("Saved from the editor · exact text checked again on inspection",
                                style = type.bodySmall)
                        }
                        OutlinedButton(enabled = idle, onClick = {
                            picking = role
                            try { picker.launch(arrayOf("text/*", "application/octet-stream")) }
                            catch (_: Exception) { picking = null; error = "The local document picker is unavailable." }
                        }) { Text((if (uri == null) "Choose " else "Replace ") + role.title.lowercase() + " file") }
                    }
                    item {
                        if(integrated) TextButton(enabled=idle&&consent==null,onClick={limitsVisible=!limitsVisible}){
                            Text(if(limitsVisible)"Hide study options" else "Adjust permission or storage")
                        }
                        if(!integrated || limitsVisible){
                            OutlinedTextField(value=limits,onValueChange={if(it.length<=NexusFirstWriting.BOUNDARY_BYTES)limits=it},
                                modifier=Modifier.fillMaxWidth(),enabled=idle,singleLine=true,
                                label={Text(if(integrated)"Optional additional restrictions" else "Known limits of these examples")},
                                supportingText={Text("One line · "+NexusCorpusProtocol.utf8(limits.trim()).size+" / 2048 UTF-8 bytes")},
                                isError=limits.isNotEmpty()&&!NexusFirstWriting.validLimits(limits))
                            NexusLearningStorageUi(storageMiB,{storageMiB=it},idle&&consent==null)
                            Text("To resume a previous run, keep the same files, roles and limits.",style=type.bodySmall)
                        }
                    }
                    item {
                        Button(enabled = idle && allowed, onClick = { consent = WritingConsent.INSPECT }) {
                            Text("Review inspection")
                        }
                    }
                    if(showAdvanced){
                        item { Column { NexusEntailmentUi() } }
                        item { Column { NexusTextFoundationChoice("E07");NexusComponentFocus("E07");NexusWritingCapacity();NexusArchitectureGrowthUi("E07");NexusEditionBudgetUi("E07");NexusLearningExperimentUi("E07");NexusPortableLearningUi("E07");NexusProbeUi("E07") } }
                    }
                } else {
                    item {
                        Text(if (progress == null) "No enrolled training step yet." else "Saved step " + progress.step + " of " + NexusWritingIntake.courseSteps(checkNotNull(viewed).source.records),
                            style = type.titleMedium)
                        Text(when {
                            progress?.complete != true -> "Seven stages: plan, revise a plan, write, edit, repair, recover a plan from text and check continuity. This does not issue a file."
                            progress.candidate() == null -> "Training ended without a verified production source. This run cannot supply a first edition."
                            else -> if((course?.pages?:0)>1) "This course page finished. Prepare and independently retain its edition before continuing to the next page. This is not completion or qualification of the whole course." else "Training finished. Check Results for preparation and trial status. A saved checkpoint does not establish independent qualification."
                        }, style = type.bodyMedium)
                        if (progress?.complete == true)
                            Button(enabled = idle, onClick = { exit(progress.candidate()) }) {
                                Text(if(!showAdvanced&&progress.candidate()==null)"Done"
                                    else if (integrated) "Check Writing preparation and output" else "Check saved E07 runs")
                            }
                    }
                    item {
                        Text("Aligned examples per task · " + viewed.source.records, style = type.titleMedium)
                        Text(viewed.selection.boundaries, style = type.bodyMedium)
                        Text("Private learning storage · "+NexusCreatorSpans.label(viewed.selection.maximumStorageBytes),style=type.bodyMedium)
                        Text("Run · " + viewed.source.job, style = type.bodySmall)
                        CreatorPin("Selection", viewed.source.binding)
                        if (progress != null) {
                            CreatorPin("Signed request", progress.request)
                            CreatorPin("Retained checkpoint", progress.checkpoint)
                        }
                    }
                    items(Role.entries, key = { it.name }) { role ->
                        CreatorPin(role.title + " · original SHA-256", viewed.source.hashes[role.ordinal])
                    }
                    if (progress?.complete != true) item {
                        Button(enabled = idle, onClick = { consent = WritingConsent.TRAIN }) {
                            Text(if (progress == null) "Review private learning" else "Review resume")
                        }
                    }
                }
            }
        }
    }

    consent?.let { action ->
        val inspecting = action == WritingConsent.INSPECT
        // Keep this selection only in this exact confirmation dialog. Lazy
        // item disposal cannot silently discard it between inspect and sign,
        // and neither recreation nor a separate campaign inherits it.
        var choice by remember(action, viewed?.source?.binding) {
            mutableStateOf(if (!inspecting && viewed != null && progress == null)
                NexusLearningExperiment.WritingChoice(viewed.source.job, viewed.source.binding,
                    viewed.selection.maximumStorageBytes) else null)
        }
        var advanced by remember(action, viewed?.source?.binding) { mutableStateOf(false) }
        AlertDialog(onDismissRequest = { consent = null },
            title = { Text(if (inspecting) "Inspect these four originals?" else "Authorize private writing acquisition?") },
            text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (inspecting) {
                        Text("Only choose local examples you may use and retain. Exclude sealed tests, evaluation material and secrets.")
                        Text("Nexus will retain read access to these four documents, check their complete text and look for this exact run. If the complete course is too large for one enrollment, it will privately prepare exact aligned pages and keep their source membership. This does not start learning.")
                    } else {
                        Text("Authorize up to " + (NexusWritingIntake.courseSteps(checkNotNull(viewed).source.records) - (progress?.step ?: 0)) +
                            " remaining steps in groups of four. Stop at a checkpoint on request. The usual three-minute pause applies unless you separately authorized a continuous improvement campaign.")
                        Text("Nexus retains the original texts, stated limits and signed learning records privately. A later authorized first edition includes these originals. Private learning storage limit: "+
                            NexusCreatorSpans.label(checkNotNull(viewed).selection.maximumStorageBytes)+".")
                        Text("This consent covers only this run. Any independent review and activation need separate approval.")
                        CreatorPin("Exact selection", checkNotNull(viewed).source.binding)
                        choice?.let { selected ->
                            if (!advanced) {
                                TextButton(onClick = { advanced = true }) { Text("One-run computation options") }
                            } else {
                                NexusLearningExperiment.writingChoices(selected) { choice = it }
                                TextButton(onClick = {
                                    choice = selected.copy(units = null, matrix = null, optimizer = null)
                                    advanced = false
                                }) { Text("Remove one-run changes") }
                            }
                        }
                    }
                }
            }, confirmButton = {
                Button(enabled = idle, onClick = { confirm(action, choice) }) {
                    Text(if (inspecting) "Confirm rights & inspect" else if (progress == null) "Learn privately" else "Resume privately")
                }
            }, dismissButton = { TextButton(onClick = { consent = null }) { Text("Cancel") } })
    }
}
