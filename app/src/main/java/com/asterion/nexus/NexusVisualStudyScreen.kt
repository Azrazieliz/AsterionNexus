package com.asterion.nexus

import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject

@Composable
internal fun NexusVisualStudyScreen(activity:ComponentActivity,type:String,other:()->Unit){
    val c=activity.applicationContext
    val studies=NexusVisualKnowledge
    val scope=rememberCoroutineScope()
    var brief by remember{mutableStateOf("")}
    var uris by remember{mutableStateOf(emptyList<Uri>())}
    var prior by remember{mutableStateOf<JSONObject?>(null)}
    var reuse by remember{mutableStateOf(emptyList<JSONObject>())}
    var available by remember{mutableStateOf(emptyList<JSONObject>())}
    var result by remember{mutableStateOf<JSONObject?>(null)}
    var message by remember{mutableStateOf("")}
    var active by remember{mutableStateOf<CancellationSignal?>(null)}
    val enabled=active==null
    DisposableEffect(Unit){onDispose{active?.cancel()}}
    LaunchedEffect(result){
        available=withContext(Dispatchers.IO){studies.list(c)}
        prior=prior?.let{old->available.find{it.getString("sha256")==old.getString("sha256")}?:old}
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){more->
        if(uris.size+more.size<=16)uris=uris+more else message="Choose up to 16 originals."
    }
    Surface(Modifier.fillMaxSize()){
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
                verticalArrangement=Arrangement.spacedBy(10.dp)){
            TextButton(onClick={activity.finish()}){Text("‹  Workspace")}
            Text(NexusAstraExecutables.knowledge.getValue(type),style=MaterialTheme.typography.headlineSmall)
            Text(when(type){
                "K02"->"Fit a colour transformation. Add three or more aligned before and after pairs, in alternating order."
                "K03"->"Learn spatial light and colour relationships from at least three compositions."
                else->"Learn tonal curves from at least three examples of the same rendering style."
            })
            Text("Use opaque images. File Creator studies 32 × 32 projections and reserves the final example or pair for comparison.")
            TextButton(enabled=enabled,onClick=other){Text("Open the full File Creator workspace")}
            for(row in available.filter{it.getString("profile")==type}){
                OutlinedButton(enabled=enabled,onClick={
                    prior=if(prior===row)null else row
                    brief=prior?.getString("title").orEmpty()
                    reuse=emptyList()
                }){Text((if(prior===row)"Adding to " else "Improve ")+studies.label(row))}
            }
            if(type=="K02")for(row in available.filter{it.getString("profile") in listOf("K03","K04")}){
                Row{
                    Checkbox(checked=row in reuse,enabled=enabled,onCheckedChange={on->
                        reuse=if(on)reuse.filter{it.getString("profile")!=row.getString("profile")}+row else reuse-row
                    })
                    Text("Apply first · "+studies.label(row))
                }
            }
            OutlinedTextField(value=brief,onValueChange={brief=it},label={Text("Purpose and intended result")},enabled=enabled)
            uris.forEachIndexed{i,uri->
                val role=if(type!="K02")"Example" else if(i%2==0)"Before" else "After"
                Text((i+1).toString()+" · $role · "+uri.lastPathSegment.orEmpty().takeLast(60))
            }
            Row{
                OutlinedButton(onClick={picker.launch(arrayOf("image/*"))},enabled=enabled){Text("Add originals")}
                TextButton(onClick={uris=uris.dropLast(1)},enabled=enabled&&uris.isNotEmpty()){Text("Remove last")}
            }
            if(enabled){
                Button(enabled=brief.isNotBlank()&&uris.isNotEmpty(),onClick={
                    val signal=CancellationSignal()
                    active=signal
                    message=""
                    result=null
                    scope.launch{
                        try{
                            val row=withContext(Dispatchers.IO){studies.create(c,type,brief,uris,prior,reuse,signal)}
                            result=row
                            prior=row
                            uris=emptyList()
                            reuse=emptyList()
                            val comparison=row.getJSONObject("comparison")
                            val best=comparison.getJSONArray("alternatives").getJSONObject(comparison.getInt("selected"))
                            message="Saved and reopened. Selected channel errors "+best.getJSONArray("channelMAE")+
                                ". Independent quality remains unevaluated."
                        }catch(cancel:CancellationException){throw cancel}
                        catch(_:LinkageError){message="The native runtime is unavailable."}
                        catch(problem:Exception){message=if(signal.isCanceled)"Cancelled" else problem.message?:"Construction incomplete"}
                        finally{active=null}
                    }
                }){Text(if(prior==null)"Construct Knowledge" else "Construct next revision")}
            }else{
                LinearProgressIndicator(Modifier.fillMaxWidth())
                TextButton(onClick={active?.cancel()}){Text("Cancel")}
            }
            if(message.isNotEmpty())Text(message)
            result?.let{row->Button(onClick={activity.startActivity(NexusKnowledgeFiles.opening(c,row))}){Text("Inspect Knowledge")}}
        }
    }
}
