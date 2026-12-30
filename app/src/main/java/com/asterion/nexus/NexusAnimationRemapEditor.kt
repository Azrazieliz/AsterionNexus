package com.asterion.nexus

import android.os.CancellationSignal
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject

/** Imported tracks stay visible in the same joint editor. Ordinals and
 * parent offsets, not anatomical labels, are the correspondence authority. */
@Composable private fun PivotPick(
    title:String,tree:E04PivotTree,rig:E04Rig,pivot:Int?,plane:Int,enabled:Boolean,select:(Int?)->Unit,
){
    val keyed=remember(rig){rig.keys.groupingBy{it.joint}.eachCount()}
    val tint=MaterialTheme.colorScheme.primary
    val faint=MaterialTheme.colorScheme.onSurface.copy(alpha=.34f)
    val axes=when(plane){1->2 to 1;2->0 to 2;else->0 to 1}
    Text(title,style=MaterialTheme.typography.labelLarge)
    Text(rig.palette.take(12)+" · "+tree.count,style=MaterialTheme.typography.bodySmall)
    Canvas(Modifier.fillMaxWidth().height(110.dp)){
        fun at(index:Int):Offset{
            val scale=if(tree.diagonal>0.0)size.minDimension*0.85/tree.diagonal else 0.0
            return Offset(
                (size.width/2+(tree.point(index,axes.first)-tree.point(0,axes.first))*scale).toFloat(),
                (size.height/2-(tree.point(index,axes.second)-tree.point(0,axes.second))*scale).toFloat())
        }
        // The diagram is only an overview; the exact selected pair and
        // its parent are always projected, even on very large palettes.
        val stride=maxOf(1,(tree.count+1023)/1024)
        for(i in 1 until tree.count step stride)drawLine(faint,at(tree.parents[i]),at(i),1.dp.toPx())
        if(pivot!=null){
            val parent=tree.parents[pivot]
            if(parent>=0){
                drawLine(tint,at(parent),at(pivot),2.dp.toPx())
                drawCircle(tint,2.dp.toPx(),at(parent))
            }
            drawCircle(tint,4.dp.toPx(),at(pivot))
        }
    }
    if(tree.count>1024)Text("Sampled overview",style=MaterialTheme.typography.bodySmall)
    var field by remember(tree){mutableStateOf("0")}
    fun choose(value:Int){field=value.toString();select(value)}
    OutlinedTextField(field,{s->
        field=s.filter{it in '0'..'9'}.take(5)
        select(field.toIntOrNull()?.takeIf{it in 0 until tree.count})
    },singleLine=true,enabled=enabled,isError=pivot==null,label={Text("Pivot · 0–"+(tree.count-1))})
    if(pivot==null)return
    val parent=tree.parents[pivot]
    Text((if(parent<0)"Root" else "Parent "+parent)+" · "+(keyed[pivot]?:0)+" keys",
        style=MaterialTheme.typography.bodySmall)
    Text("XYZ offset · "+(0..2).joinToString(" "){String.format("%.3g",tree.local(pivot,it))},
        style=MaterialTheme.typography.bodySmall)
    Row(Modifier.horizontalScroll(rememberScrollState())){
        TextButton(enabled=enabled&&pivot>0,onClick={choose(pivot-1)}){Text("‹")}
        TextButton(enabled=enabled&&pivot<tree.count-1,onClick={choose(pivot+1)}){Text("›")}
        if(parent>=0)TextButton(enabled=enabled,onClick={choose(parent)}){Text("Parent")}
        val next=keyed.keys.firstOrNull{it>pivot}?:keyed.keys.firstOrNull()
        if(next!=null)TextButton(enabled=enabled&&next!=pivot,onClick={choose(next)}){Text("Keyed ›")}
    }
}

private fun E04Basis.label()=when(this){
    E04Basis.SAME->"Same · +X +Y +Z"
    E04Basis.HALF_X->"Turn about X · +X −Y −Z"
    E04Basis.HALF_Y->"Turn about Y · −X +Y −Z"
    E04Basis.HALF_Z->"Turn about Z · −X −Y +Z"
}

