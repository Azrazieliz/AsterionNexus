package com.asterion.nexus

import android.content.Context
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
import kotlinx.coroutines.*
import org.json.JSONObject

/** No selection, stereo reconstruction, user-modified rules or custom seed
 * can ride on a direct geometry certificate. This form uses the two final
 * fields a reviewer also checks independently after language resolution. */
class NexusMeasuredGeometryActivity:ComponentActivity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val pin=intent.data?.let{runCatching{NexusPrivateReviewSource.parse(this,it)}.getOrNull()}
        val permit=intent.getStringExtra(NexusMeasuredProduction.EXTRA)
        if(pin==null||permit==null||pin.kind!="integrated"||pin.profile!="E03"){finish();return}
        setContent{NexusSkin{Editor(pin,permit)}}
    }

    private fun produce(c:Context,pin:NexusPrivateReviewSource.Binding,permit:String,brief:String,
                        construction:String,project:String?,signal:CancellationSignal){
        val protocol=NexusCorpusProtocol
        NexusIntegratedExecutables.learningLease(c,pin.profile){
            val route=checkNotNull(NexusMeasuredProduction.current(c,pin,permit))
            fun bounded(text:String)=text.trim().also{
                require(it.isNotBlank()&&protocol.utf8(it).size<=1048576){"Enter the instruction and construction in at most 1 MiB each."}
            }
            val input=JSONObject().put("brief",bounded(brief)).put("argument",bounded(construction))
            val controls=route.operators(c,signal)
            val body=JSONObject().put("method","nativeMeasuredGeometry").put("case",input).put("profile","E03")
                .put("producerSha256",pin.sha).put("namespace",pin.namespace).put("expected",pin.revision).put("rules",controls)
            NexusPhoneBudget.ready(c,signal)
            NexusVisualKnowledge.read(c,pin,signal){native->
                val answer=JSONObject(native.request(body.toString()))
                signal.throwIfCanceled()
                require(answer.getString("sourceRevision")==pin.revision&&protocol.sha.matches(answer.getString("operationDigest"))&&
                    answer.getJSONArray("artifacts").length()==1){"The signed producer did not deliver one complete GLB."}
                route.check(c)
                route.mark(answer)
                answer.put("geometryRequest",JSONObject().put("schema","nexus.measured-geometry/1")
                    .put("instructionDigest",protocol.digest(input)).put("knowledgeDigest",protocol.digest(controls.toString()))
                    .put("zeroSeed",true).put("producer",pin.sha).put("revision",pin.revision))
                NexusIntegratedResults.retain(c,pin,native,answer.toString(),signal,NexusIntegratedResults.Delivery(pin,project))
            }
        }
    }

    @Composable private fun Editor(pin:NexusPrivateReviewSource.Binding,permit:String){
        val scope=rememberCoroutineScope()
        val project=intent.getStringExtra("project")
        var brief by remember{mutableStateOf("")}
        var construction by remember{mutableStateOf("")}
        var active by remember{mutableStateOf<CancellationSignal?>(null)}
        var feedback by remember{mutableStateOf("")}
        DisposableEffect(pin.sha){onDispose{active?.cancel()}}
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement=Arrangement.spacedBy(14.dp)){
            TextButton(onClick={active?.cancel();finish()}){Text("‹  Geometry")}
            Text("Build a rigged model",style=MaterialTheme.typography.headlineMedium)
            Text("Direct Geometry · "+pin.revision.take(12)+" · seed 0 and approved Knowledge only. For stereo reconstruction or other controls, use the general edition.")
            OutlinedTextField(brief,{brief=it},label={Text("What to create")},enabled=active==null,minLines=3,modifier=Modifier.fillMaxWidth())
            OutlinedTextField(construction,{construction=it},label={Text("Construction, structure and proportions")},enabled=active==null,minLines=3,modifier=Modifier.fillMaxWidth())
            if(active==null)Button(enabled=brief.isNotBlank()&&construction.isNotBlank(),onClick={
                val signal=CancellationSignal()
                active=signal
                feedback="Preparing the signed geometry and textures…"
                val request=brief
                val structure=construction
                scope.launch{
                    try{
                        withContext(Dispatchers.IO){produce(applicationContext,pin,permit,request,structure,project,signal)}
                        feedback="Model saved to Results. Inspect the surface and movement before using it."
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){feedback=if(signal.isCanceled)"Stopped. Check Results for any completed output." else e.message?:"Model unavailable"}
                    finally{active=null}
                }
            }){Text("Create GLB")}
            else TextButton(onClick={active?.cancel()}){Text("Stop")}
            if(feedback.isNotBlank())Text(feedback)
            TextButton(onClick={startActivity(NexusExecutableResultsActivity.intent(this@NexusMeasuredGeometryActivity,pin.profile,project.orEmpty()))}){
                Text("View and export results")
            }
        }
    }
}
