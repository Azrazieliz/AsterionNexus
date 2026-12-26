package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.CancellationSignal
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** The starting point for the nine existing workspaces. Nothing in this
 * description can authorize learning, claim competence or choose an edition. */
internal object NexusFirstUse {
    const val SIMPLE_TASK = "com.asterion.nexus.simple-create-task"

    /** These existing forms verify and own their own private sessions.
     * E09 needs its derivative chooser, not an implicit fixed profile. */
    fun directTarget(profile:String):Class<out Activity>?=when(profile){
        "E01","E02"->NexusCanvasActivity::class.java
        "E03"->NexusMeasuredGeometryActivity::class.java
        "E04"->NexusAnimationSequenceActivity::class.java
        "E05","E06"->NexusArrangementActivity::class.java
        "E07"->NexusWritingSequenceActivity::class.java
        "E08"->NexusIdentificationEvidenceActivity::class.java
        "E09"->NexusKnowledgeCreationActivity::class.java
        else->null
    }

    /** A local learning path is not a request-driven production session.
     * Each optional production command uses the same verified general pin. */
    fun phoneIntake(profile:String):Boolean=profile in setOf("E01","E02","E03","E04","E05","E06","E07","E08","E09")

    fun inputProfiles(profile: String): Set<String> = when (profile) {
        "E01", "E02" -> NexusSignedVisualTask.profiles(profile)
        "E03" -> NexusGeometryProduction.roles.toSet()
        "E04" -> NexusSignedE04Contract.profiles
        "E05", "E06" -> setOf(NexusApprovedAudioTask.carrierProfile(profile))
        "E07" -> NexusSignedWritingContract.profiles
        "E08" -> setOf("K01")
        "E09" -> NexusSignedCreatorTask.carriers
        else -> error("Unknown executable")
    }

    /** Count the actual picker's scoped metadata. Only its subsequent native
     * readback can decide whether a task and the receiving edition match. */
    fun inputSummary(c: Context, profile: String, project: String, signal: CancellationSignal): String {
        var skipped = 0
        val count = when (profile) {
            "E07" -> return "Choose genres and optional Character, Theme or applicable Methodology Knowledge. Writing can also work independently."
            "E08" -> return "Choose an original image. Identification automatically consults the active K07 and available K01 files."
            "E03" -> NexusKnowledgeFiles.entries(c,signal){skipped++}.count{row->
                NexusArtworkKnowledge.compatibleGeometry(row)&&row.optString("profile") in NexusGeometryProduction.roles&&
                    row.optString("project").let{it.isBlank()||it==project}
            }
            else -> NexusSignedCarrierStage.choices(c,project,inputProfiles(profile),signal)
                .also { skipped = it.unavailable }.rows.size
        }
        signal.throwIfCanceled()
        val found = when (count) {
            0 -> "No saved match. Choose a signed Knowledge file."
            1 -> "One saved file matches the input type."
            else -> "$count saved files match the input types."
        }
        return found + (if (skipped > 0) " Some entries could not be read." else "") +
            " The task and edition are checked when opened."
    }

    fun offerWriting(state:State)=state.needsWriting && state.pending

    internal enum class ImageAction { CREATE, PREPARE, WRITING, REVIEW, LEARN, RESUME, CHECK }
    internal enum class ImageOpen { SAVED_EDITION, PREPARE_LESSON }

    internal fun hasSavedImageEdition(saved:State?,retainedSignedEdition:Boolean):Boolean =
        saved?.edition==true || retainedSignedEdition

    internal fun <T> openImage(mode:ImageOpen?,reopenSaved:()->T,reconcile:()->T):T =
        if(mode==ImageOpen.SAVED_EDITION)reopenSaved() else reconcile()

    internal fun imageAction(saved:State,compatible:Boolean?,recoverable:Boolean=false)=when{
        hasSavedImageEdition(saved,recoverable)->ImageAction.CREATE
        saved.trial->ImageAction.REVIEW
        saved.pending&&saved.needsWriting->ImageAction.WRITING
        saved.pending->ImageAction.PREPARE
        compatible!=true||saved.learning=="running"->ImageAction.CHECK
        saved.interrupted->ImageAction.RESUME
        else->ImageAction.LEARN
    }

