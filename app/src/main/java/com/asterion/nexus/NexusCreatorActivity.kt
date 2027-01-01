package com.asterion.nexus

import android.content.Intent
import android.os.Bundle
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import com.asterion.nexus.NexusCreatorTask.Original
import com.asterion.nexus.NexusCreatorTask.Setup
import com.asterion.nexus.NexusCreatorTask.Stage
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

/** Private draft only. A configuration change can retain it, but a launch
 * intent or restored Bundle is never permission to start work. */
internal class NexusCreatorDraft : ViewModel() {
    var profile by mutableStateOf("")
    var objective by mutableStateOf("")
    var originals by mutableStateOf<List<Original>>(emptyList())
    var adding by mutableStateOf(false)
    var repair by mutableStateOf<NexusCreatorTask?>(null)
    val limit get() = if (profile == "K06") 1 else Int.MAX_VALUE
    fun clear() { profile = ""; objective = ""; originals = emptyList() }
}

class NexusCreatorActivity : ComponentActivity() {
    companion object {
        private const val EXTRA_TYPE = "nexus.creator.initial-type"
        private const val EXTRA_STUDIES = "nexus.creator.studies"
        private const val EXTRA_CONSTRUCTIONS = "nexus.creator.constructions"
        private const val EXTRA_APPROVED_RUNS = "nexus.creator.approved-runs"
        /** Selection only. Never accept objectives, source URIs, approval or
         * automatic actions from an Intent, even from another app screen. */
        fun forType(context: android.content.Context, profile: String): Intent {
            return Intent(context, NexusCreatorEntry.target(profile)).apply {
                if (NexusCreatorEntry.draft(profile)) putExtra(EXTRA_TYPE, profile)
            }
        }

        /** A filter only. No source study is selected and no consent is carried. */
        fun forConstructions(context: android.content.Context) =
            forType(context, "E09").putExtra(EXTRA_CONSTRUCTIONS, true)

        /** Navigation only. Show the unfiltered retained setup shelf, not
         * a selected target, task or authorization. */
        fun forApprovedRuns(context: android.content.Context) =
            Intent(context, NexusCreatorActivity::class.java).putExtra(EXTRA_APPROVED_RUNS, true)

        /** A filter only. No observation or continuation is requested. */
        fun forStudies(context: android.content.Context, profile: String): Intent {
            require(profile in NexusCreatorJobs.studyProfiles)
            return forType(context, profile).putExtra(EXTRA_STUDIES, true)
        }
    }

