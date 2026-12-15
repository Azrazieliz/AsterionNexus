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
        if(requested==null){
            setContent{NexusSkin{NexusKnowledgeChoices(this,intent.getStringExtra("project")){finish()}}}
            return
        }
        val type=requested.takeIf{it in NexusAstraExecutables.knowledge&&it!="K07"}?:run{finish();return}
        setContent{NexusSkin{
            val project = intent.getStringExtra("project")
            val reviewed = intent.hasExtra(NexusMeasuredProduction.EXTRA)
            // Navigation hint only. The actual study still reopens and
            // authorizes its producer before it may touch any original.
            var ready by remember(type) { mutableStateOf<Boolean?>(if (reviewed) true else null) }
            LaunchedEffect(type) {
                if (!reviewed) {
                    ready = try {
                        withContext(Dispatchers.IO) { NexusIntegratedExecutables.firstUse(applicationContext, "E09").edition }
                    } catch (cancel: kotlinx.coroutines.CancellationException) { throw cancel }
                    catch (_: Exception) { false }
                    catch (_: LinkageError) { false }
                }
            }
            if (ready != true) {
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        TextButton(onClick = { finish() }) { Text("‹  Workspace") }
                        Text("Create " + NexusAstraExecutables.knowledge.getValue(type), style = MaterialTheme.typography.headlineSmall)
                        if (ready == null) LinearProgressIndicator(Modifier.fillMaxWidth()) else {
                            Text("Set up File Creator before choosing study originals.")
                            NexusFirstUsePanel("E09", project, idle = true, inLearning = false) { ready = true }
                        }
                    }
                }
                return@NexusSkin
            }
            var visual by remember{mutableStateOf(type in setOf("K01","K02","K03","K04","K05","K06"))}
            if(visual){
                NexusVisualStudyScreen(this@NexusKnowledgeCreationActivity,type){visual=false}
                return@NexusSkin
            }
            var message by remember{mutableStateOf("")}
            var loading by remember{mutableStateOf(true)}
            LaunchedEffect(type){
                val signal=CancellationSignal()
                try{
                    val creator=withContext(Dispatchers.IO){NexusIntegratedExecutables.reconcile(applicationContext,"E09",signal)}
                    if(creator!=null){
                        startActivity(Intent(this@NexusKnowledgeCreationActivity,NexusNativeAsterionActivity::class.java)
                            .setData(NexusPrivateReviewSource.uri(applicationContext,creator.binding))
                            .putExtra(TYPE,type).putExtra("project",intent.getStringExtra("project")).putExtra("title","Create "+NexusAstraExecutables.knowledge.getValue(type)))
                        finish()
                    }else message="File Creator is initialized. A usable learned state is required to construct Knowledge."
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
                        Button(onClick={startActivity(NexusExecutableLearningActivity.intent(this@NexusKnowledgeCreationActivity,"E09").putExtra("project",project))}){
                            Text("File Creator learning")
                        }
                    }
                }
            }
        }}
    }
}
