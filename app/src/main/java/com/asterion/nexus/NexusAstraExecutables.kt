package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.CancellationSignal
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.asterion.nexus.NexusPrivateReviewSource.Binding
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The roster describes types, not acquired files. The only private
 * file shortcuts here are previously indexed editions. A private study
 * can lead to filtered job history, never a package opening. */
internal object NexusAstraExecutables {
    val knowledge get() = NexusInitialBaselines.profiles.filterKeys { it.startsWith("K") }
    data class Saved(val files: List<Binding>, val unavailable: Int, val componentStudy: Boolean = false,
                     val hasStudy: Boolean? = null, val constructions: Boolean = false)

    fun index(c: Context, profile: String): Saved {
        require(profile in NexusExecutableStream.roles)
        var unavailable = 0
        val files = mutableListOf<Binding>()
        val packs = try { NexusExecutablePack.installed(c) { unavailable++ } }
            catch (_: Exception) { unavailable++; emptyList() }
        for (pack in packs) {
            val row = pack.files.singleOrNull { it.profile == profile } ?: continue
            files.add(Binding("pack", pack.id, row.namespace, row.profile, row.revision, row.sha256, row.bytes))
        }
        val editions = try { NexusFirstFiles.entries(c) } catch (_: Exception) { unavailable++; emptyList() }
        for (row in editions) {
            if (row.optBoolean("incomplete")) { unavailable++; continue }
            if (row.optString("profile") == profile) files.add(NexusFirstFiles.binding(row))
        }
        val hasStudy = if (profile !in NexusCreatorJobs.studyProfiles) false
            else try { NexusCreatorJobs.hasStudy(c, profile) } catch (_: Exception) { null }
        val constructions = try {
            profile == "E09" && NexusCreatorCore.inductionAvailable() &&
                NexusCreatorJobs.history(c).tasks.any(NexusCreatorInduction::candidate)
        } catch (_: Exception) { false } catch (_: LinkageError) { false }
        return Saved(files, unavailable, NexusCreatorJobs.acquisitionAvailable(), hasStudy, constructions)
    }

    /** Do not use a previous index read to waive verification of a pack, or
     * silently substitute a later file for the selected revision. */
    fun opening(c: Context, selected: Binding, signal: CancellationSignal, progress: (String) -> Unit): Intent {
        signal.throwIfCanceled()
        require(selected.profile in NexusExecutableStream.roles)
        val intent = when (selected.kind) {
            "pack" -> {
                NexusExecutablePack.verify(c, selected.key, signal, progress)
                NexusExecutablePack.opening(c, selected.key, selected.profile)
            }
            "first" -> {
                val row = NexusFirstFiles.receipt(c, selected.key)
                require(NexusFirstFiles.binding(row) == selected)
                NexusPrivateReviewSource.intent(c, selected, row.getJSONObject("trust"))
            }
            else -> error("Not a saved executable")
        }
        signal.throwIfCanceled()
        require(NexusPrivateReviewSource.parse(c, checkNotNull(intent.data)) == selected)
        return intent
    }
}

@Composable
internal fun NexusExecutableChooser(modes: List<NexusAstraProfiles.Mode>, modifier: Modifier,
                                    select: (NexusAstraProfiles.Mode) -> Unit) {
    val type = MaterialTheme.typography
    LazyColumn(modifier, contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 14.dp, bottom = 100.dp)) {
        item {
            Text("Astra", style = type.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text("Executables", style = type.headlineSmall)
            Text("Choose an integrated intelligence to use or train.",
                Modifier.padding(vertical = 10.dp), style = type.bodyMedium)
        }
        items(modes, key = { it.profile }) { mode ->
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().clickable { select(mode) }.heightIn(min = 56.dp).padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(mode.profile, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)
                Text(mode.title, Modifier.weight(1f), style = type.titleMedium)
                Text("›", style = type.titleLarge)
            }
        }
    }
}

/** K07 is the runtime's identity authority, not a document to draft.
 * This rule also covers direct type shortcuts and retained legacy jobs.
 * Navigation never transfers a draft selection, a grant or an identity. */
internal object NexusCreatorEntry {
    fun target(profile: String): Class<*> {
        require(profile in NexusInitialBaselines.profiles)
        return if (profile == "K07") NexusNativeReferenceActivity::class.java else NexusCreatorActivity::class.java
    }

    fun draft(profile: String) = profile in NexusInitialBaselines.profiles &&
        target(profile) == NexusCreatorActivity::class.java
}

@Composable
internal fun NexusTaxonomyActions(activity: Activity, close: () -> Unit = {}) {
    val type = MaterialTheme.typography
    fun open(intent: Intent) {
        close()
        activity.startActivity(intent)
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Text("K07  " + NexusAstraExecutables.knowledge.getValue("K07"), style = type.titleMedium)
        Text("Identification uses this shared taxonomy. Reviewing a reference does not change canonical identities.",
            style = type.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick = { open(NexusCreatorActivity.forType(activity, "K07")) }) {
            Text("Review E08 reference pairs")
        }
        TextButton(onClick = {
            open(Intent(activity, NexusNativeAcquisitionActivity::class.java)
                .putExtra(NexusNativeAcquisitionActivity.EXTRA_RESEARCH_ONLY, true))
        }) { Text("Reviewed rosters and K07 admission") }
        TextButton(onClick = { open(Intent(activity, NexusNativeMigrationActivity::class.java)) }) {
            Text("K07 migration and status")
        }
        Text("Admission and migration each require separate authority.", style = type.bodySmall)
    }
}

