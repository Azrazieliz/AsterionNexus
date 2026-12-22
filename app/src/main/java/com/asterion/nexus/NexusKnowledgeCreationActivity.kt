package com.asterion.nexus

import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** A Knowledge type is an output choice for E09, never a request to create
 * an Executable. K07 retains its independent canonical admission interface. */
class NexusKnowledgeCreationActivity:ComponentActivity(){
    companion object{
        private const val TYPE="nexus.knowledge-type"
        private const val REVIEW="nexus.knowledge-study-review"
        internal fun ordinary(c:Context,project:String?=null)=Intent(c,NexusKnowledgeCreationActivity::class.java)
            .putExtra(NexusFirstUse.SIMPLE_TASK,true).putExtra("project",project)
        internal fun review(c: Context, row: org.json.JSONObject): Intent {
            val pin = NexusKnowledgeFiles.binding(row)
            require(row.getBoolean("visual") && pin.kind == "knowledge" && pin.profile != "K07")
            return intent(c, pin.profile).setData(NexusPrivateReviewSource.uri(c, pin))
                .putExtra(REVIEW, row.getString("manifestChunk")).putExtra("project", row.opt("project") as? String)
        }
        fun intent(c:Context,type:String):Intent{
            require(type in NexusAstraExecutables.knowledge&&type!="K07")
            return Intent(c,NexusKnowledgeCreationActivity::class.java).putExtra(TYPE,type)
        }
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val requested=intent.getStringExtra(TYPE)
        if (intent.hasExtra(REVIEW)) {
            val pin = runCatching { NexusPrivateReviewSource.parse(this, checkNotNull(intent.data)) }.getOrNull()
            val manifest = intent.getStringExtra(REVIEW)
            if (pin == null || pin.kind != "knowledge" || pin.profile != requested ||
                pin.profile !in NexusAstraExecutables.knowledge || pin.profile == "K07" ||
                manifest == null || !NexusCorpusProtocol.sha.matches(manifest) ||
                intent.hasExtra(NexusMeasuredProduction.EXTRA)) {
                finish()
                return
            }
            setContent { NexusSkin {
                NexusKnowledgeStudyReview(pin, manifest, intent.getStringExtra("project")) { finish() }
            } }
            return
        }
        val selected = intent.data
        val measured = intent.hasExtra(NexusMeasuredProduction.EXTRA)
        val permit = intent.getStringExtra(NexusMeasuredProduction.EXTRA)
        val incoming = runCatching {
            require(!intent.hasExtra(TYPE) || requested != null)
            require(!measured || permit != null)
            selected?.let { NexusCreatorStudyRoute.parse(this, it) }.also {
                NexusCreatorStudyRoute.validate(requested, it, permit)
            }
        }.getOrElse { finish(); return }
        val project = intent.getStringExtra("project")
        val simpleTask = !measured && intent.getBooleanExtra(NexusFirstUse.SIMPLE_TASK, false)
        if(simpleTask){
            // Older callers may still pass a type. An ordinary route must
            // never turn that hint into a study, a lesson, or authoring.
            if(requested=="K01"){
                startActivity(NexusFirstFilesActivity.firstCharacter(this))
                finish()
                return
            }
            setContent{NexusSkin{
                if(incoming!=null)NexusSignedCreatorScreen(this,incoming,project.orEmpty())
                else NexusOrdinaryCreatorOpening(this,project.orEmpty())
            }}
            return
        }
        if(requested==null){
            setContent{NexusSkin{NexusKnowledgeChoices(this,project,incoming){finish()}}}
            return
        }
        val type = requested
        setContent { NexusSkin {
            // An untyped home shortcut can have no producer yet. Once the
            // user has selected a study, keep that exact binding on rotation.
            var chosen by rememberSaveable(type) { mutableStateOf(selected) }
            var producer by remember(type) { mutableStateOf<NexusPrivateReviewSource.Binding?>(null) }
            var checking by remember(type) { mutableStateOf(true) }
            var unavailable by remember(type) { mutableStateOf(false) }
            var reload by remember(type) { mutableIntStateOf(0) }
            LaunchedEffect(type, reload) {
                checking = true
                unavailable = false
                val target = chosen
                try {
                    val pin = withContext(Dispatchers.IO) {
                        val expected = target?.let { NexusCreatorStudyRoute.parse(applicationContext, it) }
                        require(incoming == null || expected == incoming)
                        NexusCreatorStudyRoute.selected(applicationContext, type, expected, permit)
                    }
                    if (pin != null) chosen = NexusPrivateReviewSource.uri(applicationContext, pin)
                    producer = pin
                } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                catch (_: Exception) { unavailable = true }
                catch (_: LinkageError) { unavailable = true }
                finally { checking = false }
            }
            val exact = producer
            if (checking || unavailable || exact == null) {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        TextButton(onClick = { finish() }) { Text("‹  Workspace") }
                        Text("Create " + NexusAstraExecutables.knowledge.getValue(type), style = MaterialTheme.typography.headlineSmall)
                        when {
                            checking -> LinearProgressIndicator(Modifier.fillMaxWidth())
                            unavailable || chosen != null -> {
                                Text(if (measured) "The reviewed composition route is unavailable. Reopen it from File Creator."
                                    else "This Creator edition could not be reopened. Check again or return to File Creator.")
                                OutlinedButton(onClick = { reload++ }) { Text("Check again") }
                            }
                            else -> {
                                Text("This study needs an approved File Creator edition.")
                                Text(NexusCreatorStudyRoute.inputs(type), style = MaterialTheme.typography.bodyMedium)
                                if(type=="K06")Text("Use digital frames and their timing.",
                                    style = MaterialTheme.typography.bodySmall)
                                NexusFirstUsePanel("E09", project, idle = true, inLearning = false) { verified ->
                                    chosen = NexusPrivateReviewSource.uri(applicationContext, verified.binding)
                                    checking = true
                                    reload++
                                }
                            }
                        }
                    }
                }
                return@NexusSkin
            }
            var visual by remember(exact) { mutableStateOf(true) }
            if (visual || measured) {
                NexusVisualStudyScreen(this@NexusKnowledgeCreationActivity, type, exact, permit) { visual = false }
                return@NexusSkin
            }
            var message by remember{mutableStateOf("")}
            var loading by remember{mutableStateOf(true)}
            LaunchedEffect(type){
                val signal=CancellationSignal()
                try{
                    val creator=withContext(Dispatchers.IO){NexusCreatorStudyRoute.open(applicationContext,exact,signal)}
                    startActivity(Intent(this@NexusKnowledgeCreationActivity,NexusNativeAsterionActivity::class.java)
                        .setData(NexusPrivateReviewSource.uri(applicationContext,creator.binding))
                        .putExtra(TYPE,type).putExtra("project",project).putExtra("title","Create "+NexusAstraExecutables.knowledge.getValue(type)))
                    finish()
                }catch(cancel:kotlinx.coroutines.CancellationException){signal.cancel();throw cancel}
                catch(_:LinkageError){message="The native File Creator runtime is unavailable."}
                catch(problem:Exception){message=problem.message?:"File Creator is unavailable"}
                finally{loading=false}
            }
            Surface(Modifier.fillMaxSize()){
                Column(Modifier.fillMaxSize().safeDrawingPadding().padding(18.dp),verticalArrangement=Arrangement.spacedBy(14.dp)){
                    TextButton(onClick={finish()}){Text("‹  Workspace")}
                    Text("Create "+NexusAstraExecutables.knowledge.getValue(type),style=MaterialTheme.typography.headlineSmall)
                    if(loading)LinearProgressIndicator(Modifier.fillMaxWidth())else{
                        Text(message)
                        Button(onClick={visual=true}){Text("Return to this study")}
                    }
                }
            }
        }}
    }
}