    private var foreground by mutableIntStateOf(0)
    override fun onResume() { super.onResume(); foreground++ }
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val draft = ViewModelProvider(this)[NexusCreatorDraft::class.java]
        val profile = intent.getStringExtra(EXTRA_TYPE)?.takeIf(NexusCreatorEntry::draft).orEmpty()
        if (savedInstanceState == null) draft.profile = profile
        val studies = if (profile == "E09" && intent.getBooleanExtra(EXTRA_CONSTRUCTIONS, false))
            NexusCreatorOperator.COMPONENT else profile.takeIf {
                it in NexusCreatorJobs.studyProfiles && intent.getBooleanExtra(EXTRA_STUDIES, false)
            }
        val approvedRuns = intent.getBooleanExtra(EXTRA_APPROVED_RUNS, false)
        setContent { NexusSkin { Creator(draft, studies, approvedRuns) } }
    }

    private fun acquisition(job: String? = null) {
        startActivity(Intent(this, NexusNativeAcquisitionActivity::class.java).apply {
            if (job != null) putExtra(NexusNativeAcquisitionActivity.EXTRA_FOCUS_JOB, job)
        })
    }

    @Composable private fun Creator(draft: NexusCreatorDraft, studies: String?, approvedRuns: Boolean) {
        val scope = rememberCoroutineScope()
        val app = applicationContext
        val changes by NexusCreatorJobs.changes.collectAsState()
        var history by remember { mutableStateOf<NexusCreatorJobs.History?>(null) }
        var setups by remember { mutableStateOf<List<Setup>?>(null) }
        var readError by remember { mutableStateOf(false) }
        var setupError by remember { mutableStateOf(false) }
        var pane by rememberSaveable { mutableStateOf(if (approvedRuns) "Signed runs" else if (studies == null) "New" else "Jobs") }
        var filter by rememberSaveable { mutableStateOf(studies) }
        var selected by rememberSaveable { mutableStateOf<String?>(null) }
        var choosing by remember { mutableStateOf(false) }
        var pickingRole by remember { mutableStateOf(false) }
        var confirming by remember { mutableStateOf(false) }
        var learning by remember { mutableStateOf(false) }
        var fitAvailable by remember { mutableStateOf<Boolean?>(null) }
        var inspection by remember { mutableStateOf<CancellationSignal?>(null) }
        DisposableEffect(Unit) { onDispose { inspection?.cancel() } }
        var existing by remember { mutableStateOf<Setup?>(null) }
        var resume by remember { mutableStateOf<NexusCreatorTask?>(null) }
        var busy by remember { mutableStateOf(false) }
        var error by remember { mutableStateOf("") }
        val colors = MaterialTheme.colorScheme
        val type = MaterialTheme.typography
        val now = history
        val active = now?.tasks?.singleOrNull { it.id == selected }

        LaunchedEffect(draft.profile, selected, active?.acquire, foreground) {
            fitAvailable = null
            if ((selected == null && draft.profile.startsWith("E")) || active?.acquire == true)
                fitAvailable = withContext(Dispatchers.IO) { NexusCreatorJobs.acquisitionAvailable() }
        }
        LaunchedEffect(changes, foreground) {
            try {
                history = withContext(Dispatchers.IO) { NexusCreatorJobs.history(app) }
                readError = false
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { readError = true }
        }
        // Refresh retained eligibility only when this pane is explicitly opened.
        LaunchedEffect(pane, foreground) {
            if (pane != "Signed runs") return@LaunchedEffect
            setups = null
            setupError = false
            try { setups = withContext(Dispatchers.IO) { NexusCreatorJobs.setups(app) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { setupError = true }
        }

        fun <T> work(failure: String, action: () -> T, done: (T) -> Unit = {}) {
            if (busy) return
            busy = true
            error = ""
            scope.launch {
                try { done(withContext(Dispatchers.IO) { action() }) }
                catch (cancelled: CancellationException) { throw cancelled }
                catch (_: LinkageError) { error = "The native runtime could not load." }
                catch (_: Exception) { error = failure; foreground++ }
                finally { busy = false }
            }
        }
        fun focus(id: String) {
            selected = id
            pane = "Jobs"
            error = ""
        }
        fun leaveDetail() { inspection?.cancel(); selected = null; error = "" }
        val documents = rememberLauncherForActivityResult(NexusCreatorDocuments()) { result ->
            val previous = draft.repair
            val adding = draft.adding
            draft.repair = null
            draft.adding = false
            if (result.isNotEmpty()) {
                when {
                    previous != null -> work("Choose only the exact original documents. Their read permissions must be persistent.",
                        { NexusCreatorJobs.restore(app, previous, result) }) { foreground++ }
                    !adding -> error = "Selection expired. Choose the documents again."
                    draft.profile == "K06" && result.distinct().size > draft.limit - draft.originals.size -> error = "This calibrated ZIP draft accepts one exact archive."
                    else -> work("Choose local, readable documents from a persistent Android provider.",
                        { creatorDocuments(app, result) }) { rows ->
                        draft.originals = (draft.originals + rows).distinctBy { it.uri }
                    }
                }
            }
        }
        fun choose(repair: NexusCreatorTask? = null) {
            draft.repair = repair
            draft.adding = repair == null
            try { documents.launch(arrayOf("*/*")) }
            catch (_: Exception) {
                draft.repair = null
                draft.adding = false
                error = "The Android document picker is unavailable."
            }
        }

        if (choosing) CreatorLibrary(draft.originals, draft.limit, {
            draft.originals = it
            choosing = false
        }) { choosing = false }
        if (pickingRole) Roles(this, { role ->
            if (role == "K06" && draft.originals.size > 1)
                error = "Remove the other originals before choosing Motion. This pass accepts one calibrated ZIP."
            else { draft.profile = role; error = "" }
            pickingRole = false
        }) { pickingRole = false }
        if (confirming || resume != null) {
            val previous = resume
            val setup = previous?.setup ?: existing
            val profile = previous?.profile ?: setup?.profile ?: draft.profile
            val objective = previous?.objective ?: setup?.identity ?: draft.objective.trim()
            val originals = previous?.originals ?: if (setup == null) draft.originals else emptyList()
            val acquire = previous?.acquire ?: learning
            var permission by remember { mutableStateOf(false) }
            fun dismiss() { confirming = false; existing = null; resume = null; learning = false }
            AlertDialog(onDismissRequest = ::dismiss, title = {
                Text(if (previous == null) "Start on this device?" else "Resume this run?")
            }, text = {
                Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(roleTitle(profile), style = type.titleMedium)
                    Text(objective)
                    if (setup != null) {
                        SetupIdentity(setup)
                        Text("Use only this signed run’s fixed evidence and limits. It can fit parameters and advance native construction. Publication needs separate approval.")
                    } else {
                        OriginalRoster(originals)
                        Text("Retain read access to these originals for recovery.")
                        if (acquire) {
                            Text(NexusCreatorFit.component(profile, currentPlan = previous == null), style = type.titleMedium)
                            if (previous != null) Text("Register any pending signed step and continue only the remaining steps of this study on these originals.")
                            else Text("Fit one component to only these originals.")
                            Text("The phone retains private study samples and optimizer state (up to 128 MiB of sample and state storage per run). No publication, benchmark or signed Executable.")
                            Text("16 steps · four resumable stages", style = type.labelLarge)
                            Text(NexusCreatorFit.needs(profile), style = type.bodySmall)
                            Row(Modifier.fillMaxWidth().toggleable(permission) { permission = it }.heightIn(min = 48.dp),
                                verticalAlignment = Alignment.CenterVertically) {
                                Checkbox(checked = permission, onCheckedChange = null)
                                Text("Allow this private learning step", Modifier.padding(start = 10.dp))
                            }
                        } else if (profile.startsWith("E"))
                            Text("Only bind and inspect the originals. No model fitting, publication or signed file creation.")
                        else Text(capability(profile))
                    }
                    Text("Work continues if you leave. You can stop or inspect it in Jobs.", style = type.bodyMedium)
                }
            }, confirmButton = {
                TextButton(enabled = !busy && (!acquire || permission && fitAvailable == true), onClick = {
                    dismiss()
                    work(if (setup == null) "Couldn’t open the exact originals. Check read access and available storage."
                        else "The retained run or its access changed. Reopen Acquisition.", {
                        if (previous != null) {
                            NexusCreatorJobs.resume(app, previous)
                            previous.id
                        } else NexusCreatorJobs.submit(app, profile, objective, originals, setup, acquire)
                    }) { id ->
                        if (previous == null && setup == null) draft.clear()
                        focus(id)
                    }
                }) { Text(if (acquire) "Allow and run" else if (previous == null) "Start" else "Resume") }
            }, dismissButton = { TextButton(onClick = ::dismiss) { Text("Back") } })
        }
        BackHandler(enabled = selected != null) { leaveDetail() }
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(horizontal = 18.dp)) {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Text("File Creator", Modifier.weight(1f), style = type.titleLarge)
                TextButton(onClick = { if (selected == null) finish() else leaveDetail() }) {
                    Text(if (selected == null) "Done" else if (filter != null) "Studies" else "All jobs")
                }
            }
            if (selected == null) Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (name in listOf("New", "Signed runs", "Jobs")) {
                    FilterChip(selected = name == pane, enabled = !busy, onClick = { pane = name; error = ""; if (name != "Jobs") filter = null },
                        label = { Text(if (name == "Jobs" && now != null && filter == null) "Jobs · " + now.tasks.size else name) })
                }
            }
            if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
            if (readError) TextButton(onClick = { foreground++ }) { Text("Couldn’t refresh job history. Retry") }
            if (error.isNotBlank()) Text(error, Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = colors.error)
            Spacer(Modifier.height(8.dp))
            when {
                selected != null && active == null -> {
                    if (now == null && !readError) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else TextButton(onClick = { foreground++ }) { Text("Job not available. Refresh") }
                }
                active != null -> Detail(active, busy || readError,
                    cancel = { work("Couldn’t record cancellation. Check storage and retry.", { NexusCreatorJobs.cancel(app, active) }) },
                    resume = { resume = active },
                    repair = { choose(active) }, fitAvailable = fitAvailable,
                    inspect = {
                        val signal = CancellationSignal()
                        inspection = signal
                        work("Couldn’t confirm publication of this exact revision. The previous receipt was kept.", {
                            NexusCreatorJobs.inspect(app, active, signal)
                        }) { inspection = null }
                    })
                pane == "Jobs" -> History(now, filter, { filter = null }, ::focus)
                pane == "Signed runs" -> SignedRuns(draft.profile, setups, setupError, now, ::focus) { setup ->
                    existing = setup
                    confirming = true
                }
                else -> NewFile(draft, busy, fitAvailable, { pickingRole = true }, { choosing = true }, { choose() }) {
                    learning = it
                    confirming = true
                }
            }
        }
    }

    /** A viewport only: all selected references remain in the task and
     * the user can inspect/remove any one without composing the entire roster. */
    @Composable private fun OriginalRoster(rows:List<Original>,remove:((Original)->Unit)?=null){
        val window=32
        var position by remember{mutableIntStateOf(0)}
        val first=minOf(position, maxOf(0,(rows.size-1)/window*window))
        val end=minOf(rows.size.toLong(),first.toLong()+window).toInt()
        for(i in first until end){
            val row=rows[i]
            Row(verticalAlignment=Alignment.CenterVertically){
                Text(row.label,Modifier.weight(1f))
                if(remove!=null)TextButton(onClick={remove(row)}){Text("Remove")}
            }
        }
        if(rows.size>window)Row(verticalAlignment=Alignment.CenterVertically){
            TextButton(onClick={position=maxOf(0,first-window)},enabled=first>0){Text("Previous")}
            Text("${first+1}–$end of ${rows.size}",Modifier.weight(1f))
            TextButton(onClick={position=end},enabled=end<rows.size){Text("Next")}
        }
    }

    @Composable private fun NewFile(draft: NexusCreatorDraft, busy: Boolean, fitAvailable: Boolean?, roles: () -> Unit,
                                    library: () -> Unit, documents: () -> Unit, start: (Boolean) -> Unit) {
        val selected = NexusCreatorEntry.draft(draft.profile)
        val eligible = selected && draft.objective.trim().length >= 2 && draft.originals.size in 1..draft.limit
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
            OutlinedButton(onClick = roles, modifier = Modifier.fillMaxWidth(), enabled = !busy) {
                Text(if (selected) roleTitle(draft.profile) else "Choose a file type", Modifier.weight(1f))
                Text(if (selected) "Change" else "16 types")
            }
            Text(if (selected) capability(draft.profile) else "Start with an objective and local originals. No prepared package is needed to begin.",
                style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            OutlinedTextField(draft.objective, { draft.objective = it }, enabled = !busy,
                modifier = Modifier.fillMaxWidth(), label = { Text("What should the file capture?") }, minLines = 2, maxLines = 5)
            Text("Originals · " + draft.originals.size + if(draft.profile=="K06")" / 1" else "", style = MaterialTheme.typography.titleMedium)
            if (draft.profile != "K06") Text("Local originals are read incrementally and pinned by exact content.", style = MaterialTheme.typography.bodySmall)
            OriginalRoster(draft.originals,if(busy)null else { row->draft.originals=draft.originals-row })
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(onClick = library, enabled = !busy, modifier = Modifier.weight(1f)) { Text("Library") }
                OutlinedButton(onClick = documents, enabled = !busy && draft.originals.size < draft.limit,
                    modifier = Modifier.weight(1f)) { Text("Device files") }
            }
            if (draft.profile.startsWith("E")) {
                when (fitAvailable) {
                    true -> {
                        Text(NexusCreatorFit.component(draft.profile), style = MaterialTheme.typography.titleMedium)
                        Text(NexusCreatorFit.needs(draft.profile), style = MaterialTheme.typography.bodyMedium)
                        Text("Experimental fit · " + NexusCreatorCurriculum.STEPS + " steps for up to " + NexusCreatorCurriculum.STEPS + " originals. For ordinary learning, use Train on the Executable. This private study is not a finished file.", style = MaterialTheme.typography.bodyMedium)
                        Button(onClick = { start(true) }, enabled = eligible && draft.originals.size <= NexusCreatorCurriculum.STEPS && !busy, modifier = Modifier.fillMaxWidth()) {
                            Text("Review private learning")
                        }
                    }
                    false -> Text("Initial learning is unavailable in this embedded runtime. Evidence intake is still available.",
                        style = MaterialTheme.typography.bodyMedium)
                    null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                OutlinedButton(onClick = { start(false) }, enabled = eligible && !busy, modifier = Modifier.fillMaxWidth()) {
                    Text("Review evidence only")
                }
            } else Button(onClick = { start(false) }, enabled = eligible && !busy, modifier = Modifier.fillMaxWidth()) {
                Text(if (draft.profile == "K06") "Review motion draft request" else "Review evidence request")
            }
            HorizontalDivider()
            Text("Native tools", style = MaterialTheme.typography.titleMedium)
            TextButton(onClick = { acquisition() }) { Text("Acquisition, review and recovery") }
            TextButton(onClick = { startActivity(Intent(this@NexusCreatorActivity, NexusFirstFilesActivity::class.java)) }) {
                Text("First editions and benchmarks")
            }
            Spacer(Modifier.height(8.dp))
        }
    }

    @Composable private fun SignedRuns(profile: String, rows: List<Setup>?, failed: Boolean, history: NexusCreatorJobs.History?,
                                        focus: (String) -> Unit, choose: (Setup) -> Unit) {
        // A selected type is a filter, never permission to use a signed run.
        val requested = profile.takeIf(NexusCreatorEntry::draft)
        var filter by remember(requested) { mutableStateOf(requested != null) }
        val visible = if (filter) rows?.filter { it.profile == requested } else rows
        LazyColumn(verticalArrangement = Arrangement.spacedBy(12.dp)) {
            item {
                Text("Continue an approved E09 acquisition and construction run. Each signed setup fixes its own objective and evidence.",
                    style = MaterialTheme.typography.bodyMedium)
            }
            if (requested != null) item {
                FilterChip(filter, onClick = { filter = !filter }, label = { Text(roleTitle(requested) + " only") })
            }
            if (failed) item { TextButton(onClick = { foreground++ }) { Text("Couldn’t read retained setups. Retry") } }
            else if (visible == null) item { LinearProgressIndicator(Modifier.fillMaxWidth()) }
            else if (visible.isEmpty()) item { Text(if (filter) "No eligible $requested run is retained."
                else "No eligible signed run is retained.") }
            else items(visible, key = { it.id }) { row ->
                val job = history?.tasks?.find { it.setup == row }
                Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    HorizontalDivider()
                    Text(roleTitle(row.profile), style = MaterialTheme.typography.titleMedium)
                    Text(row.identity, maxLines = 4, overflow = TextOverflow.Ellipsis)
                    Text("Run " + row.jobId.take(12) + " · Source " + row.revision.take(12), style = MaterialTheme.typography.labelLarge)
                    OutlinedButton(onClick = { if (job == null) choose(row) else focus(job.id) }) {
                        Text(if (job == null) "Review this run" else "Open job · " + job.stage.label)
                    }
                }
            }
            item { TextButton(onClick = { acquisition() }) { Text("Open native acquisition") } }
        }
    }

    @Composable private fun Detail(task: NexusCreatorTask, busy: Boolean, cancel: () -> Unit, resume: () -> Unit,
                                   repair: () -> Unit, fitAvailable: Boolean?, inspect: () -> Unit) {
        val type = MaterialTheme.typography
        val colors = MaterialTheme.colorScheme
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(roleTitle(task.profile), style = type.titleMedium)
            Text(task.objective)
            HorizontalDivider()
            Text(task.stage.label, style = type.titleLarge,
                color = if (task.stage == Stage.FAILED || task.stage == Stage.BLOCKED) colors.error else colors.primary)
            if (task.stage == Stage.RUNNING || task.stage == Stage.STOPPING) LinearProgressIndicator(Modifier.fillMaxWidth())
            Text(task.jobMessage(), Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            Text("Attempt " + task.attempt + " · " + timestamp(task.updated), style = type.bodySmall, color = colors.onSurfaceVariant)
            if (task.canCancel) OutlinedButton(onClick = cancel, enabled = !busy) { Text("Cancel work") }
            val external = task.originals.any { !it.uri.startsWith("content://" + packageName + ".library/") }
            if (!NexusCreatorEntry.draft(task.profile)) {
                // Older versions accepted K07 evidence requests that could never
                // become Creator files. Keep the receipt, never resubmit it.
                if (!task.inFlight) NexusTaxonomyActions(this@NexusCreatorActivity)
            } else if (task.acquire && !task.inFlight) {
                key(task) { CreatorFitStatus(task, !busy && fitAvailable == true, resume, repair.takeIf { external }) }
                if (fitAvailable == false) Text("This runtime cannot resume private learning.")
            } else if (task.canResume && !(task.profile == "K06" && task.setup == null && task.stage == Stage.PREPARED)) {
                Button(onClick = resume, enabled = !busy) { Text("Review and resume") }
                if (external) TextButton(onClick = repair, enabled = !busy) { Text("Restore document access") }
            }
            if (task.revision != null) {
                CreatorPin(if (task.stage == Stage.REVIEW) "Candidate revision" else "Retained revision", task.revision)
                CreatorPin("SHA-256", checkNotNull(task.sha256))
                Text("A retained revision is not a quality evaluation.", style = type.bodyMedium)
            }
            if (task.setup != null) {
                SetupIdentity(task.setup)
                if (task.stage == Stage.REVIEW && task.revision != null)
                    Button(onClick = inspect, enabled = !busy) { Text("Check publication receipt") }
                OutlinedButton(onClick = { acquisition(task.setup.jobId) }) { Text("Inspect run and review") }
            } else {
                if (task.profile == "K06" && !task.inFlight) CreatorMotionDraft(task)
                HorizontalDivider()
                Text("Originals", style = type.titleMedium)
                OriginalRoster(task.originals)
            }
            CreatorPin("Job", task.id)
            Spacer(Modifier.height(16.dp))
        }
    }
}

