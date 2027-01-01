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
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** A Knowledge type is an output choice for E09, never a request to create
 * an Executable. K07 retains its independent canonical admission interface. */
class NexusKnowledgeCreationActivity:ComponentActivity(){
    companion object{
        private const val TYPE="nexus.knowledge-type"
        private const val REVIEW="nexus.knowledge-study-review"
        private const val STUDIES="nexus.explicit-creator-studies"
        private const val DEVELOP="nexus.independent-knowledge-study"
        private const val ORDINARY_REFERENCE="nexus.ordinary-reference-study"
        private const val CATALOG_CHARACTER="nexus.catalog-character"
        private const val DIRECT_AUTHOR="nexus.direct-authoring-mode"
        private const val THEME_METHOD="nexus.exact-theme-method"
        internal fun themeMethod(c:Context,pin:NexusPrivateReviewSource.Binding,project:String):Intent{
            require(pin.kind=="knowledge"&&pin.profile=="K02")
            return directAuthor(c,"K03",project,"theme").putExtra(THEME_METHOD,NexusPrivateReviewSource.uri(c,pin).toString())
        }
        internal fun directAuthor(c:Context,type:String,project:String,source:String):Intent{
            require((type to source) in setOf("K01" to "character","K02" to "written","K03" to "theme","K03" to "concept","K03" to "references",
                "K04" to "references","K05" to "references","K06" to "concept"))
            return intent(c,type).putExtra(DIRECT_AUTHOR,source).putExtra("project",project)
        }
        internal fun catalogCharacter(c:Context,name:String,series:String,canonicalId:String)=
            Intent(c,NexusKnowledgeCreationActivity::class.java).putExtra(CATALOG_CHARACTER,canonicalId)
                .putExtra("characterName",name).putExtra("characterSeries",series)
        internal fun references(c:Context,type:String,project:String)=intent(c,type)
            .putExtra(ORDINARY_REFERENCE,true).putExtra(STUDIES,true).putExtra("project",project)
        internal fun develop(c:Context,row:org.json.JSONObject):Intent{
            val pin=NexusKnowledgeFiles.binding(row)
            require(pin.profile in setOf("K01","K02","K03","K04","K05","K06"))
            return intent(c,pin.profile).setData(NexusPrivateReviewSource.uri(c,pin))
                .putExtra(DEVELOP,true).putExtra("project",row.optString("project"))
        }
        internal fun studies(c:Context,project:String?=null)=Intent(c,NexusKnowledgeCreationActivity::class.java)
            .putExtra(STUDIES,true).putExtra("project",project)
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
        if(intent.hasExtra(DIRECT_AUTHOR)){
            val source=intent.getStringExtra(DIRECT_AUTHOR)
            val project=intent.getStringExtra("project").orEmpty()
            if(intent.data!=null||intent.hasExtra(NexusMeasuredProduction.EXTRA)){finish();return}
            when(requested to source){
                "K01" to "character"->setContent{NexusSkin{NexusDirectCharacterScreen(this@NexusKnowledgeCreationActivity,null,project){finish()}}}
                "K02" to "written"->setContent{NexusSkin{NexusDirectWrittenCreatorScreen(this@NexusKnowledgeCreationActivity,null,project){finish()}}}
                "K03" to "theme"->{
                    val method=intent.getStringExtra(THEME_METHOD)?.let{raw->
                        runCatching{NexusPrivateReviewSource.parse(this,android.net.Uri.parse(raw))}.getOrNull()
                    }
                    if(intent.hasExtra(THEME_METHOD)&&(method==null||method.kind!="knowledge"||method.profile!="K02")){finish();return}
                    setContent{NexusSkin{NexusThemeCreationStudio(this@NexusKnowledgeCreationActivity,null,project,method){finish()}}}
                }
                "K03" to "concept","K06" to "concept"->setContent{NexusSkin{NexusDirectConceptCreatorScreen(this@NexusKnowledgeCreationActivity,checkNotNull(requested),null,project){finish()}}}
                "K03" to "references","K04" to "references","K05" to "references"->setContent{NexusSkin{NexusDirectReferenceCreatorScreen(this@NexusKnowledgeCreationActivity,checkNotNull(requested),null,project){finish()}}}
                else->finish()
            }
            return
        }
        if(intent.hasExtra(CATALOG_CHARACTER)){
            val id=intent.getStringExtra(CATALOG_CHARACTER).orEmpty()
            val name=intent.getStringExtra("characterName").orEmpty()
            val series=intent.getStringExtra("characterSeries").orEmpty()
            if(!id.matches(Regex("CH[0-9]+"))||name.isBlank()||series.isBlank()||intent.data!=null){finish();return}
            setContent{NexusSkin{NexusDirectCharacterScreen(this@NexusKnowledgeCreationActivity,null,
                intent.getStringExtra("project").orEmpty(),name,series,id){finish()}}}
            return
        }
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
        if(intent.getBooleanExtra(DEVELOP,false)){
            val pin=runCatching{NexusPrivateReviewSource.parse(this,checkNotNull(intent.data))}.getOrNull()
            if(pin==null||pin.kind!="knowledge"||pin.profile!=requested||pin.profile=="K07"||intent.hasExtra(NexusMeasuredProduction.EXTRA)){finish();return}
            setContent{NexusSkin{NexusVisualStudyScreen(this@NexusKnowledgeCreationActivity,pin.profile,pin,null){finish()}}}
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
        val studies=intent.getBooleanExtra(STUDIES,false)
        val ordinaryReference=intent.getBooleanExtra(ORDINARY_REFERENCE,false)
        val simpleTask=!measured&&(intent.getBooleanExtra(NexusFirstUse.SIMPLE_TASK,false)||
            (requested==null&&!studies))
        if(simpleTask){
            // Older callers may still pass a type. An ordinary route must
            // never turn that hint into a study, a lesson, or authoring.
            if(requested=="K01"){
                // Direct ordinary K01 authoring/research is independent of
                // the historical first-file benchmark and its roster.
                setContent{NexusSkin{NexusDirectCharacterScreen(this@NexusKnowledgeCreationActivity,incoming,project.orEmpty()){finish()}}}
                return
            }
            setContent{NexusSkin{
                if(incoming==null)NexusAstraCreator(this,project.orEmpty()){
                    startActivity(NexusExecutableLearningActivity.training(this,"E09",project))
                }else NexusSignedCreatorScreen(this,incoming,project.orEmpty())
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
                                if(ordinaryReference){
                                    Text("No complete learned Creator edition is ready for this study.")
                                    OutlinedButton(onClick={reload++}){Text("Check again")}
                                }else NexusFirstUsePanel("E09", project, idle = true, inLearning = false) { verified ->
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
