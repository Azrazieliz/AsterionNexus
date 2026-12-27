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

/** Ordinary creation is distinct from a comparison/study. Source selection
 * is optional for an identified Character when attributed public media exists. */
@Composable internal fun NexusDirectReferenceCreatorScreen(activity:NexusKnowledgeCreationActivity,profile:String,
    pin:NexusPrivateReviewSource.Binding?,project:String,character:NexusDirectCharacterLookup.Member?=null,onBack:()->Unit){
    require(profile in setOf("K01","K03","K04","K05")&&(profile=="K01")== (character!=null))
    val type=when(profile){"K01"->"Character";"K03"->"Theme";"K04"->"Art Style";else->"Artist"}
    var title by rememberSaveable{mutableStateOf(character?.name.orEmpty())}
    var brief by rememberSaveable{mutableStateOf("")}
    var sources by rememberSaveable{mutableStateOf(arrayListOf<String>())}
    var openingLibrary by remember{mutableStateOf(false)}
    var running by remember{mutableStateOf<CancellationSignal?>(null)}
    var message by remember{mutableStateOf("")}
    var saved by remember{mutableStateOf<JSONObject?>(null)}
    val scope=rememberCoroutineScope()
    val active by rememberUpdatedState(running)
    DisposableEffect(Unit){onDispose{active?.cancel()}}
    BackHandler{if(running!=null)running?.cancel()else onBack()}
    val chooser=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){uris->
        if(running==null){
            val selected=uris.filter{it.scheme=="content"}
            val retained=selected.map{runCatching{NexusRetainedRead.retain(activity.applicationContext,it)}.isSuccess}
            sources=ArrayList((sources+selected.map(Uri::toString)).distinct())
            saved=null;message=if(retained.all{it})"" else "Some providers may require you to select the same references again after reopening."
        }
    }
    Surface(Modifier.fillMaxSize()){
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            TextButton(onClick={if(running!=null)running?.cancel()else onBack()}){Text("‹  Back")}
            Text("Create a $type",style=MaterialTheme.typography.headlineSmall)
            if(character!=null){
                Text(character.name+" · "+character.series,style=MaterialTheme.typography.titleMedium)
                Text("Creator looks up the selected identity's attributed public evidence. Add your own references if you have them.")
            }else{
                OutlinedTextField(title,{title=it;saved=null},label={Text("$type name")},enabled=running==null,modifier=Modifier.fillMaxWidth(),singleLine=true)
                Text(when(profile){
                    "K05"->"Select complete recordings of the artist, including vocal performances for the voice package."
                    "K03"->"Select original illustrations of the desired idea, staging or visual relationships. Use different works when possible."
                    else->"Select original illustrations that demonstrate the style across different works."
                })
            }
            OutlinedTextField(brief,{brief=it},label={Text(if(profile=="K03")"Theme meaning and artistic intention" else "Optional context")},enabled=running==null,modifier=Modifier.fillMaxWidth())
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedButton(enabled=running==null,onClick={chooser.launch(arrayOf(if(profile=="K05")"audio/*" else "image/*"))}){Text("Add references")}
                OutlinedButton(enabled=running==null,onClick={openingLibrary=true}){Text("Library")}
            }
            sources.forEachIndexed{index,source->
                Row(horizontalArrangement=Arrangement.SpaceBetween,modifier=Modifier.fillMaxWidth()){
                    Text("Reference "+(index+1),modifier=Modifier.weight(1f))
                    TextButton(enabled=running==null,onClick={sources=ArrayList(sources.filterNot{it==source});saved=null}){Text("Remove")}
                }
            }
            Button(enabled=running==null&&title.isNotBlank()&&(character!=null||sources.isNotEmpty()),onClick={
                val requestedTitle=title.trim();val requestedBrief=brief;val uris=sources.map(Uri::parse)
                val signal=CancellationSignal();running=signal;saved=null;message="Acquiring exact references and constructing $type Knowledge…"
                scope.launch{
                    try{
                        saved=withContext(Dispatchers.IO){NexusDirectReferenceCreator.run(activity.applicationContext,profile,requestedTitle,
                            requestedBrief,character?.series,character?.reference,uris,character,pin,project,signal)}
                        message="$type saved. Native structure reopened; independent quality evaluation remains available."
                    }catch(stop:CancellationException){signal.cancel();throw stop}
                    catch(_:OperationCanceledException){message="Stopped. Your originals remain unchanged."}
                    catch(e:NexusApprovedCreateEdition.Unavailable){message=e.message.orEmpty()}
                    catch(e:Exception){message=if(signal.isCanceled)"Stopped." else
                        if(e.message?.startsWith("No attributed public image")==true)e.message.orEmpty()
                        else if(NexusResidentBudget.retryablePressure(e))"Temporarily interrupted. Create resumes the same retained construction."
                        else "Creator could not construct the complete $type. "+(e.message?.take(220)?:"The originals are unchanged.")}
                    finally{if(running===signal)running=null}
                }
            }){Text("Create")}
            if(running!=null){LinearProgressIndicator(Modifier.fillMaxWidth());TextButton(onClick={running?.cancel()}){Text("Stop")}}
            if(message.isNotBlank())Text(message)
            saved?.let{row->TextButton(enabled=running==null,onClick={activity.startActivity(NexusKnowledgeFiles.opening(activity,row))}){Text("Open $type")}}
        }
    }
    if(openingLibrary)CreatorLibrary(sources.mapIndexed{i,u->NexusCreatorTask.Original(u,"Reference "+(i+1))},
        Int.MAX_VALUE,{selected->sources=ArrayList(selected.map{it.uri}.distinct());openingLibrary=false;saved=null},{openingLibrary=false})
}
