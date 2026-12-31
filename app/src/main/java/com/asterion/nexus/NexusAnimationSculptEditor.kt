package com.asterion.nexus

import android.os.CancellationSignal
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlin.math.min
import kotlin.math.roundToInt

@Composable private fun E04ShapeResponseEditor(
    take:E04Take,selected:Int,enabled:Boolean,target:E04Sculpt,change:(E04Sculpt)->Unit
){
    val link=target.response
    var open by remember(take.shots[selected].id){mutableStateOf(link!=null)}
    TextButton(enabled=enabled,onClick={open=!open}){Text(when{
        open->"Hide shape sound"
        link==null->"Drive shape from a cue"
        else->"Cue response · "+link.amount+"%"
    })}
    if(!open)return
    val first=take.shots.take(selected).sumOf{it.frames.toLong()}
    val frames=take.shots[selected].frames
    val total=take.shots.sumOf{it.frames.toLong()}
    val rate=take.mixRate
    val available=remember(take.cues,first,frames,total,take.fps){
        if(total !in 1..Int.MAX_VALUE.toLong()||first<0||frames<1||take.fps !in 1..65535)emptyList()
        else take.cues.filter{cue->
            runCatching{E04Pulse(cue.id,"shape",100).overlap(cue.place(total.toInt(),take.fps,rate),
                first.toInt(),frames,take.fps,rate)}.getOrDefault(false)
        }
    }
    Text("A louder cue moves toward the keyed shape. A quiet cue returns toward rest. The study shows the keyed limit; play a draft to see the actual response. This tracks loudness after gain and fades, not phonemes or expression.")
    if(available.isEmpty())Text("Place a valid Music or Voice cue across this shot first.")
    LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
        items(available,key={it.id}){cue->
            FilterChip(selected=link?.cue==cue.id,onClick={
                change(target.copy(speech=null,response=link?.copy(cue=cue.id)?:E04Pulse(cue.id,"shape",100)))
            },enabled=enabled,label={Text(cue.role+" · frame "+cue.frame+" · "+cue.sound.sha.take(7))})
        }
    }
    if(link==null)return
    if(available.none{it.id==link.cue})Text("Move or unlink the cue. It no longer overlaps this shot.",color=MaterialTheme.colorScheme.error)
    Text("Quiet return to rest · "+link.amount+"%")
    Slider(link.amount.toFloat(),{change(target.copy(response=link.copy(amount=it.roundToInt())))},
        valueRange=1f..100f,enabled=enabled)
    Text("Full shape at "+link.reference+"‰ RMS")
    Slider(link.reference.toFloat(),{change(target.copy(response=link.copy(reference=it.roundToInt())))},
        valueRange=1f..1000f,enabled=enabled)
    TextButton(enabled=enabled,onClick={change(target.copy(response=null))}){Text("Unlink and keep keyed weights")}
}

/** No engine scene or inferred facial labels. A tap selects a real
 * rest point. The ring is a guide to a spherical, not a screen mask. */
