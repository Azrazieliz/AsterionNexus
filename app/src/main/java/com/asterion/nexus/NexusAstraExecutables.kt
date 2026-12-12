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
            Text("Choose a workspace. A file type alone isn’t an acquired Executable.",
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
internal fun NexusKnowledgeChoices(activity: Activity, close: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text("New Knowledge") }, text = {
        LazyColumn(Modifier.heightIn(max = 440.dp)) {
            item {
                Text("Choose a type to prepare in File Creator. No personal content is prefilled. The shared Identification Taxonomy has its own review tools.",
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 10.dp))
            }
            items(NexusAstraExecutables.knowledge.entries.toList(), key = { it.key }) { (code, name) ->
                HorizontalDivider()
                if (!NexusCreatorEntry.draft(code)) NexusTaxonomyActions(activity, close)
                else Row(Modifier.fillMaxWidth().clickable {
                    close()
                    activity.startActivity(NexusCreatorActivity.forType(activity, code))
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
                                     all: () -> Unit, pick: () -> Unit) {
    val activity = LocalContext.current as Activity
    val app = activity.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val type = MaterialTheme.typography
    val profile = mode.profile
    var creating by remember(profile) { mutableStateOf(false) }
    var epoch by remember { mutableIntStateOf(0) }
    var saved by remember(profile) { mutableStateOf<NexusAstraExecutables.Saved?>(null) }
    var reading by remember(profile) { mutableStateOf<CancellationSignal?>(null) }
    var message by remember(profile) { mutableStateOf("") }
    val ready = idle && reading == null
    DisposableEffect(lifecycle, profile) {
        val observer = LifecycleEventObserver { _, event ->
            if (event == Lifecycle.Event.ON_RESUME) epoch++
            if (event == Lifecycle.Event.ON_STOP) reading?.cancel()
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); reading?.cancel() }
    }
    LaunchedEffect(profile, epoch) {
        saved = null
        try { saved = withContext(Dispatchers.IO) { NexusAstraExecutables.index(app, profile) } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { saved = NexusAstraExecutables.Saved(emptyList(), 1) }
    }

    fun open(pin: Binding) {
        if (reading != null || pin.profile != profile || !idle) return
        val signal = CancellationSignal()
        reading = signal
        message = "Checking the selected revision…"
        scope.launch {
            try {
                val intent = withContext(Dispatchers.IO) {
                    NexusAstraExecutables.opening(app, pin, signal) { label ->
                        activity.runOnUiThread { if (reading === signal && !signal.isCanceled) message = label }
                    }
                }
                signal.throwIfCanceled()
                if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                    activity.startActivity(intent)
                    message = ""
                } else message = "Return to the workspace and reopen this revision."
            } catch (e: CancellationException) { throw e }
            catch (_: LinkageError) { message = "The native runtime could not load." }
            catch (_: Exception) {
                message = if (signal.isCanceled) "Stopped." else "This exact revision couldn’t be verified. No alternate file was opened."
            } finally { if (reading === signal) reading = null }
        }
    }

    if (creating) NexusKnowledgeChoices(activity) { creating = false }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(onClick = all, enabled = ready) { Text("‹  All Executables") }
        Text(profile + "  /  " + mode.title, style = type.titleLarge)
        Text(project, style = type.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (profile == "E09") {
            Button(onClick = { creating = true }, enabled = ready, modifier = Modifier.fillMaxWidth()) { Text("New Knowledge") }
            Text("Local evidence can be prepared without E09. Construction through E09 needs a matching signed run.",
                style = type.bodyMedium)
        }
        if (profile == "E08") {
            TextButton(onClick = {
                activity.startActivity(Intent(activity, NexusNativeReferenceActivity::class.java))
            }, enabled = ready) { Text("Review retained reference pairs") }
        }
        OutlinedButton(onClick = pick, enabled = ready, modifier = Modifier.fillMaxWidth()) {
            Text("Open " + profile + " .asterion file")
        }
        val matches = saved
        if (matches == null || reading != null) LinearProgressIndicator(Modifier.fillMaxWidth())
        if (message.isNotBlank()) Text(message, style = type.bodyMedium)
        if (reading != null) TextButton(onClick = { reading?.cancel() }) { Text("Stop verification") }
        if (matches != null) {
            if (matches.unavailable > 0) TextButton(onClick = { epoch++ }, enabled = ready) {
                Text("Some editions couldn’t be indexed. Retry")
            }
            if (matches.files.isEmpty()) Text("No " + profile + " edition indexed in saved packs or first editions.",
                style = type.bodyMedium)
            else {
                Text("Saved editions · independent of projects", style = type.labelLarge)
                matches.files.forEach { pin ->
                    TextButton(onClick = { open(pin) }, enabled = ready) {
                        Text((if (pin.kind == "pack") "Verify pack and open" else "Inspect private edition") +
                            " · " + pin.revision.take(16))
                    }
                }
            }
        }
        TextButton(enabled = ready, onClick = {
            activity.startActivity(NexusFirstFilesActivity.forExecutable(activity, profile))
        }) { Text(if (profile == "E07") "Writing acquisition & first edition"
            else "First edition · check saved " + profile + " runs") }
        if (matches != null) {
            if (matches.componentStudy)
                Text("Private study · " + NexusCreatorFit.component(profile), style = type.bodyMedium)
            else Text("This runtime cannot train a new component.", style = type.bodyMedium)
        }
        if (profile == "E09" && matches?.constructions == true)
            TextButton(enabled = ready, onClick = {
                activity.startActivity(NexusCreatorActivity.forConstructions(activity))
            }) { Text("Inspect construction studies") }
        if (matches != null && profile in NexusCreatorJobs.studyProfiles && matches.hasStudy != false)
            TextButton(enabled = ready, onClick = {
                activity.startActivity(NexusCreatorActivity.forStudies(activity, profile))
            }) { Text(if (matches.hasStudy == true) "Inspect " + profile + " private studies"
                else "Couldn’t read all studies. Check jobs") }
        TextButton(enabled = ready, onClick = {
            activity.startActivity(NexusCreatorActivity.forType(activity, profile))
        }) { Text(if (matches?.componentStudy == true) "Prepare inputs for " + profile else "Prepare " + profile + " evidence") }
    }
}