    /** Browsing unbound output types never opens or changes an edition.
     * An already chosen study stays in its own exact preparation flow. */
    fun browseCreatorStudies(profile:String, inLearning:Boolean, hasStudy:Boolean, canOpen:Boolean) =
        profile == "E09" && !inLearning && !hasStudy && !canOpen

    data class Tool(val title:String,val activity:Class<out Activity>)
    fun anotherTool(profile:String):Tool?=when(profile){
        "E03"->Tool("Reconstruct from calibrated views",NexusStereoActivity::class.java)
        "E08"->Tool("Compare Character appearances",NexusRegionComparisonActivity::class.java)
        else->null
    }

    fun learningLabel(profile:String)=when(profile){
        "E01"->"Choose a picture and draw a lesson"
        "E02"->"Try a virtual-light lesson"
        "E03"->"Choose a geometry study"
        "E04"->"Choose an animation study"
        "E05"->"Learn Sound from recordings"
        "E06"->"Learn Voice from recordings"
        "E07"->"Train Writing from Library"
        "E08"->"Choose an image and mark observations"
        "E09"->"Learn File Creator"
        else->"Learn from approved originals"
    }

    data class Guide(val inputs: String, val output: String)
    fun guide(profile: String): Guide = when (profile) {
        "E01" -> Guide("Choose a picture you can use and mark what to learn. Keep separate pictures for checking the result.", "Draw or revise an image")
        "E02" -> Guide("Try a synthetic lighting lesson, or import signed views with measured camera and exposure data.", "Make a realistic image")
        "E03" -> Guide("Choose Character, Methodology, Theme or Art Style. E03 constructs the model and checks it.", "Build a 3D model")
        "E04" -> Guide("Choose Knowledge, an authored plan or original illustrations. E04 constructs the moving sequence.", "Create animation")
        "E05" -> Guide("Train directly from audio originals in your Nexus Library. Open saved Sound editions for creation.", "Compose sound")
        "E06" -> Guide("Start with a signed Voice sheet and its matching speech and singing recordings.", "Produce a voice performance")
        "E07" -> Guide("Choose genres, optional Knowledge and a creative idea.", "Write light novels, lyrics or game scripts")
        "E08" -> Guide("Choose a picture and mark the observations you want to teach.", "Inspect an image")
        "E09" -> Guide("Choose a Knowledge type to see what it uses. Motion is one type, not a setup step for the others.", "Create Knowledge")
        else -> error("Unknown integrated intelligence")
    }

    data class State(val edition: Boolean, val trial: Boolean, val learning: String?,
                     val checkpoint: Boolean, val needsWriting: Boolean = false) {
        val pending get() = !trial && (learning == "learned" || (!edition && checkpoint))
        val interrupted get() = learning in setOf("interrupted", "paused", "failed")
        val summary get() = when {
            trial && edition -> "A trial is waiting for review. Only the prior general edition can open here."
            trial -> "A trial is waiting for review. Check its evidence in Results."
            learning == "running" -> "Learning is in progress. No new edition is assumed."
            pending && needsWriting -> "This lesson is saved. Set up Writing once to interpret requests, then return here. Don’t repeat this lesson."
            pending -> "This lesson is saved. Prepare it for use without repeating learning."
            interrupted -> "Learning paused. Open the same lesson to resume from its saved progress."
            edition -> "A saved edition is indexed. Its signature and dependencies are checked before use."
            needsWriting -> "Writing interprets requests for this workspace. Learn it once, or save this specialist’s checkpoint first."
            else -> "Choose originals you can use. Learning stays on this phone."
        }
    }

    fun canLearn(profile: String): Boolean = try {
        if (profile == "E07") NexusGenesisJobs.available() && NexusCreatorTraining.fullWritingAvailable()
        else NexusCreatorTraining.fullAvailable(profile)
    } catch (_: LinkageError) { false } catch (_: Exception) { false }
}

/** Metadata refreshes are intentionally passive. A single explicit action
 * may finish preparation or recover an existing edition. It never trains,
 * acquires new authority, or opens a candidate in place of a general route. */