@Composable internal fun E04SculptEditor(
    mesh:E04Surface,take:E04Take,selected:Int,rig:E04Rig,frame:Int,frames:Int,enabled:Boolean,
    track:(Int?)->Unit,change:(E04Rig)->Unit
){
    val target=rig.morph
    val project=take.project
    var open by remember(mesh.id){mutableStateOf(false)}
    TextButton(enabled=enabled,onClick={open=!open}){
        Text(when{
            open->"Hide vertex tools"
            mesh.followVertex!=null->"Camera follows vertex "+mesh.followVertex+" · Edit"
            target!=null->"Blend shape · "+target.keys.size+" keys · Track"
            else->"Track a vertex or sculpt a shape"
        })
    }
    if(!open)return
    if(mesh.followVertex!=null)TextButton(enabled=enabled,onClick={track(null)}){Text("Stop camera tracking")}
    Text("Pick a rest point to follow its movement or sculpt a soft shape. The camera follows its position after posing and planting, even if it is hidden. Use zero lead in Camera to center it.")
    val app=LocalContext.current.applicationContext
    var study by remember(mesh.sha,project){mutableStateOf<E04Landmarks?>(null)}
    var status by remember(mesh.sha,project){mutableStateOf("Checking the retained rest mesh…")}
    val signal=remember(mesh.sha,project){CancellationSignal()}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    LaunchedEffect(signal){
        try{study=withContext(Dispatchers.IO){E04Sculpt.study(app,mesh,project,signal)}}
        catch(e:CancellationException){throw e}
        catch(_:Exception){status="Restore the original scene and its project receipt to place a new shape."}
    }
    if(rig.additionalMorphs.isNotEmpty()){
        for(shape in rig.additionalMorphs){
            Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
                Text(shape.speech?.speaker?.let{"Mouth · "+it+" · "+shape.vertex}?:"Shape · "+shape.vertex,Modifier.weight(1f))
                TextButton(enabled=enabled&&(target?.response==null),onClick={
                    change(rig.copy(morph=shape,additionalMorphs=rig.additionalMorphs.filterNot{it.vertex==shape.vertex}+listOfNotNull(target)))
                }){Text("Edit")}
                TextButton(enabled=enabled,onClick={change(rig.copy(additionalMorphs=rig.additionalMorphs.filterNot{it.vertex==shape.vertex}))}){Text("Remove")}
            }
        }
    }
    if(target!=null){
        if(target.response==null)TextButton(enabled=enabled,onClick={
            change(rig.copy(morph=null,additionalMorphs=rig.additionalMorphs+target))
        }){Text("Retain shape and edit another")}
        // A selected actor owns its own editing state and cancellable
        // pronunciation study. Switching actors must not retain old sliders.
        key(target.vertex){
            E04ShapeResponseEditor(take,selected,enabled,target){change(rig.copy(morph=it))}
            E04SpeechShapeEditor(mesh,take,selected,enabled,target){change(rig.copy(morph=it))}
        }
        TextButton(enabled=enabled,onClick={change(rig.copy(morph=null))}){Text("Remove shape and its keys")}
    }
    val points=study
    if(points==null){Text(status);return}
    var plane by remember(mesh.id){mutableIntStateOf(0)}
    val initial=target?.vertex?:mesh.followVertex?:0
    var typed by remember(mesh.id,target?.vertex){mutableStateOf(initial.toString())}
    var index by remember(mesh.id,target?.vertex){mutableIntStateOf(initial)}
    var point by remember(points,index){mutableStateOf(points.shown.firstOrNull{it.index==index})}
    LaunchedEffect(points,index){
        if(point==null&&index in 0 until points.count)try{
            point=withContext(Dispatchers.IO){E04Sculpt.exact(points,index)}
        }catch(e:CancellationException){throw e}
        catch(_:Exception){status="The rest vertex is unavailable."}
    }
    val u=if(plane==1)2 else 0
    val v=if(plane==2)2 else 1
    fun position(p:E04Landmarks.Point,w:Float,h:Float):Offset{
        val scale=min(w,h)*0.8f/points.size
        return Offset((w/2+(p.xyz[u]-points.mid[u])*scale).toFloat(),
            (h/2-(p.xyz[v]-points.mid[v])*scale).toFloat())
    }
    Text("Tap a rest point. Nearby vertices follow a soft push before the joints move. All keys share the same center and direction.")
    Row(Modifier.horizontalScroll(rememberScrollState())){
        for((i,label) in listOf("Front · XY","Side · ZY","Top · XZ").withIndex()){
            FilterChip(selected=plane==i,enabled=enabled,onClick={plane=i},label={Text(label)})
        }
    }
    val chosen=point
    val support=if(chosen==null||target==null||chosen.index!=target.vertex)0.0 else (0..2).maxOf{
        maxOf(points.facts.getJSONArray("max").getDouble(it)-chosen.xyz[it],
            chosen.xyz[it]-points.facts.getJSONArray("min").getDouble(it))
    }*target.radius
    val faint=MaterialTheme.colorScheme.onSurfaceVariant
    val active=MaterialTheme.colorScheme.primary
    val emphasis=MaterialTheme.colorScheme.tertiary
    Canvas(Modifier.fillMaxWidth().height(188.dp).pointerInput(points,plane,enabled){
        if(enabled)detectTapGestures{tap->
            index=points.shown.minBy{(position(it,size.width.toFloat(),size.height.toFloat())-tap).getDistanceSquared()}.index
            typed=index.toString()
        }
    }){
        for(p in points.shown)drawCircle(faint,1.4.dp.toPx(),position(p,size.width,size.height))
        if(chosen!=null){
            val pos=position(chosen,size.width,size.height)
            if(support>0&&target!=null){
                val radius=(support/points.size*size.minDimension*0.8).toFloat()
                drawCircle(active,radius,pos,style=Stroke(1.dp.toPx()))
                val step=Offset(target.offset[u].toFloat(),-target.offset[v].toFloat())*radius
                drawLine(emphasis,pos,pos+step,strokeWidth=2.dp.toPx())
                drawCircle(emphasis,3.dp.toPx(),pos+step*target.sample(frame,rig.smooth).toFloat())
            }
            drawCircle(active,5.dp.toPx(),pos,style=Stroke(2.dp.toPx()))
        }
    }
    Text("Showing "+points.shown.size+" of "+points.count+" points without depth sorting. The ring shows full reach; preview a draft for the actual posed scene.",style=MaterialTheme.typography.bodySmall)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(8.dp)){
        OutlinedTextField(typed,{typed=it},Modifier.weight(1f),singleLine=true,enabled=enabled,
            label={Text("Vertex · 0 to "+(points.count-1))})
        val valid=typed.toIntOrNull()?.takeIf{it in 0 until points.count}
        TextButton(enabled=enabled&&valid!=null,onClick={if(valid!=null)index=valid}){Text("Locate")}
    }
    if(chosen==null){
        Text(if(index in 0 until points.count)status else "Choose a vertex of this exact model.")
        return
    }
    Text("Vertex "+chosen.index+" · "+chosen.xyz.joinToString(", "){"%.4g".format(it)}+" m")
    OutlinedButton(enabled=enabled&&mesh.followVertex!=chosen.index,onClick={track(chosen.index)}){
        Text(when{
            mesh.followVertex==chosen.index->"Camera follows this point"
            take.shots[selected].focus!=null->"Replace layer tracking with this point"
            else->"Follow this point with the camera"
        })
    }
    if(target==null||target.vertex!=chosen.index){
        OutlinedButton(enabled=enabled&&rig.additionalMorphs.none{it.vertex==chosen.index},onClick={
            change(rig.copy(morph=target?.copy(speech=null,vertex=chosen.index)?:E04Sculpt(chosen.index,0.25,
                listOf(0.0,0.15,0.0),listOf(E04ShapeKey(frame,1.0)))))
        }){Text(if(target==null)"Key a shape here" else "Recenter all shape keys here")}
        return
    }
    fun put(next:E04Sculpt)=change(rig.copy(morph=next))
    Text("Reach · %.4g m".format(support))
    Slider(target.radius.toFloat().coerceIn(0.001f,0.999f),{put(target.copy(speech=null,radius=it.toDouble()))},
        valueRange=0.001f..0.999f,enabled=enabled)
    for(i in 0..2){
        val limit=kotlin.math.sqrt((0.249999-target.offset.indices.filterNot{it==i}.sumOf{
            target.offset[it]*target.offset[it]}).coerceAtLeast(0.0)).toFloat()
        Text("Push "+"XYZ"[i]+" · %.4g m".format(support*target.offset[i]))
        if(limit>0)Slider(target.offset[i].toFloat().coerceIn(-limit,limit),{value->
            put(target.copy(speech=null,offset=target.offset.toMutableList().apply{set(i,value.toDouble())}))
        },valueRange=-limit..limit,enabled=enabled)
    }
    val amount=target.sample(frame,rig.smooth)
    Text("Frame "+(frame+1)+" · "+(amount*100).toInt()+"% · "+
        if(target.keys.any{it.frame==frame})"keyed" else "interpolated")
    Slider(amount.toFloat(),{put(target.set(frame,it.toDouble()))},enabled=enabled)
    Row(Modifier.horizontalScroll(rememberScrollState())){
        TextButton(enabled=enabled,onClick={put(target.set(frame,0.0))}){Text("Key rest")}
        TextButton(enabled=enabled,onClick={put(target.set(frame,1.0))}){Text("Key full shape")}
        TextButton(enabled=enabled&&target.keys.size>1&&target.keys.any{it.frame==frame},onClick={
            put(target.copy(speech=null,keys=target.keys.filterNot{it.frame==frame}))
        }){Text("Remove frame key")}
    }
    if(target.keys.last().frame>=frames)TextButton(enabled=enabled,onClick={
        val keep=target.keys.filter{it.frame<frames}
        if(keep.isEmpty())change(rig.copy(morph=null))else put(target.copy(speech=null,keys=keep))
    }){Text("Remove shape keys outside the shortened shot")}
    Text("Weights follow the rig’s easing. The final weight holds through the cut. Check folds and collisions in playback.",style=MaterialTheme.typography.bodySmall)
}