/** The Files entry has no producer selected. Listing an existing edition is
 * passive; only the explicit restore action may reopen a previously approved
 * exact edition. The Knowledge task still has to pass its own native check. */
@Composable
private fun NexusOrdinaryCreatorOpening(activity:NexusKnowledgeCreationActivity,project:String){
    val app=activity.applicationContext
    val owner=LocalLifecycleOwner.current.lifecycle
    val scope=rememberCoroutineScope()
    var edition by remember(project){mutableStateOf<NexusPrivateReviewSource.Binding?>(null)}
    var checking by remember(project){mutableStateOf(true)}
    var recoverable by remember(project){mutableStateOf(false)}
    var failure by remember(project){mutableStateOf("")}
    var epoch by remember(project){mutableIntStateOf(0)}
    var active by remember(project){mutableStateOf<CancellationSignal?>(null)}
    val running by rememberUpdatedState(active)
    DisposableEffect(owner,project){
        val observe=LifecycleEventObserver{_,event->
            when(event){
                Lifecycle.Event.ON_RESUME->if(edition==null&&running==null)epoch++ else Unit
                Lifecycle.Event.ON_PAUSE->running?.cancel()
                else->Unit
            }
        }
        owner.addObserver(observe)
        onDispose{owner.removeObserver(observe);running?.cancel()}
    }
    LaunchedEffect(project,epoch){
        if(edition!=null||active!=null)return@LaunchedEffect
        checking=true
        recoverable=false
        failure=""
        try{
            val (pin,saved)=withContext(Dispatchers.IO){
                val present=NexusIntegratedExecutables.creatorStudyPin(app,null)
                present to (present==null&&NexusIntegratedExecutables.hasIndexedGeneralSource(app,"E09"))
            }
            edition=pin
            recoverable=saved
        }catch(stop:CancellationException){throw stop}
        catch(_:Exception){failure="Could not check the saved Creator edition."}
        catch(_:LinkageError){failure="Creator needs the matching installed native runtime."}
        finally{checking=false}
    }
    val exact=edition
    if(exact!=null){
        NexusSignedCreatorScreen(activity,exact,project)
        return
    }
    Surface(Modifier.fillMaxSize()){
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp)){
            TextButton(onClick={activity.finish()}){Text("‹  Back")}
            Text("Create Knowledge",style=MaterialTheme.typography.headlineSmall)
            when {
                checking->Text("Checking for an approved Creator edition…")
                active!=null->{
                    Text("Opening your saved Creator edition…")
                    TextButton(onClick={active?.cancel()}){Text("Cancel")}
                }
                failure.isNotBlank()->{
                    Text(failure)
                    TextButton(onClick={epoch++}){Text("Check again")}
                }
                recoverable->{
                    Text("An approved Creator edition is saved. Open it to choose Knowledge.")
                    OutlinedButton(onClick={
                        if(active!=null||!owner.currentState.isAtLeast(Lifecycle.State.RESUMED))return@OutlinedButton
                        val signal=CancellationSignal()
                        active=signal
                        scope.launch{
                            try{
                                val reopened=withContext(Dispatchers.IO){
                                    NexusIntegratedExecutables.reopenSavedGeneralEdition(app,"E09",signal)?.also{
                                        require(!it.candidate)
                                        NexusIntegratedExecutables.ordinaryOpening(app,it.binding,signal)
                                    }?.binding
                                }
                                signal.throwIfCanceled()
                                if(active===signal&&owner.currentState.isAtLeast(Lifecycle.State.RESUMED)){
                                    edition=reopened
                                    if(reopened==null)failure="Your saved Creator edition could not be opened."
                                }
                            }catch(stop:CancellationException){signal.cancel();throw stop}
                            catch(_:LinkageError){failure="Creator needs the matching installed native runtime."}
                            catch(_:Exception){failure=if(signal.isCanceled)"" else "Your saved Creator edition could not be opened."}
                            finally{if(active===signal)active=null}
                        }
                    }){Text("Open saved Creator")}
                }
                else->Text("No approved Creator edition is available on this phone.")
            }
        }
    }
}
