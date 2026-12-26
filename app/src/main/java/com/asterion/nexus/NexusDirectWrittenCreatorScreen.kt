package com.asterion.nexus

import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject

@Composable internal fun NexusDirectWrittenCreatorScreen(activity:NexusKnowledgeCreationActivity,
    pin:NexusPrivateReviewSource.Binding?,project:String,onBack:()->Unit){
    var selected by rememberSaveable{mutableStateOf<String?>(null)}
    var running by remember{mutableStateOf<CancellationSignal?>(null)}
    var status by remember{mutableStateOf("")}
    var saved by remember{mutableStateOf<JSONObject?>(null)}
    val scope=rememberCoroutineScope()
    val active by rememberUpdatedState(running)
    DisposableEffect(Unit){onDispose{active?.cancel()}}
    BackHandler{if(running!=null)running?.cancel()else onBack()}
    val chooser=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){
        if(it!=null&&running==null){
            val retained=runCatching{NexusRetainedRead.retain(activity.applicationContext,it)}.isSuccess
            selected=it.toString();saved=null
            status=if(retained)"" else "This provider may require you to select the same document again after reopening."
        }
    }
    Surface(Modifier.fillMaxSize()){
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            TextButton(onClick={if(running!=null)running?.cancel()else onBack()}){Text("‹  Back")}
            Text("Create a Methodology",style=MaterialTheme.typography.headlineSmall)
            Text("Choose your complete written Methodology. Creator constructs the independent editable Knowledge file and keeps the original text.")
            OutlinedButton(enabled=running==null,onClick={chooser.launch(arrayOf("text/plain","text/markdown"))}){
                Text(if(selected==null)"Choose document" else "Change document")
            }
            if(selected!=null)Text("Written document selected")
            Button(enabled=selected!=null&&running==null,onClick={
                val source=selected?:return@Button
                val signal=CancellationSignal();running=signal;status="Constructing Knowledge…";saved=null
                scope.launch{
                    try{
                        val result=withContext(Dispatchers.IO){
                            NexusDirectWrittenCreator.run(activity.applicationContext,Uri.parse(source),pin,project,signal)
                        }
                        saved=result;status="Methodology saved."
                    }catch(stop:CancellationException){signal.cancel();throw stop}
                    catch(_:OperationCanceledException){status="Stopped. Your original was not changed."}
                    catch(e:NexusApprovedCreateEdition.Unavailable){status=e.message.orEmpty()}
                    catch(e:Exception){
                        status=if(signal.isCanceled)"Stopped. Your original was not changed."
                            else if(NexusResidentBudget.retryablePressure(e))"Temporarily interrupted. Create resumes the same retained construction."
                            else "Creator could not construct a complete Methodology. "+(e.message?.take(220)?: "The original is unchanged.")
                    }finally{if(running===signal)running=null}
                }
            }){Text("Create")}
            if(running!=null){LinearProgressIndicator(Modifier.fillMaxWidth());TextButton(onClick={running?.cancel()}){Text("Stop")}}
            if(status.isNotBlank())Text(status)
            saved?.let{row->TextButton(enabled=running==null,onClick={activity.startActivity(NexusKnowledgeFiles.opening(activity,row))}){Text("Open Methodology")}}
        }
    }
}

/** Text-first creation is independent of visual-reference development. The
 * native complete-file constructor must actually return a valid derivative;
 * a concept is not silently relabelled as a measured visual study. */
@Composable internal fun NexusDirectConceptCreatorScreen(activity:NexusKnowledgeCreationActivity,profile:String,
    pin:NexusPrivateReviewSource.Binding?,project:String,onBack:()->Unit){
    require(profile=="K03"||profile=="K06")
    val type=if(profile=="K03")"Theme" else "Motion"
    var title by rememberSaveable{mutableStateOf("")}
    var brief by rememberSaveable{mutableStateOf("")}
    var running by remember{mutableStateOf<CancellationSignal?>(null)}
    var status by remember{mutableStateOf("")}
    var saved by remember{mutableStateOf<JSONObject?>(null)}
    val scope=rememberCoroutineScope()
    val active by rememberUpdatedState(running)
    DisposableEffect(Unit){onDispose{active?.cancel()}}
    BackHandler{if(running!=null)running?.cancel()else onBack()}
    Surface(Modifier.fillMaxSize()){
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            TextButton(onClick={if(running!=null)running?.cancel()else onBack()}){Text("‹  Back")}
            Text("Create a $type",style=MaterialTheme.typography.headlineSmall)
            OutlinedTextField(title,{title=it},label={Text("$type name")},enabled=running==null,modifier=Modifier.fillMaxWidth(),singleLine=true)
            OutlinedTextField(brief,{brief=it},label={Text(if(profile=="K03")"Concept and artistic circumstances" else "Describe movement and timing")},
                enabled=running==null,modifier=Modifier.fillMaxWidth(),minLines=4)
            Button(enabled=title.isNotBlank()&&brief.isNotBlank()&&running==null,onClick={
                val requestedTitle=title;val requestedBrief=brief;val signal=CancellationSignal()
                running=signal;status="Constructing $type Knowledge…";saved=null
                scope.launch{
                    try{
                        saved=withContext(Dispatchers.IO){NexusDirectWrittenCreator.concept(activity.applicationContext,profile,requestedTitle,requestedBrief,pin,project,signal)}
                        status="$type Knowledge saved."
                    }catch(stop:CancellationException){signal.cancel();throw stop}
                    catch(_:OperationCanceledException){status="Stopped. The concept remains unchanged."}
                    catch(e:NexusApprovedCreateEdition.Unavailable){status=e.message.orEmpty()}
                    catch(e:Exception){status=if(NexusResidentBudget.retryablePressure(e))
                        "Temporarily interrupted. Create resumes the same retained construction."
                        else "Creator could not construct a complete $type. "+(e.message?.take(220)?:"The concept remains unchanged.")}
                    finally{if(running===signal)running=null}
                }
            }){Text("Create")}
            if(running!=null){LinearProgressIndicator(Modifier.fillMaxWidth());TextButton(onClick={running?.cancel()}){Text("Stop")}}
            if(status.isNotBlank())Text(status)
            saved?.let{row->TextButton(enabled=running==null,onClick={activity.startActivity(NexusKnowledgeFiles.opening(activity,row))}){Text("Open $type")}}
        }
    }
}