private fun timestamp(time: Long) = DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.SHORT).format(Date(time))
private fun roleTitle(code: String) = code + "  " + NexusInitialBaselines.profiles.getValue(code)
private fun capability(profile: String) = when (profile) {
    "K06" -> "Build an editable two-link motion draft from one calibrated ZIP (frames, rig, camera, clock and manifest; up to 16 MiB). This is not a signed Motion file."
    "E09" -> "Prepare a private Creator study. Issuing the first signed File Creator is separate and still requires independent Motion evidence and the signed predecessor chain."
    "E01", "E02", "E03", "E04", "E05", "E06", "E07", "E08" -> "Prepare local evidence. Signing and publication are separate from initial learning."
    else -> "Bind local originals to this objective. This step prepares evidence, not a signed file. Native construction requires a compatible signed run."
}

// A historical receipt can describe a once-resumable fit. Only a fresh
// inspection may offer continuation or resumption now.
private fun NexusCreatorTask.jobMessage() = if (acquire && stage == Stage.PREPARED)
    "Private study saved. Inspect the checkpoint for its current status." else message

@Composable private fun History(history: NexusCreatorJobs.History?, filter: String?, showAll: () -> Unit, focus: (String) -> Unit) {
    if (history == null) return
    val construction = filter == NexusCreatorOperator.COMPONENT
    val jobs = when {
        filter == null -> history.tasks
        construction -> history.tasks.filter(NexusCreatorInduction::candidate)
        else -> history.tasks.filter { NexusCreatorJobs.study(it, filter) }
    }
    LazyColumn {
        if (filter != null) item {
            Text(if (construction) "File Creator · construction studies" else "Private studies · " + roleTitle(filter),
                style = MaterialTheme.typography.titleMedium)
            Text(if (construction) "Choose a source to inspect its saved checkpoint. Only a verified, complete construction can supply an E09 study. Learning requires separate confirmation."
                else if (filter == "E03") "Inspect a retained mesh observation from a completed study. This shows the source, not a generated model."
                else "Open a saved study to inspect its exact checkpoint. A text continuation requires a compatible completed fit.",
                style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = showAll) { Text("Show all jobs") }
        }
        if (history.damaged > 0) item {
            Text("Unreadable records: " + history.damaged + ". The original data was kept.",
                color = MaterialTheme.colorScheme.error)
        }
        if (jobs.isEmpty()) item { Text(if (filter == null) "No readable Creator jobs yet."
            else if (construction) "No eligible source study was found."
            else "No readable private study for this type. Choose New to prepare inputs.") }
        items(jobs, key = { it.id }) { task ->
            Column(Modifier.fillMaxWidth().clickable { focus(task.id) }.padding(vertical = 12.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)) {
                Text(roleTitle(task.profile), style = MaterialTheme.typography.titleMedium)
                Text(task.objective, maxLines = 2, overflow = TextOverflow.Ellipsis)
                Text(task.stage.label + " · " + timestamp(task.updated), style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary)
                Text(task.jobMessage(), maxLines = 2, overflow = TextOverflow.Ellipsis, style = MaterialTheme.typography.bodySmall)
            }
            HorizontalDivider()
        }
    }
}