@Composable private fun PairPivots(
    pair:NexusAnimationRemap.Pairing,frames:Int,enabled:Boolean,apply:(E04PivotMap)->Unit
){
    var a by remember{mutableStateOf<Int?>(0)}
    var b by remember{mutableStateOf<Int?>(0)}
    var plane by remember{mutableIntStateOf(0)}
    var pairs by remember{mutableStateOf<Map<Int,Int>>(emptyMap())}
    var basis by remember{mutableStateOf<E04Basis?>(null)}
    Text("Pair roots and then matching branches. Use the rest positions to compare. Equal numbers do not mean equal body parts.")
    Row(Modifier.horizontalScroll(rememberScrollState())){
        for((i,label) in listOf("Front · XY","Side · ZY","Top · XZ").withIndex())
            FilterChip(selected=plane==i,enabled=enabled,onClick={plane=i},label={Text(label)})
    }
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
        Column(Modifier.weight(1f)){PivotPick("From",pair.from,pair.source,a,plane,enabled){a=it}}
        Column(Modifier.weight(1f)){PivotPick("To",pair.to,pair.target,b,plane,enabled){b=it}}
    }
    val left=a
    val right=b
    val occupied=remember(pair.target){pair.target.keys.mapTo(mutableSetOf()){it.joint}}
    if(left!=null&&right!=null){
        val parent=pair.from.parents[left]
        val other=pair.to.parents[right]
        val why=when{
            left in pairs->"Source "+left+" is paired with "+pairs[left]+"."
            right in pairs.values->"Target "+right+" is already paired."
            right in occupied->"Target "+right+" has keys. Use a free pivot or edit the rig first."
            (parent<0)!=(other<0)->"The root can only map to another root."
            parent>=0&&pairs[parent]!=other->"The parents must correspond first: "+parent+" → "+other+"."
            else->null
        }
        if(why==null)OutlinedButton(enabled=enabled,onClick={pairs=pairs+(left to right)}){
            Text("Pair "+left+" → "+right)
        }else Text(why)
    }
    if(pairs.isNotEmpty()){
        val sorted=remember(pairs){pairs.toList()}
        androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max=164.dp)){
            items(sorted.size){i->
                val (source,target)=sorted[i]
                Text("Pivot "+source+" → "+target)
            }
        }
        TextButton(enabled=enabled,onClick={pairs=pairs-sorted.last().first}){Text("Undo last pair")}
    }
    Text("Choose one reference frame. A half turn changes two axis signs for every mapped pivot; it does not exchange axes or mirror a body.")
    for(axis in E04Basis.values())FilterChip(selected=basis==axis,enabled=enabled,onClick={basis=axis},label={Text(axis.label())})
    val current=basis?:return
    val decision=remember(pair,pairs,current,frames){
        runCatching{
            val map=E04PivotMap(pairs,current)
            val updated=map.apply(pair.from,pair.to,pair.source,pair.target,frames)
            map to (updated.keys.size-pair.target.keys.size)
        }
    }
    decision.exceptionOrNull()?.let{Text(it.message?:"Review the pivot pairs.",color=MaterialTheme.colorScheme.error)}
    decision.getOrNull()?.let{(map,count)->
        Text("Copies "+count+" of "+pair.source.keys.size+" keys with "+
            (if(pair.source.smooth)"eased" else "linear")+" interpolation. Unpaired target keys stay in place.")
        Button(enabled=enabled,onClick={apply(map)}){Text("Apply "+pairs.size+" pairs to this shot")}
    }
}

@Composable private fun AppliedMap(body:JSONObject,rig:E04Rig,frames:Int,fps:Int){
    val map=body.getJSONObject("mapping")
    val pairs=map.getJSONArray("pairs")
    val unchanged=remember(body,rig,frames,fps){
        body.get("applied")==NexusCorpusProtocol.digest(rig.json())&&body.get("frames")==frames&&body.get("fps")==fps
    }
    Text(if(unchanged)"Original transferred curves and clock" else "The rig or timing changed after transfer. The pairing below records the original edit.")
    Text("From take "+body.getString("plan").take(12)+" · shot "+body.getString("shot").take(8))
    Text("Model "+body.getJSONObject("source").getString("sha256").take(12)+" → "+
        body.getJSONObject("target").getString("sha256").take(12))
    Text(E04Basis.valueOf(map.getString("basis")).label())
    androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max=164.dp)){
        items(pairs.length()){i->
            val row=pairs.getJSONArray(i)
            Text("Pivot "+row.getInt(0)+" → "+row.getInt(1))
        }
    }
}

