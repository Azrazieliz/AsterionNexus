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
    var recoveryProblem by remember{mutableStateOf("")}
    val version by NexusEpisodeProposals.version.collectAsState()
    val pending by produceState<NexusEpisodeProposals.Accepted?>(null,app,refresh,reload,version){
        value=runInterruptible(Dispatchers.IO){runCatching{NexusEpisodeProposals.unresolved(app)}.getOrNull()}
    }
    val job by produceState<androidx.work.WorkInfo?>(null,pending?.job){
        value=null
        pending?.let{approved->
            try{androidx.work.WorkManager.getInstance(app).getWorkInfoByIdFlow(approved.job).collect{value=it}}
            catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){recoveryProblem=e.message?:"Saved assembly status unavailable"}
        }
    }
    data class Saved(val item:NexusRegistry.Item,val status:String)
    val saved by produceState<Saved?>(null,pending?.job,job?.state,refresh,reload){
        value=null
        val approved=pending?:return@produceState
        val work=job?.takeIf{it.id==approved.job&&it.state==androidx.work.WorkInfo.State.SUCCEEDED}
            ?:return@produceState
        recoveryProblem=""
        try{
            while(true){
                val result=runInterruptible(Dispatchers.IO){
                    val item=NexusEpisodeOutput.resolve(NexusRegistry(app),work)
                    val status=NexusEpisodePublication.status(app,item)
                    if(NexusEpisodePublication.verified(app,item)){
                        NexusEpisodeProposals.resolved(app,approved);null
                    }else Saved(item,status)
                }
                value=result
                if(result==null)break
                kotlinx.coroutines.delay(5000L)
            }
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){recoveryProblem=e.message?:"The exact saved assembly could not be resolved"}
    }
    val proposal by produceState<NexusEpisodeProposals.Proposal?>(null,app,refresh,reload,version){
        value=runInterruptible(Dispatchers.IO){
            runCatching{NexusEpisodeProposals.list(app).firstOrNull()}.getOrNull()
        }
    }
    val decision=pending
    if(decision!=null){
        val work=job?.takeIf{it.id==decision.job}
        val item=saved
        Card(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=4.dp)){
            Column(Modifier.padding(12.dp)){
                Text(decision.title,style=MaterialTheme.typography.titleMedium)
                val finished=work?.state==androidx.work.WorkInfo.State.SUCCEEDED
                Text(when{
                    item!=null->item.status
                    finished->"Checking the exact saved assembly"
                    work==null->"Approved assembly is waiting for admission"
                    work.state==androidx.work.WorkInfo.State.RUNNING->"Assembling episodes"
                    work.state==androidx.work.WorkInfo.State.FAILED->work.outputData.getString("problem")?:"Assembly needs another attempt"
                    work.state==androidx.work.WorkInfo.State.CANCELLED->"Assembly stopped"
                    else->"Assembly queued"
                },style=MaterialTheme.typography.bodyMedium)
                val activity=context as? android.app.Activity
                if(item!=null&&activity!=null){
                    Row{
                        TextButton(onClick={
                            NexusFileOpen.open(activity,NexusLibraryProvider.uriForItem(app,item.item),item.item.mime,item.item.displayName)
                        }){Text("Open")}
                        TextButton(onClick={NexusEpisodePublication.offer(activity,item.item)}){Text("Retry upload")}
                    }
                }else if(!finished&&(work==null||work.state==androidx.work.WorkInfo.State.FAILED||
                    work.state==androidx.work.WorkInfo.State.CANCELLED)){
                    val review=work?.outputData?.getString("review_order")
                    Row{
                        Button(enabled=enabled&&!submitting,onClick={
                            submitting=true;problem=""
                            coroutine.launch{
                                try{
                                    if(review!=null&&activity!=null){
                                        val order=runInterruptible(Dispatchers.IO){NexusAssemblyRequests.read(app,review)}
                                        NexusVideoEditActivity.openSelection(activity,order.ids,order.title,order.locations,automatic=true)
                                    }else runInterruptible(Dispatchers.IO){NexusEpisodeProposals.retry(app,decision,work!=null)}
                                    reload++
                                }catch(e:kotlinx.coroutines.CancellationException){throw e}
                                catch(e:Exception){problem=e.message?:"Approved assembly could not resume"}
                                finally{submitting=false}
                            }
                        }){Text(if(review!=null)"Review order" else "Resume assembly")}
                        TextButton(enabled=!submitting,onClick={
                            coroutine.launch{runInterruptible(Dispatchers.IO){NexusEpisodeProposals.resolved(app,decision)}}
                        }){Text("Dismiss")}
                    }
                }
                if(recoveryProblem.isNotBlank()){
                    Text(recoveryProblem,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
                    TextButton(onClick={recoveryProblem="";reload++}){Text("Check saved output")}
                }
                if(problem.isNotBlank())Text(problem,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
            }
        }
    }
    val current=proposal?:return
    Card(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=4.dp)){
        Column(Modifier.padding(12.dp)){
            Text(current.title,style=MaterialTheme.typography.titleMedium)
            Text(if(current.extending)"Extend to ${current.episodeCount} episodes in number order"
                else "Assemble ${current.episodeCount} episodes in number order",style=MaterialTheme.typography.bodyMedium)
            Text(current.parent,style=MaterialTheme.typography.bodySmall)
            if(current.replacement!=null)Text("Keep the common filename. The previous verified edition is preserved as a recovery copy; the new edition is verified before replacement.",
                style=MaterialTheme.typography.bodySmall)
            if(problem.isNotBlank())Text(problem,color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
            Row{
                Button(enabled=enabled&&!submitting&&(pending==null||job?.state?.isFinished==true),onClick={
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
