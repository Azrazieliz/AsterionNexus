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
        if (requested == null) {
            setContent { NexusSkin {
                var studies by rememberSaveable { mutableStateOf(false) }
                if(simpleTask&&!studies){
                    if(incoming!=null)NexusSignedCreatorScreen(this,incoming,project.orEmpty(),openStudies={studies=true})
                    else NexusOrdinaryCreatorOpening(this,project.orEmpty(),openStudies={studies=true})
                }else NexusKnowledgeChoices(this,project,incoming,simpleTask){
                    if(studies)studies=false else finish()
                }
            } }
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
            var prepare by rememberSaveable(type) { mutableStateOf(false) }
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
                                if(simpleTask && type=="K01"){
                                    Text("You can create your first Character without an existing Knowledge file. Nexus needs an independently approved K01 plan, its original material and the matching signing capability.")
                                    Button(onClick={ startActivity(NexusFirstFilesActivity.firstCharacter(this@NexusKnowledgeCreationActivity)) }){
                                        Text("Open first-file approval")
                                    }
                                }else Text("This study needs an approved File Creator edition.")
                                Text(NexusCreatorStudyRoute.inputs(type), style = MaterialTheme.typography.bodyMedium)
                                Text(if(type=="K06") "Use digital frames and their timing. No physical motion test is needed." else "This study does not need a Motion test.",
                                    style = MaterialTheme.typography.bodySmall)
                                if (simpleTask) TextButton(onClick = { prepare = !prepare }) {
                                    Text(if (prepare) "Hide preparation options" else "Preparation options")
                                }
                                if (!simpleTask || prepare) NexusFirstUsePanel("E09", project, idle = true, inLearning = false) { verified ->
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
private fun NexusOrdinaryCreatorOpening(activity:NexusKnowledgeCreationActivity,project:String,openStudies:()->Unit){
    val app=activity.applicationContext
    val owner=LocalLifecycleOwner.current.lifecycle
    val scope=rememberCoroutineScope()
    var edition by remember(project){mutableStateOf<NexusPrivateReviewSource.Binding?>(null)}
    var checking by remember(project){mutableStateOf(true)}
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
        failure=""
        try{
            edition=withContext(Dispatchers.IO){NexusIntegratedExecutables.creatorStudyPin(app,null)}
        }catch(stop:CancellationException){throw stop}
        catch(_:Exception){failure="Could not check the saved Creator edition."}
        catch(_:LinkageError){failure="Creator needs the matching installed native runtime."}
        finally{checking=false}
    }
    val exact=edition
    if(exact!=null){
        NexusSignedCreatorScreen(activity,exact,project,openStudies)
        return
    }
    Surface(Modifier.fillMaxSize()){
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp)){
            TextButton(onClick={activity.finish()}){Text("‹  Asterion Files")}
            Text("Create Knowledge",style=MaterialTheme.typography.headlineSmall)
            if(checking)Text("Checking for a saved Creator edition…")
            else Text(failure.ifEmpty{"No Creator edition is ready. Restore an approved edition or install one from an approved pack."})
            val ready=!checking&&active==null
            OutlinedButton(enabled=ready,onClick={
                if(active!=null||!owner.currentState.isAtLeast(Lifecycle.State.RESUMED))return@OutlinedButton
                val signal=CancellationSignal()
                active=signal;failure="Checking the saved Creator edition…"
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
                            if(reopened==null)failure="No already approved Creator edition could be reopened."
                        }
                    }catch(stop:CancellationException){signal.cancel();throw stop}
                    catch(_:LinkageError){failure="Creator needs the matching installed native runtime."}
                    catch(_:Exception){failure=if(signal.isCanceled)"Stopped." else "This saved Creator edition could not be reopened."}
                    finally{if(active===signal)active=null}
                }
            }){Text("Restore saved Creator")}
            if(active!=null)TextButton(onClick={active?.cancel()}){Text("Stop")}
            TextButton(enabled=ready,onClick={
                activity.startActivity(Intent(activity,NexusExecutablePackActivity::class.java))
            }){Text("Open approved executable packs")}
            TextButton(enabled=ready,onClick={
                activity.startActivity(NexusFirstFilesActivity.firstCharacter(activity))
            }){Text("Create first Character")}
            TextButton(enabled=ready,onClick=openStudies){Text("Advanced Creator studies")}
        }
    }
}
