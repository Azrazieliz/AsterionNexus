package com.asterion.nexus

import android.app.Activity
import android.os.CancellationSignal
import android.content.Intent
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

/** Writer's ordinary workspace, distinct from a signed operator task. The
 * model constructs the outline; the owner chooses medium, genre and references. */
@Composable
internal fun NexusWritingStudio(host:Activity,pin:NexusPrivateReviewSource.Binding,project:String,
                                signedTask:()->Unit){
    val app=host.applicationContext;val scope=rememberCoroutineScope()
    var kindWire by rememberSaveable{mutableStateOf(NexusWritingCreative.Kind.NOVEL.wire)}
    val kind=NexusWritingCreative.Kind.read(kindWire)
    var idea by rememberSaveable{mutableStateOf("")}
    var genres by rememberSaveable{mutableStateOf("")}
    var sections by rememberSaveable{mutableStateOf(kind.defaultSections.toString())}
    var selected by remember{mutableStateOf<List<JSONObject>>(emptyList())}
    var choices by remember{mutableStateOf<List<JSONObject>>(emptyList())}
    var picker by remember{mutableStateOf(false)}
    var training by remember{mutableStateOf(false)}
    var notice by remember{mutableStateOf("")}
    var job by remember{mutableStateOf<CancellationSignal?>(null)}
    var restored by remember{mutableStateOf(false)}
    val idle=job==null&&restored
    val read=remember(pin,project){CancellationSignal()}
    DisposableEffect(read){onDispose{read.cancel();job?.cancel()}}
    LaunchedEffect(read){
        try{
            val state=withContext(Dispatchers.IO){
                val rows=NexusVisualKnowledge.list(app,"E07",read).filter{it.optString("profile") in setOf("K01","K02","K03")&&it.optString("project").let{p->p.isBlank()||p==project}}
                val prior=NexusWritingSequence.latest(app,pin,project)?.creative
                rows to prior
            }
            choices=state.first
            state.second?.let{last->kindWire=last.kind.wire;idea=last.idea;genres=last.genres.joinToString(", ");sections=last.sections.toString()
                selected=last.sources.map{source->choices.singleOrNull{it.optString("sha256")==source.sha&&it.optString("namespace")==source.namespace}
                    ?:withContext(Dispatchers.IO){NexusKnowledgeFiles.resolve(app,source.namespace,source.sha)}}
            }
        }catch(e:CancellationException){throw e}catch(e:Exception){notice=e.message?:"Prior Writing draft is unavailable."}
        finally{restored=true}
    }
    fun run(){
        val count=sections.toIntOrNull()?:return
        val request=try{NexusWritingCreative.Request(kind,NexusWritingCreative.genres(genres),idea.trim(),count,selected.map{NexusWritingCreative.Source.read(it)})}
        catch(e:Exception){notice=e.message?:"Check the writing directions.";return}
        val signal=CancellationSignal();job=signal;notice="Preparing Writing…"
        scope.launch{
            try{notice=withContext(Dispatchers.IO){
                val plan=NexusWritingCreativePlanning.prepare(app,pin,project,request,signal){message->scope.launch{if(job===signal)notice=message}}
                NexusWritingSequence.run(app,pin,project,plan,signal){message->scope.launch{if(job===signal)notice=message}}
            }}catch(e:CancellationException){signal.cancel();throw e}
            catch(e:Exception){notice=if(signal.isCanceled)"Paused. Resume to reuse the exact plan and completed sections." else e.message?:"Writing could not finish."}
            catch(e:LinkageError){notice="The matching native Writing runtime is required."}
            finally{if(job===signal)job=null}
        }
    }
    if(training)NexusExecutableTrainingChoice(host,"E07",project=project){training=false}
    Surface(Modifier.fillMaxSize()){
        Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(rememberScrollState()).padding(18.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
            TextButton(onClick={host.finish()}){Text("‹  Workspace")}
            Text("Writing",style=MaterialTheme.typography.headlineSmall)
            Text("What are you creating?",style=MaterialTheme.typography.titleMedium)
            for(item in NexusWritingCreative.Kind.entries)FilterChip(selected=kind==item,enabled=idle,onClick={kindWire=item.wire;sections=item.defaultSections.toString()},label={Text(item.title)})
            Text("Genres",style=MaterialTheme.typography.titleMedium)
            OutlinedTextField(genres,{genres=it},enabled=idle,label={Text("Genres (optional, separate with commas)")},modifier=Modifier.fillMaxWidth())
            // Suggested choices are conveniences, not a closed taxonomy.
            for(row in NexusWritingCreative.suggestedGenres.chunked(3))Row(horizontalArrangement=Arrangement.spacedBy(5.dp)){
                for(genre in row){val active=NexusWritingCreative.genres(genres).any{it.equals(genre,true)}
                    FilterChip(selected=active,enabled=idle,onClick={val values=NexusWritingCreative.genres(genres);genres=(if(active)values.filterNot{it.equals(genre,true)}else values+genre).joinToString(", ")},label={Text(genre)})}
            }
            OutlinedTextField(idea,{idea=it},enabled=idle,label={Text("Story, song or scene idea (optional with Knowledge)")},minLines=3,modifier=Modifier.fillMaxWidth())
            OutlinedButton(enabled=idle,onClick={picker=!picker}){Text(if(picker)"Done selecting Knowledge" else "Choose Knowledge (${selected.size})")}
            if(picker)for(row in choices){val active=selected.any{it.optString("namespace")==row.optString("namespace")}
                FilterChip(selected=active,enabled=idle,onClick={selected=if(active)selected.filterNot{it.optString("namespace")==row.optString("namespace")}else selected+row},label={Text(row.optString("title",row.getString("profile")))})}
            for(row in selected)Text(row.optString("title",row.getString("profile")),style=MaterialTheme.typography.bodySmall)
            OutlinedTextField(sections,{sections=it},enabled=idle,label={Text("Writing sections")},singleLine=true,modifier=Modifier.fillMaxWidth(),
                supportingText={Text("The native writer plans and writes these in order. Sections are not a fixed chapter length.")})
            if(notice.isNotEmpty())Text(notice)
            if(job!=null){LinearProgressIndicator(Modifier.fillMaxWidth());TextButton(onClick={job?.cancel()}){Text("Pause and keep progress")}}
            else Button(enabled=idle&&(idea.isNotBlank()||selected.isNotEmpty())&&(sections.toIntOrNull()?:0)>0,onClick={run()},modifier=Modifier.fillMaxWidth()){Text("Create / resume writing")}
            TextButton(enabled=idle,onClick={host.startActivity(NexusExecutableResultsActivity.intent(host,"E07",project))}){Text("Manuscripts and revision editor")}
            TextButton(enabled=idle,onClick={training=true}){Text("Train from Library")}
            TextButton(enabled=idle,onClick=signedTask){Text("Run a saved approved Writing task")}
        }
    }
}
