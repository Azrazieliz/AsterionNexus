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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

/** No selection, stereo reconstruction, user-modified rules or custom seed
 * can ride on a direct geometry certificate. This form uses the two final
 * fields a reviewer also checks independently after language resolution. */
class NexusMeasuredGeometryActivity:ComponentActivity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val pin=intent.data?.let{runCatching{NexusPrivateReviewSource.parse(this,it)}.getOrNull()}
        val permit=intent.getStringExtra(NexusMeasuredProduction.EXTRA)
        if(pin==null||pin.kind!="integrated"||pin.profile!="E03"||
            (intent.getBooleanExtra(NexusFirstUse.SIMPLE_TASK,false)&&permit!=null)){finish();return}
        setContent{NexusSkin{
            if(intent.getBooleanExtra(NexusFirstUse.SIMPLE_TASK,false)&&permit==null)SignedGeometry(pin)
            else Editor(pin,permit)
        }}
    }

    private fun produce(c:Context,pin:NexusPrivateReviewSource.Binding,permit:String?,brief:String,
                        construction:String,project:String?,prepare:Boolean,signal:CancellationSignal,
                        signed:NexusSignedGeometry.Task?=null):NexusIntegratedResults.Saved{
        val protocol=NexusCorpusProtocol
        return NexusIntegratedExecutables.learningLease(c,pin.profile){
            require(signed==null||permit==null&&!prepare)
            val route=NexusMeasuredProduction.current(c,pin,permit)
            fun general():JSONObject?{
                require(NexusControlAssetWork.general(c,"E03")==pin){"The general edition changed. Reopen Geometry."}
                return NexusIntegratedExecutables.productionKnowledge(c,pin)
            }
            val approved=if(route==null)general() else null
            require(!prepare||!project.isNullOrBlank()){"Open a project to prepare a model for delivery."}
            fun bounded(text:String)=text.trim().also{
                require(it.isNotBlank()&&protocol.utf8(it).size<=1048576){"Enter the instruction and construction in at most 1 MiB each."}
            }
            signed?.let{NexusSignedGeometry.requireCurrent(c,it,project.orEmpty(),signal)}
            val input=signed?.input()?:JSONObject().put("brief",bounded(brief)).put("argument",bounded(construction))
            val defaults=route?.operators(c,signal)?:approved?.let{NexusJointActivation.production(c,pin,it,signal)}?:JSONArray()
            val controls=signed?.let{NexusSignedGeometry.controls(c,it,defaults,signal)}?:defaults
            val body=JSONObject().put("method","nativeMeasuredGeometry").put("case",input).put("profile","E03")
                .put("producerSha256",pin.sha).put("namespace",pin.namespace).put("expected",pin.revision).put("rules",controls)
                .apply{if(prepare)put("prepareInterchange",true)}
            NexusPhoneBudget.ready(c,signal)
            NexusVisualKnowledge.read(c,pin,signal){native->
                val answer=JSONObject(native.request(body.toString()))
                signal.throwIfCanceled()
                require(answer.getString("sourceRevision")==pin.revision&&protocol.sha.matches(answer.getString("operationDigest"))&&
                    answer.getJSONArray("artifacts").length()==1){"The signed producer did not deliver one complete GLB."}
                if(route!=null){
                    route.check(c)
                    route.mark(answer)
                }else{
                    val latest=general()
                    require((latest==null)==(approved==null)&&protocol.same(latest?:JSONObject(),approved?:JSONObject())){
                        "The approved project combination changed. Reopen Geometry."
                    }
                    answer.remove("measuredProduction")
                }
                try{signed?.let{NexusSignedGeometry.requireCurrent(c,it,project.orEmpty(),signal)}}
                finally{if(signed!=null)signal.setOnCancelListener(native::cancel)}
                answer.put("geometryRequest",JSONObject()
                    .put("schema",if(route==null)"nexus.direct-geometry/1" else "nexus.measured-geometry/1")
                    .put("instructionDigest",protocol.digest(input)).put("knowledgeDigest",protocol.digest(controls.toString()))
                    .put("zeroSeed",true).put("producer",pin.sha).put("revision",pin.revision)
                    .apply{if(signed!=null)put("signedTask",signed.witness())})
                val delivery=NexusIntegratedResults.Delivery(pin,project)
                if(prepare)NexusCreativeRig.seal(answer,pin,delivery,controls)
                else answer.remove("geometryExchange")
                signal.throwIfCanceled()
                NexusIntegratedResults.retainMeasuredGeometry(c,pin,native,answer,signal,delivery)
            }
        }
    }

    @Composable private fun SignedGeometry(pin:NexusPrivateReviewSource.Binding){
        val project=intent.getStringExtra("project").orEmpty()
        val lifecycle=LocalLifecycleOwner.current.lifecycle
        val scope=rememberCoroutineScope()
        var refresh by remember(pin,project){mutableIntStateOf(0)}
        var selected by remember(pin,project,refresh){mutableStateOf<NexusSignedGeometry.Task?>(null)}
        var choices by remember(pin,project,refresh){mutableStateOf<NexusSignedTaskReader.Choices<NexusSignedGeometry.Task>?>(null)}
        var saved by remember(pin,project){mutableStateOf<NexusIntegratedResults.Saved?>(null)}
        var problem by remember(pin,project){mutableStateOf("")}
        var active by remember(pin,project){mutableStateOf<CancellationSignal?>(null)}
        DisposableEffect(pin,project,lifecycle){
            val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_PAUSE)active?.cancel()}
            lifecycle.addObserver(observer)
            onDispose{lifecycle.removeObserver(observer);active?.cancel()}
        }
        LaunchedEffect(pin,project,refresh){
            val signal=CancellationSignal()
            try{choices=runInterruptible(Dispatchers.IO){NexusSignedGeometry.choices(applicationContext,project,signal)}}
            catch(stop:CancellationException){throw stop}
            catch(_:LinkageError){problem="The admitted native runtime is not available."}
            catch(_:Exception){problem="Could not read the approved Knowledge list."}
            finally{signal.cancel()}
        }
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            TextButton(onClick={active?.cancel();finish()}){Text("‹  Workspace")}
            Text("Create a 3D model",style=MaterialTheme.typography.headlineSmall)
            val listing=choices
            if(listing==null&&problem.isBlank())Text("Checking approved Knowledge…")
            else if(listing!=null&&listing.tasks.isEmpty())Text("No compatible signed Geometry task was found. Choose an approved task with a model instruction and construction description.")
            if((listing?.unavailable?:0)>0)Text("Some retained files could not be used. Tasks with unsupported inputs were not run.")
            for(task in listing?.tasks.orEmpty()){
                val title=task.title+" · "+task.pin.profile+" · "+task.pin.revision.take(10)
                OutlinedButton(enabled=active==null,onClick={selected=task;problem="";saved=null}){
                    Text(if(selected==task)"Selected: "+title else title)
                }
            }
            val chosen=selected
            Button(enabled=chosen!=null&&active==null,onClick={
                if(chosen==null||active!=null||!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))return@Button
                val signal=CancellationSignal()
                active=signal;saved=null;problem=""
                scope.launch{
                    try{
                        val result=withContext(Dispatchers.IO){
                            produce(applicationContext,pin,permit=null,brief=chosen.brief,construction=chosen.construction,
                                project=project,prepare=false,signal=signal,signed=chosen)
                        }
                        signal.throwIfCanceled()
                        saved=result
                    }catch(stop:CancellationException){signal.cancel();throw stop}
                    catch(_:LinkageError){problem="The admitted native runtime is not available."}
                    catch(e:Exception){problem=if(signal.isCanceled)"Stopped. Check Saved models for any completed output."
                        else e.message?:"Could not create this model."}
                    finally{if(active===signal)active=null}
                }
            }){Text("Run")}
            if(active!=null){
                Text("Creating and verifying the GLB…")
                TextButton(onClick={active?.cancel()}){Text("Stop")}
            }
            if(problem.isNotBlank())Text(problem,color=MaterialTheme.colorScheme.error)
            saved?.let{model->
                Text("Model saved as GLB.")
                Button(onClick={
                    startActivity(NexusExecutableResultsActivity.focus(this@NexusMeasuredGeometryActivity,NexusResultIndex.media(model)))
                }){Text("Open saved model")}
            }
            TextButton(enabled=active==null,onClick={problem="";refresh++}){Text("Refresh Knowledge")}
            TextButton(enabled=active==null,onClick={
                startActivity(NexusExecutableResultsActivity.intent(this@NexusMeasuredGeometryActivity,pin.profile,project))
            }){Text("Saved models")}
        }
    }

    @Composable private fun Editor(pin:NexusPrivateReviewSource.Binding,permit:String?){
        val scope=rememberCoroutineScope()
        val project=intent.getStringExtra("project")
        var brief by remember{mutableStateOf("")}
        var prepare by remember{mutableStateOf(false)}
        var construction by remember{mutableStateOf("")}
        var active by remember{mutableStateOf<CancellationSignal?>(null)}
        var feedback by remember{mutableStateOf("")}
        var saved by remember(pin.sha,project){mutableStateOf<NexusIntegratedResults.Saved?>(null)}
        DisposableEffect(pin.sha){onDispose{active?.cancel()}}
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement=Arrangement.spacedBy(14.dp)){
            TextButton(onClick={active?.cancel();finish()}){Text("‹  Geometry")}
            Text("Build a rigged model",style=MaterialTheme.typography.headlineMedium)
            Text((if(permit==null)"General edition · " else "Reviewed operation · ")+pin.revision.take(12)+
                " · fixed seed and approved Knowledge. Generated proportions and movement still need your review.")
            NexusAssetBriefPanel(this@NexusMeasuredGeometryActivity,pin,active==null,
                useDirection=if(brief.isBlank())({text:String->brief=text})else null)
            OutlinedTextField(brief,{brief=it},label={Text("What to create")},enabled=active==null,minLines=3,modifier=Modifier.fillMaxWidth())
            OutlinedTextField(construction,{construction=it},label={Text("Construction, structure and proportions")},enabled=active==null,minLines=3,modifier=Modifier.fillMaxWidth())
            if(!project.isNullOrBlank()){
                Row(Modifier.fillMaxWidth()){
                    Checkbox(checked=prepare,onCheckedChange={prepare=it},enabled=active==null)
                    Text("Prepare this rig for project use and possible Control delivery",modifier=Modifier.padding(top=10.dp))
                }
                if(prepare)Text("Checks the full texture, joint hierarchy and weights. Requires local, export and sharing rights. Nothing leaves Nexus here. Uncheck to save locally if the stricter check fails.")
            }else Text("Open Geometry from a project to prepare an interchange rig.")
            if(active==null)Button(enabled=brief.isNotBlank()&&construction.isNotBlank(),onClick={
                val signal=CancellationSignal()
                active=signal
                feedback="Preparing the signed geometry and textures…"
                val request=brief
                val structure=construction
                val transfer=prepare
                scope.launch{
                    try{
                        saved=withContext(Dispatchers.IO){produce(applicationContext,pin,permit,request,structure,project,transfer,signal)}
                        feedback=if(transfer)"Rig saved to Results. Review the model before any separate delivery."
                            else "Model saved to Results. Inspect the surface and movement before using it."
                    }catch(e:CancellationException){throw e}
                    catch(e:Exception){feedback=if(signal.isCanceled)"Stopped. Check Results for any completed output." else e.message?:"Model unavailable"}
                    finally{active=null}
                }
            }){Text("Create GLB")}
            else TextButton(onClick={active?.cancel()}){Text("Stop")}
            if(feedback.isNotBlank())Text(feedback)
            saved?.let{model->
                TextButton(enabled=active==null,onClick={
                    try{
                        val owner=this@NexusMeasuredGeometryActivity
                        val uri=NexusIntegratedResults.uri(owner,model)
                        check(NexusFileOpen.openNative(owner,uri,model.mime,model.name+".glb",-1L))
                    }catch(_:Exception){feedback="The exact saved model could not be opened. Check Results."}
                }){Text("Inspect saved model in 3D")}
            }
            TextButton(onClick={startActivity(NexusExecutableResultsActivity.intent(this@NexusMeasuredGeometryActivity,pin.profile,project.orEmpty()))}){
                Text("View and export results")
            }
        }
    }
}