@Composable
internal fun NexusKnowledgeChoices(activity: Activity, projectId: String? = null, close: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text("New Knowledge") }, text = {
        LazyColumn(Modifier.heightIn(max = 440.dp)) {
            item {
                Text("Choose the Knowledge type for File Creator. The shared Identification Taxonomy has its own review and admission tools.",
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 10.dp))
            }
            items(NexusAstraExecutables.knowledge.entries.toList(), key = { it.key }) { (code, name) ->
                HorizontalDivider()
                if (!NexusCreatorEntry.draft(code)) NexusTaxonomyActions(activity, close)
                else Row(Modifier.fillMaxWidth().clickable {
                    close()
                    activity.startActivity(NexusKnowledgeCreationActivity.intent(activity, code).putExtra("project",projectId))
                }.heightIn(min = 48.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(code, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)
                    Text(name, Modifier.padding(start = 14.dp), style = MaterialTheme.typography.titleMedium)
                }
            }
        }
    }, confirmButton = { TextButton(onClick = close) { Text("Back") } })
}

@Composable
internal fun NexusExecutableCommands(mode: NexusAstraProfiles.Mode, project: String, idle: Boolean,
                                     all: () -> Unit, open: (NexusIntegratedExecutables.Revision) -> Unit, projectId: String? = null) {
    val activity = LocalContext.current as Activity
    val app = activity.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val profile = mode.profile
    var epoch by remember { mutableIntStateOf(0) }
    var status by remember(profile) { mutableStateOf<NexusIntegratedExecutables.Status?>(null) }
    var current by remember(profile) { mutableStateOf<NexusIntegratedExecutables.Revision?>(null) }
    var failure by remember(profile) { mutableStateOf("") }
    var knowledge by remember(profile) { mutableStateOf(false) }
    if (knowledge) NexusKnowledgeChoices(activity,projectId) { knowledge = false }
    DisposableEffect(lifecycle, profile) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_RESUME) epoch++ }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer) }
    }
    LaunchedEffect(profile, epoch) {
        val signal = CancellationSignal()
        status = null
        try {
            current = withContext(Dispatchers.IO) { NexusIntegratedExecutables.reconcile(app, profile, signal) }
            status = withContext(Dispatchers.IO) { NexusIntegratedExecutables.status(app, profile, signal) }
            failure = ""
        } catch (cancel: CancellationException) { signal.cancel(); throw cancel }
        catch (_: LinkageError) { failure = "The native runtime is unavailable." }
        catch (problem: Exception) { failure = problem.message ?: "This intelligence could not initialize." }
    }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        TextButton(onClick = all, enabled = idle) { Text("‹  All Executables") }
        Text(mode.title, style = MaterialTheme.typography.headlineSmall)
        Text(project, style = MaterialTheme.typography.bodyMedium)
        val observed = status
        if (observed == null && failure.isBlank()) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (failure.isNotBlank()) Text(failure, color = MaterialTheme.colorScheme.error)
        if (observed != null) {
            Text(when (observed.phase) {
                NexusIntegratedExecutables.Phase.INITIALIZING -> "Initializing…"
                NexusIntegratedExecutables.Phase.NEEDS_LEARNING -> "Initialized · learned state needed"
                NexusIntegratedExecutables.Phase.PREPARING -> "Learned checkpoint retained · preparing usable state"
                NexusIntegratedExecutables.Phase.PENDING_COMPARISON -> "Operational revision ready · improvement comparison pending"
                NexusIntegratedExecutables.Phase.READY -> "Ready"
                NexusIntegratedExecutables.Phase.LEARNING -> "Learning · previous usable state retained"
                NexusIntegratedExecutables.Phase.INTERRUPTED -> "Learning paused · checkpoint retained"
                NexusIntegratedExecutables.Phase.UNAVAILABLE -> "Unavailable"
            }, style = MaterialTheme.typography.titleMedium)
            if (observed.detail.isNotBlank()) Text(observed.detail)
        }
        val selected = current
        if (selected != null) Button(onClick = { open(selected) }, enabled = idle,
            modifier = Modifier.fillMaxWidth()) { Text("Use " + mode.title) }
        if (profile == "E09") Button(onClick = { knowledge = true }, enabled = idle,
            modifier = Modifier.fillMaxWidth()) { Text("Create Knowledge") }
        OutlinedButton(onClick = {
            activity.startActivity(NexusExecutableLearningActivity.intent(activity, profile))
        }, enabled = idle, modifier = Modifier.fillMaxWidth()) { Text("Learn from approved originals") }
        TextButton(onClick = {
            activity.startActivity(NexusExecutableResultsActivity.intent(activity, profile,projectId))
        }, enabled = idle) { Text("Retained results") }
        if (profile == "E08") TextButton(onClick = {
            activity.startActivity(Intent(activity, NexusNativeReferenceActivity::class.java))
        }, enabled = idle) { Text("Review reference pairs") }
        TextButton(onClick = { epoch++ }, enabled = idle) { Text("Refresh state") }
    }
}
