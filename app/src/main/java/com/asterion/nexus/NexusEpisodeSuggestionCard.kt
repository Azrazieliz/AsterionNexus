package com.asterion.nexus

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible

/** Ordinary Suggestions and Episode assembly share one persisted proposal,
 * with a single approve/refuse decision rather than a second editing screen. */
@Composable
internal fun NexusEpisodeSuggestionCard(context:android.content.Context,refresh:Int=0,enabled:Boolean=true,
                                       accepted:()->Unit={}){
    val app=context.applicationContext
    val coroutine=rememberCoroutineScope()
    var reload by remember{mutableIntStateOf(0)}
    var submitting by remember{mutableStateOf(false)}
    var problem by remember{mutableStateOf("")}
    val version by NexusEpisodeProposals.version.collectAsState()
    val proposal by produceState<NexusEpisodeProposals.Proposal?>(null,app,refresh,reload,version){
        value=runInterruptible(Dispatchers.IO){
            runCatching{NexusEpisodeProposals.list(app).firstOrNull()}.getOrNull()
        }
    }
    val current=proposal?:return
    Card(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=4.dp)){
        Column(Modifier.padding(12.dp)){
            Text(current.title,style=MaterialTheme.typography.titleMedium)
            Text(if(current.extending)"Extend to ${current.episodeCount} episodes in number order"
                else "Assemble ${current.episodeCount} episodes in number order",style=MaterialTheme.typography.bodyMedium)
            Text(current.parent,style=MaterialTheme.typography.bodySmall)
            if(problem.isNotBlank())Text(problem,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
            Row{
                Button(enabled=enabled&&!submitting,onClick={
                    submitting=true;problem=""
                    coroutine.launch{
                        try{
                            runInterruptible(Dispatchers.IO){NexusEpisodeProposals.approve(app,current)}
                            reload++;accepted()
                        }catch(e:kotlinx.coroutines.CancellationException){throw e}
                        catch(e:Exception){problem=e.message?:"Assembly could not be queued"}
                        finally{submitting=false}
                    }
                }){Text("Approve")}
                TextButton(enabled=!submitting,onClick={
                    submitting=true;problem=""
                    coroutine.launch{
                        try{runInterruptible(Dispatchers.IO){NexusEpisodeProposals.refuse(app,current)};reload++}
                        catch(e:kotlinx.coroutines.CancellationException){throw e}
                        catch(e:Exception){problem=e.message?:"Decision could not be saved"}
                        finally{submitting=false}
                    }
                }){Text("Refuse")}
            }
        }
    }
}
