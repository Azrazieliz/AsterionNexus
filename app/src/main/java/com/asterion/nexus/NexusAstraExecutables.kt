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
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.testTagsAsResourceId
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.unit.dp
import com.asterion.nexus.NexusPrivateReviewSource.Binding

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
            Text("Choose what you want to make or identify.",
                Modifier.padding(vertical = 10.dp), style = type.bodyMedium)
        }
        items(modes, key = { it.profile }) { mode ->
            HorizontalDivider()
            Row(Modifier.fillMaxWidth().clickable { select(mode) }.heightIn(min = 56.dp).padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                Text(mode.profile, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)
                Column(Modifier.weight(1f)) {
                    Text(mode.title, style = type.titleMedium)
                    Text(NexusFirstUse.guide(mode.profile).output, style = type.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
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
    var creatorDraft by remember{mutableStateOf(false)}
    if(creatorDraft)NexusCreatorTaxonomyDraftDialog(activity){creatorDraft=false}
    fun open(intent: Intent) {
        close()
        activity.startActivity(intent)
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 10.dp)) {
        Text("K07  " + NexusAstraExecutables.knowledge.getValue("K07"), style = type.titleMedium)
        Text("Identification uses this shared taxonomy. Reviewing a reference does not change canonical identities.",
            style = type.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        TextButton(onClick={open(NexusKnowledgeQuestionsActivity.catalogHome(activity))}){
            Text("Open Identification index")
        }
        TextButton(onClick={creatorDraft=true}){Text("Draft a new tag with Creator")}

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
internal fun NexusKnowledgeChoices(activity: Activity, projectId: String? = null, producer: Binding? = null,
                                   simpleTask: Boolean = false, close: () -> Unit) {
    AlertDialog(onDismissRequest = close, title = { Text("New Knowledge") }, text = {
        LazyColumn(Modifier.heightIn(max = 440.dp)) {
            item {
                Text("Choose what to learn. Identification keeps its own review process.",
                    style = MaterialTheme.typography.bodyMedium, modifier = Modifier.padding(bottom = 10.dp))
            }
            if(simpleTask) item {
                OutlinedButton(onClick={
                    activity.startActivity(NexusFirstFilesActivity.firstCharacter(activity))
                    close()
                }){Text("Create first Character from an approved plan")}
                Text("No existing Knowledge file is required. The independent K01 approval, plan, original material and signing capability must match.",style=MaterialTheme.typography.bodySmall)
            }
            items(NexusAstraExecutables.knowledge.entries.toList(), key = { it.key }) { (code, name) ->
                HorizontalDivider()
                if (!NexusCreatorEntry.draft(code)) NexusTaxonomyActions(activity, close)
                else Row(Modifier.fillMaxWidth().clickable {
                    val next=NexusKnowledgeCreationActivity.intent(activity, code).putExtra("project",projectId)
                        .putExtra(NexusFirstUse.SIMPLE_TASK,simpleTask)
                    if(producer!=null)next.setData(NexusPrivateReviewSource.uri(activity,producer))
                    activity.startActivity(next)
                    close()
                }.heightIn(min = 56.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(code, fontFamily = FontFamily.Monospace, color = MaterialTheme.colorScheme.primary)
                    Column(Modifier.padding(start = 14.dp, top = 8.dp, bottom = 8.dp)) {
                        Text(name, style = MaterialTheme.typography.titleMedium)
                        Text(NexusCreatorStudyRoute.inputs(code), style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }, confirmButton = { TextButton(onClick = close) { Text("Back") } },
        dismissButton = if(simpleTask) ({
            TextButton(onClick={
                activity.startActivity(NexusExecutableResultsActivity.creatorHistory(activity,projectId))
            }){Text("Saved File Creator work")}
        }) else null)
}

/** Opening a tool is passive. Only an explicit Create or Train enters a workflow.
 * A retained exact revision still has its separate restoration route. */
@OptIn(ExperimentalComposeUiApi::class)
@Composable
internal fun NexusExecutableEntry(
    activity: Activity, mode: NexusAstraProfiles.Mode, project: String, cloudAccount: String,
    modifier: Modifier, fromRoster: Boolean, alternateModes: List<NexusAstraProfiles.Mode>,
    onMode: (NexusAstraProfiles.Mode) -> Unit, onBack: () -> Unit
) {
    val profile=mode.profile
    var creating by androidx.compose.runtime.saveable.rememberSaveable(mode.id,project){mutableStateOf(false)}
    var training by remember(mode.id,project,cloudAccount){mutableStateOf(false)}
    var chooseMode by remember(mode.id){mutableStateOf(false)}
    val canTrain=NexusExecutableTraining.supports(profile)
    DisposableEffect(creating,activity){
        val demand=if(creating)NexusBackgroundLearningDemand.productionPreference(activity.applicationContext)else null
        onDispose{demand?.close()}
    }
    DisposableEffect(training,activity){
        val learning=if(training&&canTrain)NexusBackgroundLearningDemand.trainingPreference(activity.applicationContext)else null
        onDispose{learning?.close()}
    }
    if(training&&canTrain)NexusExecutableTrainingChoice(activity,profile,cloudAccount,project=project){training=false}
    androidx.activity.compose.BackHandler(enabled=creating||fromRoster){
        if(creating)creating=false else onBack()
    }
    LazyColumn(modifier.fillMaxWidth(),
        contentPadding=PaddingValues(start=16.dp,end=16.dp,top=16.dp,bottom=100.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)){
        item(key="heading"){
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text(mode.title,style=MaterialTheme.typography.headlineSmall)
                if(!creating){
                    // Specialty navigation is not an executable action. The Executables
                    // roster already lets you change tools and uses normal Back.
                    if(alternateModes.isNotEmpty())Box{
                        TextButton(onClick={chooseMode=true}){Text("Change tool")}
                        DropdownMenu(chooseMode,{chooseMode=false}){
                            alternateModes.forEach{option->
                                DropdownMenuItem(text={Text(option.title)},enabled=option.id!=mode.id,
                                    onClick={chooseMode=false;onMode(option)})
                            }
                        }
                    }
                    Column(
                        Modifier.fillMaxWidth().semantics { testTagsAsResourceId = true }
                            .testTag("nexus_executable_actions"),
                        verticalArrangement=Arrangement.spacedBy(8.dp)
                    ){
                        Button(modifier=Modifier.fillMaxWidth(),onClick={
                            when(profile){
                                "E08"->activity.startActivity(NexusIdentificationEvidenceActivity.ordinary(
                                    activity,project.takeIf{it.isNotBlank()}))
                                "E09"->activity.startActivity(NexusKnowledgeCreationActivity.ordinary(
                                    activity,project.takeIf{it.isNotBlank()}))
                                else->creating=true
                            }
                        }){Text("Create")}
                        if(canTrain)OutlinedButton(modifier=Modifier.fillMaxWidth(),onClick={training=true}){
                            Text("Train")
                        }
                        if(profile=="E09")NexusTextFoundationChoice("E09")
                    }
                }
            }
        }
        if(creating)item(key="create-form"){
            if(NexusOrdinaryAudioWriting.applies(profile))
                NexusApprovedGeneratorPanel(activity,profile,project,true)
            else NexusOrdinaryVisualGenerator(activity,profile,project,true)
        }
    }
}
