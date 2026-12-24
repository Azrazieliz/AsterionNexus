package com.asterion.nexus

import android.app.Activity
import android.os.CancellationSignal
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject
import java.util.UUID

/** Artwork is a real specialist workspace. It does not expose a JSON editor,
 * require a signed task carrier or ask the owner to author an internal prompt.
 * The signed executable and selected Knowledge still undergo the same native
 * admission/closure checks as the existing general visual canvas. */
@Composable
internal fun NexusArtworkStudio(activity:Activity,project:String?,hostIdle:Boolean){
    val app=activity.applicationContext
    val scope=rememberCoroutineScope()
    var rows by remember(project){mutableStateOf<List<JSONObject>?>(null)}
    var selected by remember(project){mutableStateOf<Map<String,JSONObject>>(emptyMap())}
    var versions by remember{mutableStateOf<List<NexusArtworkKnowledge.Version>>(emptyList())}
    var versionId by remember{mutableStateOf<String?>(null)}
    var scoreValues by remember{mutableStateOf<Map<String,String>>(emptyMap())}
    var picker by remember{mutableStateOf<String?>(null)}
    var query by remember{mutableStateOf("")}
    var refresh by remember{mutableIntStateOf(0)}
    var busy by remember{mutableStateOf<CancellationSignal?>(null)}
    var status by remember{mutableStateOf("")}
    var output by remember{mutableStateOf<NexusIntegratedResults.Saved?>(null)}
    var automatic by remember{mutableStateOf(NexusArtworkLearning.enabled(app))}
    var options by rememberSaveable{mutableStateOf(false)}
    var width by rememberSaveable{mutableStateOf("1536")}
    var height by rememberSaveable{mutableStateOf("2048")}
    var candidates by rememberSaveable{mutableStateOf("3")}
    var steps by rememberSaveable{mutableStateOf("")}
    // Same exact inputs/seed resume the interrupted native window journal.
    var seed by rememberSaveable{mutableStateOf(UUID.randomUUID().toString())}
    val idle=busy==null&&hostIdle
    val profileLabels=linkedMapOf("K01" to "Character", "K03" to "Theme", "K04" to "Art style", "K02" to "Methodology (optional)")
    val access=remember(project,refresh){CancellationSignal()}
    DisposableEffect(access){onDispose{access.cancel();busy?.cancel()}}
    LaunchedEffect(access){
        rows=try{withContext(Dispatchers.IO){NexusKnowledgeFiles.entries(app,access).filter(NexusArtworkKnowledge::compatible)
            .filter{it.optString("project").let{p->p.isEmpty()||p==project.orEmpty()}}
            .sortedBy{it.optString("title").lowercase(java.util.Locale.ROOT)}}} catch (cancel:CancellationException){throw cancel}catch(_:Exception){emptyList()}
    }
    val theme=selected["K03"]
    LaunchedEffect(theme?.optString("sha256")){
        versions=emptyList();versionId=null;scoreValues=emptyMap()
        if(theme!=null){
            val signal=CancellationSignal()
            try{
                versions=withContext(Dispatchers.IO){NexusArtworkKnowledge.versions(app,theme,signal)}
                versionId=versions.firstOrNull{it.default}?.id
            }catch(cancel:CancellationException){signal.cancel();throw cancel}catch(_:Exception){versions=emptyList()}
        }
    }
    fun title(row:JSONObject)=row.optString("title").ifBlank{NexusInitialBaselines.profiles.getValue(row.getString("profile"))}
    fun run(){
        if(!idle)return
        val w=width.toIntOrNull()?:return;val h=height.toIntOrNull()?:return
        val n=candidates.toIntOrNull()?:return
        val count=steps.takeIf{it.isNotBlank()}?.toIntOrNull()
        if(steps.isNotBlank()&&count==null)return
        val exact=selected.values.toList()
        val chosenVersion=versionId
        val chosenScores=scoreValues.filterValues{it.isNotBlank()}.mapValues{it.value.toDoubleOrNull()?:return}
        val signal=CancellationSignal();busy=signal;output=null;status="Preparing artwork"
        scope.launch{
            try{
                val result=withContext(Dispatchers.IO){
                    val plan=NexusArtworkPlan(n,count,chosenVersion,chosenScores)
                    val pin=NexusOrdinaryVisualEdition.open(app,"E01",signal)
                    exact.forEach{NexusKnowledgeFiles.requireStudySelection(app,it)}
                    // Internal direction comes from the chosen immutable file identities.
                    // Neither an external text prompt nor raw proxy images are used.
                    val direction="Original anime illustration"
                    val grid=NexusCanvasCapacity.inspect(app,pin,signal,artwork=true)
                    val capacity=NexusCanvasCapacity.Plan(grid,w,h,false,plan)
                    var saved:NexusIntegratedResults.Saved?=null
                    NexusIntegratedExecutables.learningLease(app,"E01"){
                        NexusProgressiveCanvas.run(app,pin,direction,w,h,seed,exact,null,null,signal,
                            approved=capacity,project=project,artwork=plan,onSaved={saved=it}){message->
                            scope.launch(Dispatchers.Main){if(busy===signal)status=message}
                        }
                    }
                    val complete=checkNotNull(saved)
                    signal.throwIfCanceled()
                    val delivery=NexusArtworkLibrary.publish(app,complete,signal)
                    complete to delivery
                }
                signal.throwIfCanceled()
                output=result.first
                status=if(result.second.cloudQueued)"Saved to Library · TeraBox sync queued" else "Saved to Library"
            }catch(cancel:CancellationException){signal.cancel();throw cancel} catch (stopped:android.os.OperationCanceledException){status="Paused. Run again to resume the same artwork."} catch (e:NexusOrdinaryVisualEdition.Unavailable){status=e.message.orEmpty()} catch (e:Exception){status=if(signal.isCanceled)"Paused. Run again to resume." else e.message?:"Artwork could not finish."} catch (failure:LinkageError){status="The native Artwork runtime is unavailable."} finally {if(busy===signal)busy=null}
        }
    }
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(12.dp)){
        Text("Artwork",style=MaterialTheme.typography.headlineSmall)
        Text("Select Knowledge to direct the illustration.",style=MaterialTheme.typography.bodyMedium)
        for((role,label) in profileLabels){
            val subjects=selected.values.filter{it.getString("profile")==role}
            Surface(Modifier.fillMaxWidth().clickable(enabled=idle){picker=role;query=""},shape=MaterialTheme.shapes.medium,
                color=MaterialTheme.colorScheme.surfaceVariant){
                Row(Modifier.padding(14.dp),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){
                        Text(label,style=MaterialTheme.typography.labelLarge)
                        Text(if(subjects.isEmpty())"Choose" else subjects.joinToString(", ",transform=::title),style=MaterialTheme.typography.titleMedium)
                    }
                    Text("›",style=MaterialTheme.typography.headlineSmall)
                }
            }
        }
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
            for((label,dimensions) in listOf("Portrait" to (1536 to 2048),"Square" to (2048 to 2048),"Landscape" to (2048 to 1536))){
                FilterChip(selected=width==dimensions.first.toString()&&height==dimensions.second.toString(),enabled=idle,
                    onClick={width=dimensions.first.toString();height=dimensions.second.toString()},label={Text(label)})
            }
        }
        Text("${width} × ${height} · PNG",style=MaterialTheme.typography.labelLarge)
        TextButton(enabled=idle,onClick={options=!options}){Text(if(options)"Hide settings" else "Settings")}
        if(options){
            val numeric=KeyboardOptions(keyboardType=KeyboardType.Number)
            Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedTextField(width,{width=it},Modifier.weight(1f),singleLine=true,enabled=idle,label={Text("Width")},keyboardOptions=numeric)
                OutlinedTextField(height,{height=it},Modifier.weight(1f),singleLine=true,enabled=idle,label={Text("Height")},keyboardOptions=numeric)
            }
            OutlinedTextField(candidates,{candidates=it},Modifier.fillMaxWidth(),singleLine=true,enabled=idle,label={Text("Candidates per pass")},keyboardOptions=numeric)
            OutlinedTextField(steps,{steps=it},Modifier.fillMaxWidth(),singleLine=true,enabled=idle,label={Text("Integration steps (auto if empty)")},keyboardOptions=numeric)
            if(versions.size>1){
                Text("Theme version",style=MaterialTheme.typography.labelLarge)
                for(version in versions){
                    Row(Modifier.fillMaxWidth().clickable(enabled=idle){versionId=version.id;scoreValues=emptyMap()},verticalAlignment=Alignment.CenterVertically){
                        RadioButton(selected=versionId==version.id,onClick=null,enabled=idle);Text(version.title)
                    }
                }
            }
            for(score in versions.firstOrNull{it.id==versionId}?.scores.orEmpty()){
                OutlinedTextField(scoreValues[score.path].orEmpty(),{scoreValues=scoreValues+(score.path to it)},Modifier.fillMaxWidth(),
                    label={Text(score.label)},placeholder={Text(score.default.toString())},singleLine=true,enabled=idle,
                    keyboardOptions=KeyboardOptions(keyboardType=KeyboardType.Decimal))
            }
            Text("Five internal passes. PNG preserves the complete original.",style=MaterialTheme.typography.bodySmall)
            TextButton(enabled=idle,onClick={seed=UUID.randomUUID().toString();output=null;status="New variation ready"}){Text("New variation")}
        }
        val valid=runCatching{NexusCanvasCapacity.pixels(width.toInt(),height.toInt());NexusArtworkPlan(candidates.toInt(),steps.takeIf{it.isNotBlank()}?.toInt(),versionId,scoreValues.filterValues{it.isNotBlank()}.mapValues{it.value.toDouble()});true}.getOrDefault(false)
        Button(onClick=::run,enabled=idle&&valid&&rows!=null,modifier=Modifier.fillMaxWidth()){Text("Run")}
        if(busy!=null){LinearProgressIndicator(Modifier.fillMaxWidth());TextButton(onClick={busy?.cancel()}){Text("Pause")}}
        if(status.isNotBlank())Text(status,style=MaterialTheme.typography.bodyMedium)
        output?.let{result->
            val uri=NexusIntegratedResults.uri(app,result)
            fun open(){
                if(!NexusFileOpen.openNative(activity,uri,result.mime,result.name+".png",-1L))
                    activity.startActivity(NexusExecutableResultsActivity.focus(activity,NexusResultIndex.media(result)))
            }
            NexusSharedArtworkPreview(uri.toString(),result.name,Modifier.fillMaxWidth().height(280.dp).clickable(enabled=idle,onClick=::open),ContentScale.Fit,true,null)
            OutlinedButton(enabled=idle,onClick=::open){Text("Open artwork")}
        }
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Column(Modifier.weight(1f)){
                Text("Automatic Library training",style=MaterialTheme.typography.titleMedium)
                Text(if(automatic)NexusArtworkLearning.status(app) else "Off",style=MaterialTheme.typography.bodySmall)
            }
            Switch(checked=automatic,enabled=idle,onCheckedChange={on->
                automatic=on
                scope.launch(Dispatchers.IO){NexusArtworkLearning.set(app,on)}
            })
        }
        TextButton(enabled=idle,onClick={activity.startActivity(NexusExecutableLearningActivity.training(activity,"E01",project))}){Text("Learning & evolution")}
    }
    picker?.let{role->
        AlertDialog(onDismissRequest={picker=null},title={Text(profileLabels.getValue(role))},text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                OutlinedTextField(query,{query=it},singleLine=true,label={Text("Search Knowledge")})
                LazyColumn(Modifier.heightIn(max=360.dp)){
                    item{TextButton(onClick={selected=selected.filterValues{it.getString("profile")!=role};picker=null}){Text("None")}}
                    items(rows.orEmpty().filter{it.getString("profile")==role&&title(it).contains(query,true)},key={it.getString("sha256")}){row->
                        val key=if(role=="K01")row.getString("namespace") else role
                        val chosen=selected[key]?.getString("sha256")==row.getString("sha256")
                        ListItem(headlineContent={Text(title(row))},trailingContent={Checkbox(chosen,onCheckedChange=null)},
                            modifier=Modifier.clickable{
                                selected=if(chosen)selected-key else selected+(key to row)
                                if(role!="K01")picker=null
                            })
                    }
                }
                if(rows==null)Text("Finding compatible Knowledge…")
                else if(rows.orEmpty().none{it.getString("profile")==role})Text("No compatible files saved yet.")
            }
        },confirmButton={TextButton(onClick={picker=null}){Text("Done")}},dismissButton={TextButton(onClick={refresh++;picker=null}){Text("Refresh")}})
    }
}