/** The chosen rest-space brush must be an authored mouth deformation; this
 * editor never guesses which point is a mouth or which actor is speaking. */
@Composable private fun E04SpeechShapeEditor(mesh:E04Surface,take:E04Take,selected:Int,enabled:Boolean,target:E04Sculpt,change:(E04Sculpt)->Unit){
    val app=LocalContext.current.applicationContext
    val id=take.shots[selected].id+":"+target.vertex
    var open by remember(id){mutableStateOf(target.speech!=null)}
    TextButton(enabled=enabled,onClick={open=!open}){Text(if(open)"Hide articulation" else "Map speech to this mouth shape")}
    if(!open)return
    Text("Choose a mouth deformation and the speaking actor. Map the exact pronounced phones to its opening amount. This changes actual local geometry, not merely the audio clock.")
    val total=take.shots.sumOf{it.frames}
    val first=take.shots.take(selected).sumOf{it.frames}
    val frames=take.shots[selected].frames
    val available=take.cues.filter{it.sound.profile=="E06"}
    var cue by remember(id){mutableStateOf(target.speech?.cue)}
    var study by remember(id,cue,take.cues){mutableStateOf<NexusSpeechShape.Study?>(null)}
    var status by remember(id,cue,take.cues){mutableStateOf("")}
    val signal=remember(id,cue,take.cues){CancellationSignal()}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    val item=available.firstOrNull{it.id==cue}
    LaunchedEffect(signal){
        if(item!=null)try{
            study=withContext(Dispatchers.IO){NexusSpeechShape.study(app,take.project,item,signal)}
        }catch(e:CancellationException){throw e}
        catch(e:Exception){status=e.message?:"The exact retained pronunciation clock is unavailable."}
    }
    LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
        items(available,key={it.id}){entry->FilterChip(selected=entry.id==cue,enabled=enabled,
            onClick={cue=entry.id},label={Text(entry.role+" · "+entry.frame)})}
    }
    if(status.isNotBlank())Text(status,color=MaterialTheme.colorScheme.error)
    val observed=study
    if(observed==null){if(item!=null&&status.isBlank())Text("Opening actual phone timing…");return}
    val actors=observed.spans.map{it.speaker}.distinct()
    var speaker by remember(observed){mutableStateOf(target.speech?.speaker?.takeIf{it in actors}?:actors.singleOrNull())}
    var mapping by remember(observed){mutableStateOf(observed.inventory.map{phone->
        target.speech?.mapping?.firstOrNull{it.id==phone.id&&it.symbol==phone.symbol&&it.language==phone.language}?:phone
    })}
    LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
        items(actors){actor->FilterChip(selected=speaker==actor,enabled=enabled,onClick={speaker=actor},label={Text(actor)})}
    }
    val activePhones=observed.spans.filter{it.speaker==speaker}.map{it.phone}.toSet()
    for(i in mapping.indices)if(mapping[i].id in activePhones){
        Text(mapping[i].symbol+" · "+mapping[i].language+" · "+(mapping[i].weight*100).toInt()+"%")
        Slider(mapping[i].weight.toFloat(),{value->mapping=mapping.toMutableList().apply{set(i,get(i).copy(weight=value.toDouble()))}},enabled=enabled)
    }
    val scope=rememberCoroutineScope()
    var working by remember(observed){mutableStateOf(false)}
    Button(enabled=enabled&&!working&&speaker!=null,onClick={
        val actor=checkNotNull(speaker);val weights=mapping
        working=true
        scope.launch{
            try{
                val mapped=withContext(Dispatchers.IO){NexusSpeechShape.apply(observed,mesh,target,actor,weights,first,frames,total,take.fps,take.mixRate,signal)}
                change(mapped);status="Mapped the exact pronounced phones to this local shape."
            }catch(e:CancellationException){throw e}
            catch(e:Exception){status=e.message?:"The articulation could not be mapped."}
            finally{working=false}
        }
    }){Text("Apply pronunciation-driven shape")}
    if(target.speech!=null)TextButton(enabled=enabled,onClick={change(target.copy(speech=null))}){Text("Keep keys without a speech link")}
}
