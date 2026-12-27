package com.asterion.nexus

import android.app.Activity
import android.content.Intent
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

/** A human-facing proposal. It cannot apply a canonical edit. */
@Composable
internal fun NexusCreatorTaxonomyDraftDialog(activity:Activity,close:()->Unit){
    var families by remember{mutableStateOf<List<NexusCreatorTaxonomyDraft.Family>>(emptyList())}
    var selected by remember{mutableStateOf<NexusCreatorTaxonomyDraft.Family?>(null)}
    var menu by remember{mutableStateOf(false)}
    var brief by remember{mutableStateOf("")}
    var running by remember{mutableStateOf<CancellationSignal?>(null)}
    var draft by remember{mutableStateOf<NexusCreatorTaxonomyDraft.Draft?>(null)}
    var status by remember{mutableStateOf("")}
    val scope=rememberCoroutineScope()
    val active by rememberUpdatedState(running)
    DisposableEffect(Unit){onDispose{active?.cancel()}}
    fun work(action:suspend(CancellationSignal)->Unit){
        if(running!=null)return
        val signal=CancellationSignal();running=signal;status=""
        scope.launch{
            try{action(signal)}
            catch(stop:CancellationException){signal.cancel();throw stop}
            catch(_:OperationCanceledException){status="Stopped. The index was not changed."}
            catch(e:Exception){status=e.message.orEmpty().ifBlank{"Creator could not prepare a draft. The index was not changed."}}
            finally{if(running===signal)running=null}
        }
    }
    LaunchedEffect(Unit){work{signal->families=withContext(Dispatchers.IO){NexusCreatorTaxonomyDraft.families(activity.applicationContext,signal)}}}
    fun openEditor(value:NexusCreatorTaxonomyDraft.Suggestion,family:NexusCreatorTaxonomyDraft.Family){
        // Explicit owner selection only fills the independent editor. Its
        // existing Add tag action and writer grant remain entirely separate.
        close()
        activity.startActivity(Intent(activity,NexusNativeMigrationActivity::class.java).apply{
            putExtra("creatorDraftFamily",family.code);putExtra("creatorDraftNamespace",family.pin.namespace)
            putExtra("creatorDraftRevision",family.pin.revision);putExtra("creatorDraftSha256",family.pin.sha)
            putExtra("creatorDraftName",value.name);putExtra("creatorDraftDefinition",value.definition)
            putStringArrayListExtra("creatorDraftAliases",ArrayList(value.aliases))
            putStringArrayListExtra("creatorDraftBroader",ArrayList(value.broader))
        })
    }
    AlertDialog(onDismissRequest={if(running==null)close()},title={Text("Draft an Identification tag")},
        text={
            Column(Modifier.fillMaxWidth().heightIn(max=480.dp).verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(10.dp)){
                Box{
                    OutlinedButton(enabled=running==null&&families.isNotEmpty(),onClick={menu=true}){Text(selected?.label?:"Choose tag family")}
                    DropdownMenu(expanded=menu,onDismissRequest={menu=false}){
                        families.forEach{family->DropdownMenuItem(text={Text(family.label)},onClick={selected=family;draft=null;menu=false})}
                    }
                }
                OutlinedTextField(brief,{brief=it;draft=null},label={Text("What should the new tag describe?")},enabled=running==null,modifier=Modifier.fillMaxWidth())
                Button(enabled=running==null&&selected!=null&&brief.isNotBlank(),onClick={
                    val family=selected?:return@Button;val original=brief
                    draft=null
                    work{signal->draft=withContext(Dispatchers.IO){NexusCreatorTaxonomyDraft.create(activity.applicationContext,family,original,signal)}}
                }){Text("Draft")}
                if(running!=null){LinearProgressIndicator(Modifier.fillMaxWidth());TextButton(onClick={running?.cancel()}){Text("Stop")}}
                if(status.isNotBlank())Text(status)
                draft?.let{result->
                    if(!result.complete)Text("The learned search is incomplete. The index was not changed.")
                    if(result.suggestions.isEmpty())Text("Creator returned no readable term proposal.")
                    for(suggestion in result.suggestions){
                        HorizontalDivider()
                        Text(suggestion.name,style=MaterialTheme.typography.titleMedium)
                        if(suggestion.definition.isNotBlank())Text(suggestion.definition)
                        if(suggestion.aliases.isNotEmpty())Text("Aliases: "+suggestion.aliases.joinToString(", "))
                        if(suggestion.broader.isNotEmpty())Text("Broader: "+suggestion.broader.joinToString(", "))
                        if(!suggestion.familyMatches||!suggestion.scopeMatches)Text("Creator's proposed family or recognition scope differs from the selected family. Review it before using.")
                        if(!suggestion.readable)Text("Some proposed relationships could not be read.")
                        if(suggestion.existing.isNotEmpty())Text("Existing matching tags: "+suggestion.existing.joinToString(", "))
                        if(suggestion.unresolvedBroader.isNotEmpty())Text("Broader tags not uniquely resolved: "+suggestion.unresolvedBroader.joinToString(", "))
                        TextButton(enabled=running==null,onClick={openEditor(suggestion,result.family)}){Text("Review in Identification editor")}
                    }
                }
            }
        },confirmButton={TextButton(onClick={if(running!=null)running?.cancel()else close()}){Text(if(running!=null)"Stop" else "Close")}})
}