@Composable
internal fun NexusFirstUsePanel(
    profile: String,
    project: String?,
    idle: Boolean,
    inLearning: Boolean,
    completed: Int = 0,
    ordinary: Boolean = false,
    open: (NexusIntegratedExecutables.Revision) -> Unit
) {
    val activity = LocalContext.current as Activity
    if(ordinary&&!inLearning&&profile in NexusOrdinaryVisualEdition.profiles){
        NexusOrdinaryVisualGenerator(activity,profile,project,idle)
        return
    }
    val app = activity.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    if(profile=="E09"&&ordinary&&!inLearning&&activity !is NexusKnowledgeCreationActivity){
        Button(enabled=idle,onClick={
            if(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))
                activity.startActivity(NexusKnowledgeCreationActivity.ordinary(activity,project))
        }){Text("Create Knowledge")}
        return
    }
    val scope = rememberCoroutineScope()
    val guide = NexusFirstUse.guide(profile)
    val imageTool = NexusImageEntry.applies(profile)
    // A typed Creator study already has its output choice. Its verified
    // callback continues in place rather than asking for that choice twice.
    val hasCreatorStudy = profile == "E09" && activity is NexusKnowledgeCreationActivity
    val directTarget=NexusFirstUse.directTarget(profile).takeUnless { hasCreatorStudy }
    var epoch by remember(profile) { mutableIntStateOf(0) }
    var saved by remember(profile) { mutableStateOf<NexusFirstUse.State?>(null) }
    var unavailable by remember(profile) { mutableStateOf(false) }
    var compatible by remember(profile) { mutableStateOf<Boolean?>(null) }
    var savedSourceIndexed by remember(profile) { mutableStateOf(false) }
    var active by remember(profile) { mutableStateOf<CancellationSignal?>(null) }
    var problem by remember(profile) { mutableStateOf("") }
    var advanced by remember(profile, inLearning) { mutableStateOf(false) }
    var expertOpen by rememberSaveable(profile, project) { mutableStateOf(false) }
    val imageManualOptions = imageTool && (!ordinary || inLearning || expertOpen)
    LaunchedEffect(completed) { problem = "" }
    DisposableEffect(lifecycle, profile, project) {
        val observer = LifecycleEventObserver { _, event ->
            when (event) {
                Lifecycle.Event.ON_RESUME -> { epoch++; problem = "" }
                Lifecycle.Event.ON_PAUSE -> active?.cancel()
                else -> Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); active?.cancel() }
    }
    LaunchedEffect(profile, epoch, completed, imageManualOptions, NexusPhoneBudget.version(profile), NexusPhoneBudget.version("E07")) {
        // The signed-input notice and history never open or prepare an image edition.
        if (imageTool && !imageManualOptions) return@LaunchedEffect
        try {
            val (state,canLearn,imageEdition) = withContext(Dispatchers.IO) {
                val known=NexusIntegratedExecutables.firstUse(app,profile)
                // The integrated roster alone misses retained signed packs
                // and first editions. This hint never installs or trusts one.
                val existing=!known.edition&&(imageManualOptions||ordinary&&!inLearning&&!hasCreatorStudy)&&
                    NexusIntegratedExecutables.hasIndexedGeneralSource(app,profile)
                Triple(known,NexusFirstUse.canLearn(profile),existing)
            }
            saved = state
            compatible = canLearn
            savedSourceIndexed = imageEdition
            unavailable = false
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { saved = null; savedSourceIndexed = false; unavailable = true }
        catch (_: LinkageError) { saved = null; savedSourceIndexed = false; unavailable = true }
    }
    fun verify(selectedForm:Class<out Activity>?,simpleTask:Boolean=false,imageOpen:NexusFirstUse.ImageOpen?=null) {
        if (active != null || !idle || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val signal = CancellationSignal()
        active = signal
        problem = ""
        scope.launch {
            try {
                val revision = withContext(Dispatchers.IO) {
                    // Reconcile inspects the active edition and resolves
                    // generalUse, never the isolated measured producer.
                    val chosenEdition=if(simpleTask&&imageOpen==null){
                        NexusIntegratedExecutables.reopenSavedGeneralEdition(app,profile,signal)
                    }else NexusFirstUse.openImage(imageOpen,
                        reopenSaved={NexusIntegratedExecutables.reopenSavedImageEdition(app,profile,signal)},
                        reconcile={NexusIntegratedExecutables.reconcile(app,profile,signal)})
                    chosenEdition?.also { chosen ->
                        if (selectedForm!=null) NexusMeasuredProduction.current(app, chosen.binding, null)
                    }
                }
                signal.throwIfCanceled()
                if (active !== signal || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return@launch
                if (revision == null) {
                    problem = when {
                        imageOpen==NexusFirstUse.ImageOpen.SAVED_EDITION->
                            "No saved image edition passed reopening. Your lesson, if saved, is unchanged."
                        saved?.pending == true && saved?.needsWriting == true ->
                            "The lesson is saved. Set up Writing, then prepare this tool again."
                        saved?.pending == true -> "The saved lesson couldn’t open. Recheck preparation in Advanced. Don’t repeat learning."
                        else -> "No saved general edition passed reopening. Restore a private checkpoint or choose approved originals."
                    }
                } else {
                    check(!revision.candidate && revision.binding.kind == "integrated" && revision.binding.profile == profile)
                    if (selectedForm!=null) {
                        activity.startActivity(Intent(activity,selectedForm)
                            .setData(NexusPrivateReviewSource.uri(activity, revision.binding))
                            .putExtra("project", project)
                            .putExtra(NexusFirstUse.SIMPLE_TASK, simpleTask))
                    } else open(revision)
                }
            } catch (cancel: CancellationException) { signal.cancel(); throw cancel }
            catch (failure: LinkageError) { problem = NexusIntegratedLearning.preparationProblem(failure) }
            catch (failure: Exception) { problem = NexusIntegratedLearning.preparationProblem(failure) }
            finally {
                if (active === signal) { active = null; epoch++ }
            }
        }
    }
    fun learn(role: String) {
        val opening=if(NexusExecutableTraining.supports(role))NexusExecutableLearningActivity.training(activity,role,project)
            else NexusExecutableLearningActivity.intent(activity,role).putExtra("project",project)
        activity.startActivity(opening)
    }
    val observed = saved
    val free = idle && active == null
    val phoneIntake=NexusFirstUse.phoneIntake(profile)
    val ordinaryStart=ordinary&&!inLearning&&!hasCreatorStudy
    val canOpen=observed?.edition==true||savedSourceIndexed||
        (!ordinaryStart&&observed?.pending==true&&!observed.needsWriting)
    val hasTrial = observed?.trial == true
    val needsPreparation = observed?.pending == true
    val browseCreator = NexusFirstUse.browseCreatorStudies(profile, inLearning, hasCreatorStudy, canOpen)
    if (ordinaryStart) {
        var summary by remember(profile,project,epoch) { mutableStateOf<String?>(null) }
        val scan = remember(profile,project,epoch) { CancellationSignal() }
        DisposableEffect(scan,lifecycle) {
            val stop = LifecycleEventObserver { _, event ->
                if (event == Lifecycle.Event.ON_PAUSE) scan.cancel()
            }
            lifecycle.addObserver(stop)
            onDispose { lifecycle.removeObserver(stop); scan.cancel() }
        }
        LaunchedEffect(scan) {
            try {
                val result = withContext(Dispatchers.IO) {
                    NexusFirstUse.inputSummary(app,profile,project.orEmpty(),scan)
                }
                if (!scan.isCanceled) summary = result
            } catch (cancel: CancellationException) { throw cancel }
            catch (_: Exception) {
                if (!scan.isCanceled) summary = "Saved files could not be checked. Choose a Knowledge file or reopen this tool."
            }
        }
        Text("Knowledge · " + NexusFirstUse.inputProfiles(profile).joinToString(", ") {
            NexusInitialBaselines.profiles.getValue(it)
        }, style = MaterialTheme.typography.bodyMedium)
        Text(summary ?: "Checking saved Knowledge…", style = MaterialTheme.typography.bodySmall)
        if (!imageTool && canOpen) Text("Saved edition found. Verification pending.", style = MaterialTheme.typography.bodySmall)

    }
    if (ordinary && !inLearning && imageTool) {
        Text("Create from signed Knowledge", style = MaterialTheme.typography.bodyMedium)
        Button(enabled=free,onClick={verify(directTarget,simpleTask=true,imageOpen=NexusFirstUse.ImageOpen.SAVED_EDITION)}){
            Text("Choose Knowledge")
        }
        if (active != null && !expertOpen) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick={active?.cancel()}) { Text("Cancel opening") }
        }
        if (problem.isNotEmpty() && !expertOpen) {
            Text(problem,color=MaterialTheme.colorScheme.error)
            TextButton(enabled=free,onClick={activity.startActivity(Intent(activity,NexusExecutablePackActivity::class.java))}) {
                Text("Open approved executable packs")
            }
        }
        TextButton(onClick={activity.startActivity(NexusExecutableResultsActivity.intent(activity,profile,project))},
            enabled=free){Text("Saved images")}
        TextButton(onClick={expertOpen=!expertOpen},enabled=free){
            Text(if(expertOpen)"Hide advanced options" else "Advanced options")
        }
        if(!expertOpen)return
        HorizontalDivider()
        Text("Manual image canvas", style = MaterialTheme.typography.bodyMedium)
        if (unavailable) {
            Text("Couldn’t check your saved image edition.")
            TextButton(onClick={epoch++},enabled=free){Text("Try again")}
        } else if (active != null || observed == null || compatible == null) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            if(active!=null)TextButton(onClick={active?.cancel()}){Text("Cancel opening")}
        } else {
            val next=NexusFirstUse.imageAction(observed,compatible,savedSourceIndexed)
            val label=when(next){
                NexusFirstUse.ImageAction.CREATE->if(observed.edition)"Open manual canvas" else "Reopen saved edition in manual canvas"
                NexusFirstUse.ImageAction.PREPARE->"Prepare saved lesson and open manual canvas"
                NexusFirstUse.ImageAction.WRITING->"Set up Writing for image requests"
                NexusFirstUse.ImageAction.REVIEW->"Review the image trial"
                NexusFirstUse.ImageAction.LEARN->if(profile=="E01")"Choose learning images" else "Start a lighting lesson"
                NexusFirstUse.ImageAction.RESUME->"Resume the image lesson"
                NexusFirstUse.ImageAction.CHECK->null
            }
            val hint=when(next){
                NexusFirstUse.ImageAction.CREATE->if(observed.edition)
                    "The manual canvas accepts a written direction. This is separate from signed Knowledge tasks."
                    else "Nexus will verify the saved edition before opening the canvas."
                NexusFirstUse.ImageAction.PREPARE->"Your lesson is saved. Prepare its image edition without repeating learning."
                NexusFirstUse.ImageAction.WRITING->"Your image lesson is saved. Nexus needs Writing once to understand image descriptions. Return here after setup."
                NexusFirstUse.ImageAction.REVIEW->"This trial is not approved to create images. Open its saved review."
                NexusFirstUse.ImageAction.LEARN,NexusFirstUse.ImageAction.RESUME->
                    "There’s no ready image edition yet. Learn from originals you approve on this phone."
                NexusFirstUse.ImageAction.CHECK->if(observed.learning=="running")
                    "Your image lesson is still running." else "This build can’t start an image lesson."
            }
            Text(hint,style=MaterialTheme.typography.bodySmall)
            if(label!=null)Button(enabled=free,modifier=Modifier.fillMaxWidth(),onClick={
                when(next){
                    NexusFirstUse.ImageAction.CREATE->verify(directTarget,imageOpen=NexusFirstUse.ImageOpen.SAVED_EDITION)
                    NexusFirstUse.ImageAction.PREPARE->verify(directTarget,imageOpen=NexusFirstUse.ImageOpen.PREPARE_LESSON)
                    NexusFirstUse.ImageAction.WRITING->learn("E07")
                    NexusFirstUse.ImageAction.REVIEW->activity.startActivity(
                        NexusExecutableResultsActivity.learning(activity,profile,project))
                    NexusFirstUse.ImageAction.LEARN,NexusFirstUse.ImageAction.RESUME->learn(profile)
                    NexusFirstUse.ImageAction.CHECK->Unit
                }
            }){Text(label)}
            if(next==NexusFirstUse.ImageAction.CREATE && observed.pending)
                TextButton(onClick={learn(profile)},enabled=free){Text("Open the newer lesson")}
        }
        if(problem.isNotEmpty())Text(problem,color=MaterialTheme.colorScheme.error)
    } else if (ordinary && !inLearning && !hasCreatorStudy) {
        val ordinaryIdentification=NexusIdentificationEntry.requiresSignedInput(profile)
        Text(if(ordinaryIdentification)"Identification from signed Knowledge" else guide.output,
            style = MaterialTheme.typography.bodyMedium)
        if(ordinaryIdentification){
            Text(NexusIdentificationEntry.SIGNED_INPUT_NOTICE,style=MaterialTheme.typography.bodySmall)
            if(canOpen)Button(onClick={verify(directTarget,simpleTask=true)},enabled=free){Text("Choose Knowledge")}
            else if (unavailable) TextButton(onClick={epoch++},enabled=free){Text("Retry edition check")}
            else if(observed!=null)Text("No approved Identification edition is ready for this task.")
            else LinearProgressIndicator(Modifier.fillMaxWidth())
            TextButton(onClick={
                activity.startActivity(NexusExecutableResultsActivity.intent(activity,profile,project))
            },enabled=free){Text("Saved evidence")}
        }else if (unavailable) {
            Text("Couldn’t check your saved edition. Try again.")
            TextButton(onClick = { epoch++ }, enabled = free) { Text("Retry") }
        } else if (active == null && observed != null && !browseCreator && !canOpen) {
            Text(if (hasTrial) "Your new work hasn’t been approved for creating yet."
            else if(observed.pending)"Your learning is saved but not yet approved to run. The existing lesson was kept."
            else "No approved edition is saved for this tool on this phone.")
        }
        if (!ordinaryIdentification && (active != null || (observed == null && !unavailable))) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        }
        if(!ordinaryIdentification)Button(
            enabled = free && canOpen,
            modifier = Modifier.fillMaxWidth(),
            onClick = { verify(directTarget, simpleTask = true) }
         ) { Text(when(profile){"E07"->"Open Writing";"E08"->"Open Identification";else->"Choose Knowledge"}) }
        if (observed!=null&&!canOpen&&!browseCreator&&active==null)TextButton(onClick={
            activity.startActivity(Intent(activity,NexusExecutablePackActivity::class.java))
        },enabled=free){Text("Open approved executable packs")}
        if (active != null) {
            TextButton(onClick = { active?.cancel() }) { Text("Cancel opening") }
        }
        if (problem.isNotEmpty()) {
            Text(problem,color = MaterialTheme.colorScheme.error)
        }
        if(profile=="E05")OutlinedButton(onClick={NexusSoundEditActivity.open(activity)},enabled=free,modifier=Modifier.fillMaxWidth()){Text("Edit Library recording")}
        if(profile=="E05")OutlinedButton(onClick={NexusSoundMixActivity.open(activity,project)},enabled=free,modifier=Modifier.fillMaxWidth()){Text("Mix existing Sound / Voice")}
        if(profile=="E07")TextButton(onClick={
            activity.startActivity(NexusExecutableResultsActivity.intent(activity,profile,project))
        },enabled=free){Text("Saved documents")}
        if (profile in setOf("E03","E04","E05","E06")) TextButton(onClick={
            activity.startActivity(NexusExecutableResultsActivity.intent(activity,profile,project))
        },enabled=free){Text("Saved results")}
        TextButton(onClick = { expertOpen = !expertOpen }, enabled = free) {
            Text(if (expertOpen) "Hide advanced options" else "Advanced options")
        }
        if (!expertOpen) return
        HorizontalDivider()
        if (profile == "E08") TextButton(onClick = {
            activity.startActivity(Intent(activity, NexusNativeReferenceActivity::class.java))
        }, enabled = free) { Text("Review reference pairs") }
    }
    if (observed != null) {
        val fresh=phoneIntake&&!observed.edition&&!observed.pending&&!observed.trial&&observed.learning==null
        Text(if(fresh)"Start with originals you have permission to use. Learning stays on this phone."
            else observed.summary,style=MaterialTheme.typography.bodyMedium)
        if (!inLearning && !hasCreatorStudy && !observed.edition && !observed.pending && !observed.trial)
            Text(guide.inputs, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (NexusFirstUse.offerWriting(observed)) {
            OutlinedButton(enabled = free, onClick = { learn("E07") }) {
                Text("Set up Writing for this tool")
            }
        }
    } else if (unavailable) {
        Text("The saved state could not be read. Wait for any active operation, then refresh.", color = MaterialTheme.colorScheme.error)
        TextButton(enabled = free, onClick = { epoch++ }) { Text("Refresh saved state") }
    } else LinearProgressIndicator(Modifier.fillMaxWidth())

    if (compatible == false) Text("This build lacks the required local learning runtime. Use a compatible Nexus build to train. Existing retained results remain separate.")
    if (browseCreator) {
        Button(enabled = free, modifier = Modifier.fillMaxWidth(), onClick = {
            activity.startActivity(NexusKnowledgeCreationActivity.studies(activity,project))
        }) { Text("Browse Knowledge types") }
    }
    if (active != null) {
        LinearProgressIndicator(Modifier.fillMaxWidth())
        OutlinedButton(onClick = { active?.cancel() }) { Text("Stop checking edition") }
    } else if (canOpen || (inLearning&&imageTool&&savedSourceIndexed)) {
        val existingImage=inLearning&&imageTool&&NexusFirstUse.hasSavedImageEdition(observed,savedSourceIndexed)
        Button(onClick={
            val mode=when {
                existingImage->NexusFirstUse.ImageOpen.SAVED_EDITION
                inLearning&&imageTool->NexusFirstUse.ImageOpen.PREPARE_LESSON
                else->null
            }
            verify(directTarget,imageOpen=mode)
        },enabled=free,modifier=Modifier.fillMaxWidth()) {
            Text(if(imageTool&&inLearning)when {
                observed?.edition==true->"Open manual canvas"
                existingImage->"Reopen saved edition in manual canvas"
                else->"Prepare saved lesson and open manual canvas"
            } else if(observed?.edition==true) guide.output else "Prepare saved lesson and open")
        }
        if(existingImage && observed?.pending==true && !observed.needsWriting)
            TextButton(onClick={verify(directTarget,imageOpen=NexusFirstUse.ImageOpen.PREPARE_LESSON)},enabled=free) {
                Text("Prepare the newer lesson")
            }
        if(!inLearning && observed?.edition == true)
            NexusFirstUse.anotherTool(profile)?.let{tool->
                OutlinedButton(onClick={verify(tool.activity)},enabled=free,modifier=Modifier.fillMaxWidth()){
                    Text(tool.title)
                }
            }
    }
    if (problem.isNotEmpty()) Text(problem, color = MaterialTheme.colorScheme.error)

    if (hasTrial && active == null) {
        OutlinedButton(enabled = free, modifier = Modifier.fillMaxWidth(), onClick = {
            activity.startActivity(NexusExecutableResultsActivity.learning(activity, profile, project))
        }) { Text("Review learned trial") }
    } else if (!inLearning && !needsPreparation && observed?.learning != "running" &&
        (observed != null || unavailable)) {
        val label = when {
            observed?.interrupted == true -> "Resume learning"
            compatible == false -> "Learning and recovery"
            else -> NexusFirstUse.learningLabel(profile)
        }
        if (browseCreator) OutlinedButton(onClick = { learn(profile) }, enabled = free, modifier = Modifier.fillMaxWidth()) {
            Text(label)
        } else Button(onClick = { learn(profile) }, enabled = free, modifier = Modifier.fillMaxWidth()) {
            Text(label)
        }
    }
    if (!inLearning || canOpen || hasTrial || needsPreparation || unavailable)
        TextButton(onClick = { activity.startActivity(NexusExecutableResultsActivity.intent(activity, profile, project)) },
            enabled = free) { Text("Saved outputs") }

    val recover = !inLearning && !canOpen && !hasTrial && !needsPreparation && (phoneIntake || observed != null)
    val nativeTools = directTarget != null && canOpen
    val settings = !inLearning && (needsPreparation || hasTrial)
    if (recover || nativeTools || settings) {
        TextButton(enabled = free, onClick = { advanced = !advanced }) {
            Text(if (advanced) "Hide advanced tools" else "Advanced tools")
        }
        if (advanced) {
            if (recover) TextButton(onClick = { verify(null) }, enabled = free) { Text("Recover an existing edition") }
            if (nativeTools) TextButton(onClick = { verify(null) }, enabled = free) {
                Text("Open native workspace and reviewed routes")
            }
            if (settings) TextButton(onClick = { learn(profile) }, enabled = free) { Text("Learning and storage settings") }
        }
    }
}