@Composable internal fun AnimationRemapEditor(
    project:String,mesh:E04Surface,frames:Int,fps:Int,enabled:Boolean,change:(E04Surface)->Unit
){
    if(project.isBlank()||mesh.skin==null||frames<2)return
    var open by remember{mutableStateOf(false)}
    TextButton(enabled=enabled,onClick={open=!open}){
        Text(when{
            open->"Close motion transfer"
            mesh.motionMap!=null->"Review transferred motion"
            else->"Transfer keys from a different project rig"
        })
    }
    if(!open)return
    val app=LocalContext.current.applicationContext
    val service=NexusAnimationRemap
    Text("Local joint angles only. Keep this model’s shape, proportions, weights, placement and camera. No automatic anatomy, contact or balance correction. Review the result in a draft. This transfer stays private and cannot be returned to Control.")
    if(mesh.motionMap!=null){
        var receipt by remember{mutableStateOf<JSONObject?>(null)}
        var failure by remember{mutableStateOf(false)}
        val signal=remember{CancellationSignal()}
        DisposableEffect(signal){onDispose{signal.cancel()}}
        LaunchedEffect(signal){
            try{receipt=withContext(Dispatchers.IO){service.review(app,project,mesh,signal)}}
            catch(e:CancellationException){throw e}
            catch(_:Exception){failure=true}
        }
        if(failure)Text("Restore this project model and its signed transfer receipt.",color=MaterialTheme.colorScheme.error)
        else receipt?.let{AppliedMap(it,mesh.skin,frames,fps)}?:Text("Checking this model’s mapping…")
        return
    }
    val scope=rememberCoroutineScope()
    var source by remember{mutableStateOf<NexusIntegratedResults.Saved?>(null)}
    var choices by remember{mutableStateOf(emptyList<NexusAnimationRemap.Choice>())}
    var selected by remember{mutableStateOf<NexusAnimationRemap.Choice?>(null)}
    var match by remember{mutableStateOf<NexusAnimationRemap.Pairing?>(null)}
    var job by remember{mutableStateOf<CancellationSignal?>(null)}
    var status by remember{mutableStateOf("")}
    DisposableEffect(Unit){onDispose{job?.cancel()}}
    fun <T> run(step:String,load:(CancellationSignal)->T,deliver:(T)->Unit){
        val signal=CancellationSignal()
        status=step;job=signal
        scope.launch{
            try{
                val value=withContext(Dispatchers.IO){load(signal)}
                if(job===signal&&!signal.isCanceled){status="";deliver(value)}
            }catch(e:CancellationException){throw e}
            catch(e:Exception){status=if(signal.isCanceled)"Stopped." else e.message?:"Restore the same project’s rigs and completed cut."}
            finally{if(job===signal)job=null}
        }
    }
    val idle=enabled&&job==null
    val item=source
    if(item==null){
        Text("Choose a finished local take from this project. It must contain an unrepaired shot with original joint keys, "+frames+" frames and "+fps+" fps.")
        CreativeResultPicker(listOf("E04"),"image/apng",idle,project,personalRelevance=true){saved->
            run("Reading the saved cut list…",{service.choices(app,project,saved,frames,fps)}){cuts->
                if(cuts.isEmpty())status="No original joint tracks at this shot length. Choose another take."
                else{source=saved;choices=cuts}
            }
        }
    }else{
        Text("Source · "+item.name.take(40)+" · "+item.sha.take(12))
        TextButton(enabled=idle,onClick={source=null;choices=emptyList();selected=null;match=null;status=""}){Text("Change take")}
        val chosen=selected
        if(chosen==null)androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max=220.dp)){
            items(choices.size){i->
                val cut=choices[i]
                TextButton(enabled=idle,onClick={
                    run("Checking the picture and both exact model files…",
                        {service.inspect(app,project,item,cut.id,mesh,frames,fps,it)}){pair->match=pair;selected=cut}
                }){Text("Shot "+cut.number+" · "+cut.keys+" keys · "+cut.model.take(10))}
            }
        }else{
            TextButton(enabled=idle,onClick={selected=null;match=null;status=""}){Text("Shot "+chosen.number+" · Change")}
            val pair=checkNotNull(match)
            PairPivots(pair,frames,idle){map->
                run("Verifying the transfer before applying…",
                    {service.transfer(app,project,item,chosen.id,mesh,frames,fps,pair.origin,map,it)},change)
            }
        }
    }
    if(status.isNotBlank())Text(status)
    if(job!=null)TextButton(onClick={job?.cancel()}){Text("Stop")}
}
