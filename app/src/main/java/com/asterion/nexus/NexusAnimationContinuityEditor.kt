package com.asterion.nexus

import android.os.CancellationSignal
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*
import org.json.JSONObject

/** Never keep a whole Knowledge document or its opening grant in the
 * editor. Rendering still resolves each chosen digest independently. */
internal data class E04StudyLabel(val sha:String,val namespace:String,val revision:String,
                                  val text:String,val motion:E04MotionChoice?){
    fun timing():JSONObject{
        val m=checkNotNull(motion)
        return JSONObject().put("namespace",namespace).put("clockHz",m.hz)
            .put("motionFrames",m.frames).put("motionCycle",m.periodic).put("motionRegions",m.grid)
    }
    fun matches(query:String)=text.contains(query,true)||sha.contains(query,true)||
        revision.contains(query,true)||namespace.contains(query,true)
    companion object{
        fun read(row:JSONObject):E04StudyLabel{
            val pin=NexusKnowledgeFiles.binding(row)
            NexusPrivateReviewSource.validate(pin)
            return E04StudyLabel(pin.sha,pin.namespace,pin.revision,NexusVisualKnowledge.label(row),
                if(pin.profile=="K06")E04MotionChoice.read(row)else null)
        }
    }
}

@Composable internal fun AnimationContinuityEditor(take:E04Take,enabled:Boolean,edit:(E04Take)->Unit){
    var expanded by rememberSaveable(take.sequence){
        mutableStateOf(take.knowledge.isNotEmpty()||take.reference!=null||take.recall!=0.25)
    }
    val selected=remember(take.knowledge){take.knowledge.toHashSet()}
    OutlinedButton(enabled=enabled,onClick={expanded=!expanded}){
        Text(if(expanded)"Hide continuity" else "Continuity, references and Knowledge · "+selected.size)
    }
    if(!expanded)return
    Text("The opening frame anchors later cuts unless you choose another reference. The last two scene frames guide motion within each shot.")
    Text("Shared appearance · "+(take.reference?.label()?:"Opening frame"))
    AnimationArtPicker(enabled,take.project.takeIf{it.isNotBlank()}){edit(take.copy(reference=it))}
    if(take.reference!=null)TextButton(enabled=enabled,onClick={edit(take.copy(reference=null))}){Text("Use opening frame")}
    Text("Appearance recall  "+(take.recall*100).toInt()+"%",style=MaterialTheme.typography.labelLarge)
    Slider(take.recall.toFloat(),{edit(take.copy(recall=it.toDouble()))},enabled=enabled)

    val app=LocalContext.current.applicationContext
    var reload by remember{mutableIntStateOf(0)}
    val signal=remember(reload){CancellationSignal()}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    var loading by remember(signal){mutableStateOf(true)}
    var unavailable by remember(signal){mutableStateOf(false)}
    var rows by remember(signal){mutableStateOf(emptyList<E04StudyLabel>())}
    LaunchedEffect(signal){
        try{
            val (items,partial)=withContext(Dispatchers.IO){
                var invalid=false
                val labels=NexusVisualKnowledge.list(app,"E04",signal){invalid=true}.mapNotNull{row->
                    signal.throwIfCanceled()
                    try{E04StudyLabel.read(row)}catch(_:Exception){invalid=true;null}
                }
                val groups=labels.groupBy{it.sha}
                val unique=groups.values.mapNotNull{it.singleOrNull()}
                unique.sortedWith(compareBy<E04StudyLabel>{it.text}.thenBy{it.sha}) to
                    (invalid||unique.size!=labels.size)
            }
            rows=items;unavailable=partial
        }catch(e:CancellationException){throw e}
        catch(_:Exception){unavailable=true}
        catch(_:OutOfMemoryError){unavailable=true}
        finally{loading=false}
    }
    if(loading){Text("Checking optional Knowledge…");return}
    if(unavailable)Text("Some Knowledge is unavailable. A cut with no selected Knowledge can still render.")
    val all=remember(rows){rows.mapTo(hashSetOf()){it.sha}}
    val studies=remember(rows){rows.filter{it.motion!=null}.mapTo(hashSetOf()){it.sha}}
    val choices=remember(rows,selected){rows.filter{it.motion!=null&&it.sha in selected}}
    val missing=remember(all,selected){selected-all}
    if(missing.isNotEmpty()){
        Text("Restore "+missing.size+" unavailable selection(s) before rendering, or remove those pins explicitly.")
        if(!unavailable)TextButton(enabled=enabled,onClick={
            val keep=take.knowledge.filter{it in all}
            edit(take.copy(knowledge=keep,shotMotion=take.shotMotion&&keep.any{it in studies},studioMotionTimeline=take.studioMotionTimeline&&keep.any{it in studies}))
        }){Text("Remove unavailable selections")}
    }
    if(studies.size>1)Text("Use Motion studies with matching clocks. Movement on overlapping regions must agree.")
    if(choices.size>1)Text(remember(choices){E04MotionChoice.advice(choices.map{it.timing()})},
        style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.primary)
    if(choices.isNotEmpty()){
        Row(verticalAlignment=Alignment.CenterVertically){
            Checkbox(take.shotMotion,{edit(take.copy(shotMotion=it,studioMotionTimeline=it&&take.studioBrief!=null&&!take.studioRigTimeline))},enabled=enabled&&choices.size==1)
            Text(if(take.studioMotionTimeline)"Use Motion across the full film" else "Use Motion across the full shot")
        }
        Text(if(take.studioMotionTimeline)"Finite actions span the whole film; cycles retain their phase through cuts. Drawing keys stay pinned." else if(take.shotMotion)"Finite actions follow the shot. Exact cycles keep their source clock. Drawing keys stay pinned."
            else "Apply the study separately to each learned window.")
    }
    TextButton(enabled=enabled,onClick={reload++}){Text("Refresh Knowledge · "+selected.size+" selected")}
    if(rows.isEmpty()){
        if(!unavailable)Text("No compatible Knowledge is currently selected in the Library.")
        return
    }
    Text("Optional Knowledge · custom combinations aren't independently qualified.")
    val pageSize=8
    var query by remember{mutableStateOf("")}
    var chosenOnly by remember{mutableStateOf(false)}
    if(rows.size>pageSize){
        OutlinedTextField(query,{query=it},Modifier.fillMaxWidth(),singleLine=true,
            label={Text("Name, profile, revision or digest")})
        FilterChip(chosenOnly,{chosenOnly=!chosenOnly},label={Text("Selected only")})
    }
    val matches=remember(query,chosenOnly,selected,rows){
        val needle=query.trim()
        rows.filter{(!chosenOnly||it.sha in selected)&&it.matches(needle)}
    }
    var page by remember(query,chosenOnly,rows){mutableIntStateOf(0)}
    val last=(matches.size-1).coerceAtLeast(0)/pageSize
    val current=minOf(page,last)
    val start=current*pageSize
    for(index in start until minOf(start+pageSize,matches.size)){
        val item=matches[index]
        Row(verticalAlignment=Alignment.CenterVertically){
            Checkbox(item.sha in selected,{on->
                val next=if(on)take.knowledge+item.sha else take.knowledge-item.sha
                edit(take.copy(knowledge=next,shotMotion=when{
                    item.sha !in studies->take.shotMotion
                    on->true
                    else->take.shotMotion&&next.any{it in studies}
                },studioMotionTimeline=take.studioBrief!=null&&!take.studioRigTimeline&&next.any{it in studies}&&(take.shotMotion||on&&item.sha in studies)))
            },enabled=enabled)
            Column{
                Text(item.text)
                item.motion?.let{Text(it.label(),style=MaterialTheme.typography.bodySmall,
                    color=MaterialTheme.colorScheme.onSurfaceVariant)}
            }
        }
    }
    if(matches.isEmpty())Text("No matching Knowledge.")
    if(last>0)Row(verticalAlignment=Alignment.CenterVertically){
        TextButton(enabled=current>0,onClick={page=current-1}){Text("Previous")}
        Text("${current+1} / ${last+1}")
        TextButton(enabled=current<last,onClick={page=current+1}){Text("Next")}
    }
}