@Composable private fun Roles(activity: NexusCreatorActivity, choose: (String) -> Unit, close: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text("File type") }, text = {
        LazyColumn(Modifier.heightIn(max = 440.dp)) {
            for ((prefix, name) in listOf("K" to "Knowledge")) {
                item { Text(name, Modifier.padding(vertical = 8.dp), style = MaterialTheme.typography.labelLarge) }
                items(NexusInitialBaselines.profiles.keys.filter { it.startsWith(prefix)&&it !in setOf("K07","E08") }) { role ->
                    if (!NexusCreatorEntry.draft(role)) NexusTaxonomyActions(activity, close)
                    else Row(Modifier.fillMaxWidth().clickable { choose(role) }.padding(vertical = 14.dp)) {
                        Text(role, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)
                        Spacer(Modifier.width(14.dp))
                        Text(NexusInitialBaselines.profiles.getValue(role))
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = close) { Text("Back") } })
}

@Composable private fun SetupIdentity(value: Setup) {
    CreatorPin("Native run", value.jobId)
    CreatorPin("Source namespace", value.namespace)
    CreatorPin("Source revision", value.revision)
    CreatorPin("Target namespace", value.targetNamespace)
    CreatorPin("Creator job", value.targetJob)
}

@Composable internal fun CreatorPin(label: String, value: String) {
    SelectionContainer {
        Column {
            Text(label, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(value, style = MaterialTheme.typography.bodySmall, fontFamily = FontFamily.Monospace)
        }
    }
}
