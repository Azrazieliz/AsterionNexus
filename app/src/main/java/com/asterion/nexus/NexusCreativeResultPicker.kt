package com.asterion.nexus

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*

/** One projection of the actual Library receipt index. The cursor advances
 * even if an indexed row no longer resolves to a supported asset. */
@Composable internal fun CreativeResultPicker(
    profiles:List<String>,mime:String,enabled:Boolean,project:String?=null,
    eligible:(NexusIntegratedResults.Saved)->Boolean={true},personalRelevance:Boolean=false,
    onSelected:(NexusIntegratedResults.Saved)->Unit
){
    val app=LocalContext.current.applicationContext
    var profile by remember(profiles){mutableStateOf(profiles.first())}
    var cursor by remember(profile,project,mime){mutableStateOf<NexusResultIndex.Cursor?>(null)}
    var page by remember(profile,project,mime,cursor){mutableStateOf<NexusResultIndex.Page?>(null)}
    var failed by remember(profile,project,mime,cursor){mutableStateOf(false)}
    var relevance by remember(profile,project,mime,cursor){mutableStateOf<Map<String,Double>>(emptyMap())}
    var attempt by remember{mutableIntStateOf(0)}
    LaunchedEffect(profile,mime,project,cursor,attempt,personalRelevance){
        failed=false;page=null;relevance=emptyMap()
        val filter=NexusResultIndex.Filter(project=project,profile=profile,mediaOnly=true,mime=mime)
        val after=cursor
        try{
            val loaded=withContext(Dispatchers.IO){
                val result=NexusResultIndex.page(app,filter,after,5)
                val preferences=if(personalRelevance)result.items.mapNotNull{it.media}.mapNotNull{item->
                    currentCoroutineContext().ensureActive()
                    // Verified saved-result identity, never filename or guessed
                    // creator metadata. Missing authority leaves ordinary order.
                    localReferencePriority(app,item)?.let{item.sha to it}
                }.toMap()else emptyMap()
                result to preferences
            }
            relevance=loaded.second;page=loaded.first
        }catch(e:CancellationException){throw e}
        catch(_:Exception){failed=true}
    }
    if(profiles.size>1)Row{
        for(id in profiles)FilterChip(selected=profile==id,enabled=enabled,onClick={profile=id},
            label={Text(NexusInitialBaselines.profiles[id]?:id)})
    }
    val current=page
    if(failed)Text("Unable to read saved results.",color=MaterialTheme.colorScheme.error)
    else if(current==null)Text("Checking retained results…")
    if(current!=null){
        if(current.incomplete)Text("Some retained items could not be checked. Refresh to recover them.")
        val compatible=current.items.mapNotNull{it.media}.filter{it.mime==mime&&eligible(it)}
        // Only rank within already eligible local results. Never select one,
        // exclude a disliked reference, or claim that taste establishes fit.
        val rows=if(personalRelevance)compatible.sortedByDescending{relevance[it.sha]?:0.0}else compatible
        if(!current.incomplete&&rows.isEmpty())Text("No matching retained result on this page.")
        for(item in rows)OutlinedButton(modifier=Modifier.fillMaxWidth(),enabled=enabled,onClick={onSelected(item)}){
            Text(item.profile+" · "+item.name.take(40)+" · "+item.sha.take(12))
        }
    }
    Row{
        TextButton(enabled=enabled,onClick={cursor=null;attempt++}){Text(if(cursor==null)"Refresh" else "Latest")}
        current?.next?.let{next->TextButton(enabled=enabled,onClick={cursor=next}){Text("Older")}}
    }
}

/** Local Astra chooser only; the native receiver and explicit project remain
 * independent of personal Knowledge. The Control handoff does not opt in. */
private fun localReferencePriority(c:android.content.Context,item:NexusIntegratedResults.Saved):Double?=try{
    val work=NexusPreferenceEvidence.verifiedLibraryDescriptor(c,item.sha,requireCurrent=true)
    if(work==null||work.identity!="sha:"+item.sha)null else {
        val model=NexusPersonalUnderstanding
        val state=model.authorityState(c)
        val estimate=model.assessExact(c,work,work.domain,state.getString("knowledgeAuthority"),state.getLong("revision"))
        val owner=estimate?.owner?.score
        val current=com.ailm.android.runtime.CorePreferenceEvidence.port?.ownerJudgement(item.sha)
        val prediction=if(owner==null)estimate?.estimate else null
        val calibration=prediction?.let{NexusPreferencePredictionJournal.attenuation(c,work.domain,it,
            NexusPreferencePredictionJournal.revision(c,work.domain),work)}
        val now=model.authorityState(c)
        if(state.getString("knowledgeAuthority")!=now.getString("knowledgeAuthority")||state.getLong("revision")!=now.getLong("revision"))null
        else if(current!=null&&current.score!=owner)current.score?.let{NexusDecisionPreference.referenceOrder(it,null,null)}
        else if(owner==null&&prediction==null)null
        else NexusDecisionPreference.referenceOrder(owner,prediction?.rating,prediction?.confidence?.times(calibration?.factor?:1.0))
    }
}catch(stop:CancellationException){throw stop}catch(stop:InterruptedException){throw stop}catch(_:Exception){null}
