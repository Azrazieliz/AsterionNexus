package com.asterion.nexus

import android.graphics.Bitmap
import android.graphics.RectF
import android.os.CancellationSignal
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

/** A stereo observation or an explicitly prepared direct rig. Closing transforms
 * are authored independently of the camera. Carrying a previous ending pose
 * never rescales it to make a new lens appear valid. */
@Composable private fun AnimationSurfaceEditor(take:E04Take,selected:Int,enabled:Boolean,update:(E04Shot)->Unit){
    val shot=take.shots[selected]
    val mesh=shot.surface
    var expanded by remember(shot.id){mutableStateOf(mesh!=null)}
    val distance=shot.nearest
    if(!distance.toFloat().isFinite()||distance.toFloat()<=0f){
        Text("Review the camera distance before placing a 3D surface.")
        return
    }
    var error by remember(shot.id,mesh){mutableStateOf<String?>(null)}
    OutlinedButton(enabled=enabled,onClick={expanded=!expanded}){
        Text(if(expanded)"Hide 3D placement" else if(mesh==null)"Place a 3D surface" else "3D surface · "+mesh.id.take(6))
    }
    if(!expanded)return
    Text("One model per shot. A Stereo observation stays open at the back. A prepared Geometry rig keeps its pivot order and all skin weights. Inspect the cut before use; camera review does not qualify these poses.")
    if(mesh==null){
        val earlier=take.shots.take(selected).asReversed().mapNotNull{it.surface}.filterNot{it.planted}.distinctBy{it.id}
        val app=LocalContext.current.applicationContext
        var carrying by remember(shot,take){mutableStateOf<E04Surface?>(null)}
        for(previous in earlier)TextButton(enabled=enabled&&carrying==null,onClick={carrying=previous}){
            Text("Keep ending pose · "+previous.id.take(6))
        }
        carrying?.let{previous->
            val signal=remember(previous,take,selected){CancellationSignal()}
            DisposableEffect(signal){onDispose{signal.cancel()}}
            LaunchedEffect(signal){
                try{
                    val carried=withContext(Dispatchers.IO){NexusSpeechShape.carry(app,take,selected,previous,signal)}
                    carrying=null;update(shot.copy(surface=carried))
                }catch(e:CancellationException){throw e}
                catch(e:Exception){error=e.message?:"The retained model articulation could not be carried.";carrying=null}
            }
            TextButton(onClick={signal.cancel();carrying=null}){Text("Cancel")}
        }
        Text("Choose a Stereo surface or a rig prepared in Geometry for this project.",style=MaterialTheme.typography.labelLarge)
        var choice by remember(shot,take.project){mutableStateOf<NexusIntegratedResults.Saved?>(null)}
        CreativeResultPicker(listOf("E03"),"model/gltf-binary",enabled&&choice==null&&carrying==null,take.project,personalRelevance=true){source->
            error=null;choice=source
        }
        choice?.let{source->
            Text("Checking the project model and its exact receipt…")
            val signal=remember(source,enabled){CancellationSignal()}
            DisposableEffect(signal){onDispose{signal.cancel()}}
            LaunchedEffect(signal){
                if(!enabled){choice=null;return@LaunchedEffect}
                try{
                    val next=withContext(Dispatchers.IO){E04Rig.open(app,source,take.project,distance,signal)}
                    choice=null
                    update(shot.copy(surface=next))
                }catch(e:CancellationException){throw e}
                catch(_:Exception){error="Choose a verified Stereo result or a direct Geometry rig prepared for project use.";choice=null}
            }
            TextButton(onClick={signal.cancel();choice=null}){Text("Cancel")}
        }
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        return
    }
    fun put(next:E04Surface){
        val retained=if(next.skin!=mesh.skin)next.phaseBindings.filter{it.matches(next.skin,shot.frames)}else next.phaseBindings
        if(retained.size!=next.phaseBindings.size)error="The edited pivot key no longer has its previous Motion phase association."
        update(shot.copy(surface=next.copy(phaseBindings=retained)))
    }
    var currentFrame by remember(mesh.id,shot.frames){mutableIntStateOf(0)}
    var keyPicker by remember(mesh.id){mutableStateOf(false)}
    val pose=mesh.poseAt(currentFrame,shot.frames)
    fun setPose(next:List<Double>){
        put(when(currentFrame){
            0->if(shot.frames==1)mesh.copy(from=next,to=next)else mesh.copy(from=next)
            shot.frames-1->mesh.copy(to=next)
            else->mesh.copy(keys=(mesh.keys.filterNot{it.frame==currentFrame}+
                E04SurfaceKey(currentFrame,next)).sortedBy{it.frame})
        })
    }
    Text("Object "+mesh.id.take(6)+" · retained E03 revision "+mesh.revision.take(10),style=MaterialTheme.typography.titleSmall)
    if(shot.frames>1){
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            FilterChip(selected=currentFrame==0,enabled=enabled,onClick={currentFrame=0},label={Text("Opening")})
            FilterChip(selected=currentFrame==shot.frames-1,enabled=enabled,
                onClick={currentFrame=shot.frames-1},label={Text("Closing")})
            if(shot.frames>2)TextButton(enabled=enabled,onClick={keyPicker=true}){Text("Object keys")}
        }
        if(shot.frames>2){
            Text("Frame ${currentFrame+1} / ${shot.frames}"+if(mesh.keys.any{it.frame==currentFrame})" · key" else "")
            Slider(value=currentFrame.toFloat(),onValueChange={currentFrame=it.toInt().coerceIn(0,shot.frames-1)},
                valueRange=0f..(shot.frames-1).toFloat(),enabled=enabled)
            if(currentFrame in 1 until shot.frames-1){
                if(mesh.keys.none{it.frame==currentFrame})TextButton(enabled=enabled,onClick={setPose(pose)}){Text("Key this pose")}
                else TextButton(enabled=enabled,onClick={put(mesh.copy(keys=mesh.keys.filterNot{it.frame==currentFrame}))}){Text("Remove selected key")}
            }
        }
    }
    if(mesh.keys.any{it.frame>=shot.frames-1})TextButton(enabled=enabled,onClick={
        put(mesh.copy(keys=mesh.keys.filter{it.frame<shot.frames-1}))
    }){Text("Remove keys outside the shortened shot")}
    if(keyPicker)AlertDialog(onDismissRequest={keyPicker=false},title={Text("Object keys")},
        text={androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max=330.dp)){
            items(mesh.keys.size){i->
                val key=mesh.keys[i]
                TextButton(enabled=enabled&&key.frame<shot.frames-1,onClick={currentFrame=key.frame;keyPicker=false}){
                    Text("Frame "+(key.frame+1))
                }
            }
        }},confirmButton={TextButton(onClick={keyPicker=false}){Text("Close")}})
    mesh.skin?.let{skin->
        val app=LocalContext.current.applicationContext
        var phaseChoices by remember(mesh.id,take.knowledge){mutableStateOf<List<E04PhaseEvent>>(emptyList())}
        val phaseSignal=remember(mesh.id,take.knowledge){CancellationSignal()}
        DisposableEffect(phaseSignal){onDispose{phaseSignal.cancel()}}
        LaunchedEffect(phaseSignal){
            if(take.brief==null&&take.signedTask==null&&take.knowledge.isNotEmpty())try{
                phaseChoices=withContext(Dispatchers.IO){
                    val selected=NexusVisualKnowledge.list(app,"E04",phaseSignal).filter{it.getString("sha256") in take.knowledge&&NexusMotionPhaseCooperation.accepts(it)}
                    E04PhaseEvent.fromSources(selected.map{NexusMotionPhaseCooperation.source(app,it,phaseSignal)})
                }
            }catch(e:CancellationException){throw e}catch(_:Exception){phaseChoices=emptyList()}
        }
        E04RigEditor(mesh.id,skin,currentFrame,shot.frames,enabled,{currentFrame=it},phaseChoices,bindAction={key,event->
            try{
                val (scheduled,binding)=E04PhaseRigBinding.bind(skin,key,event,shot.frames)
                val remaining=mesh.phaseBindings.filterNot{it.joint==key.joint&&it.scheduledFrame==key.frame}
                put(mesh.copy(skin=scheduled,phaseBindings=remaining+binding))
                currentFrame=binding.scheduledFrame;error=null
            }catch(e:Exception){error=e.message?:"This authored action cannot be moved to the chosen event."}
        }){put(mesh.copy(skin=it))}
        for(binding in mesh.phaseBindings){
            Text("Motion event · "+binding.source.event+" · pivot-"+binding.joint+" at frame "+(binding.scheduledFrame+1),style=MaterialTheme.typography.bodySmall)
            TextButton(enabled=enabled,onClick={put(mesh.copy(phaseBindings=mesh.phaseBindings-binding))}){Text("Detach event timing (keep angle key)")}
        }
        if(take.brief==null)key(shot,take.project,take.fps,enabled){
            AnimationRemapEditor(take.project,mesh,shot.frames,take.fps,enabled,::put)
        }
        E04SculptEditor(mesh,take,selected,skin,currentFrame,shot.frames,enabled,track={vertex->
            update(shot.copy(surface=mesh.copy(followVertex=vertex),focus=if(vertex!=null)null else shot.focus))
        }){put(mesh.copy(skin=it))}
    }
    Row(verticalAlignment=Alignment.CenterVertically){
        Checkbox(mesh.planted,{put(mesh.copy(planted=it,supportPlane=it&&mesh.supportPlane))},enabled=enabled)
        Text(if(mesh.skin==null)"Pin the lowest observed mesh point" else "Pin the lowest rest vertex through the joint motion")
    }
    if(mesh.planted){
        Text("The opening pose sets the anchor. Later poses turn or scale around that same point.")
        Row(verticalAlignment=Alignment.CenterVertically){
            Checkbox(mesh.supportPlane,{put(mesh.copy(supportPlane=it))},enabled=enabled)
            Text("Reject intersections with the anchor’s ground plane")
        }
        if(mesh.supportPlane)Text("Checks all observed triangles at each rendered frame, even when hidden from the camera. It does not infer missing surfaces or check stability.")
    }
    val labels=listOf("Center X","Center Y · down","Depth · nearer is negative","Diagonal span","Pitch (°)","Yaw (°)","Roll (°)")
    for(i in labels.indices){
        val range=when(i){
            2->-distance.toFloat()..0f
            3->0f..distance.toFloat()
            in 4..6->-360f..360f
            else->-4f..4f
        }
        Text(labels[i]+"   "+String.format("%.3f",pose[i]),style=MaterialTheme.typography.labelLarge)
        Slider(value=pose[i].toFloat().coerceIn(range),enabled=enabled&&(!mesh.planted||currentFrame==0||i>=3),
            valueRange=range,onValueChange={value->
            val revised=pose.toMutableList().apply{set(i,value.toDouble())}
            setPose(revised)
        })
    }
    val ready=try{mesh.check(shot.frames,distance);true}catch(_:IllegalArgumentException){false}
    if(!ready)Text("The object must fit between the camera and the background at every key. Check the key depth and span.",color=MaterialTheme.colorScheme.error)
    if(shot.frames>1)Row(verticalAlignment=Alignment.CenterVertically){
        Checkbox(mesh.ease,{put(mesh.copy(ease=it))},enabled=enabled)
        Text("Ease the object’s motion")
    }
    Row(Modifier.horizontalScroll(rememberScrollState())){
        TextButton(enabled=enabled,onClick={
            val neutral=E04Surface.neutral.toMutableList().apply{set(2,-distance/2);set(3,distance*0.65)}
            setPose(neutral)
        }){Text("Reset pose")}
        TextButton(enabled=enabled,onClick={put(mesh.copy(from=pose,to=pose,keys=emptyList()))}){Text("Hold this pose")}
        TextButton(enabled=enabled,onClick={update(shot.copy(surface=null))}){Text("Remove surface")}
    }
}

/** Only the owner draws the matte. Its vertices refer to source artwork,
 * not screen pixels or a particular output grid. */
@Composable internal fun AnimationArtPoints(layer:E04Layer,enabled:Boolean,change:(E04Layer)->Unit,
    marker:E04Point?=null,select:((E04Point)->Unit)?=null){
    val currentSelection by rememberUpdatedState(select)
    val currentChange by rememberUpdatedState(change)
    val app=LocalContext.current.applicationContext
    var preview by remember(layer.art){mutableStateOf<Pair<Bitmap,RectF>?>(null)}
    var failed by remember(layer.art){mutableStateOf(false)}
    val signal=remember(layer.art){CancellationSignal()}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    LaunchedEffect(signal){
        try{
            preview=withContext(Dispatchers.IO){
                val extent=384
                val imageBounds=RectF()
                val raw=layer.art.sample(app,extent,extent,signal,bounds={imageBounds.set(it)})
                val pixels=IntArray(extent*extent){i->
                    fun part(k:Int)=raw[4*i+k].toInt() and 255
                    (part(3) shl 24) or (part(0) shl 16) or (part(1) shl 8) or part(2)
                }
                Bitmap.createBitmap(pixels,extent,extent,Bitmap.Config.ARGB_8888) to imageBounds
            }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){failed=true}
        catch(_:OutOfMemoryError){failed=true}
    }
    val pair=preview
    if(pair==null){
        Text(if(failed)"The approved artwork cannot be displayed." else "Opening approved artwork…")
        return
    }
    val tint=MaterialTheme.colorScheme.primary
    val bounds=pair.second
    val before=layer.matte
    val extent=pair.first.width.toFloat()
    if(marker==null)Text("Tap around the subject to keep its outline. The final edge closes automatically. With no points the whole image moves.")
    else Text("Tap to place this anchor inside the source image.")
    Box(Modifier.fillMaxWidth().aspectRatio(1f)){
        Image(pair.first.asImageBitmap(),"Approved layer artwork",Modifier.fillMaxSize())
        Canvas(Modifier.fillMaxSize().pointerInput(enabled,layer){
            if(enabled)detectTapGestures{at->
                val u=(at.x*extent/size.width-bounds.left)/bounds.width()
                val v=(at.y*extent/size.height-bounds.top)/bounds.height()
                if(u in 0f..1f&&v in 0f..1f){
                    val point=E04Point(u.toDouble(),v.toDouble())
                    val place=currentSelection
                    if(place!=null)place(point)else currentChange(layer.copy(matte=before+point))
                }
            }
        }){
            fun map(p:E04Point)=Offset((bounds.left+bounds.width()*p.u.toFloat())*size.width/extent,
                (bounds.top+bounds.height()*p.v.toFloat())*size.height/extent)
            for((i,point) in before.withIndex()){
                if(i>0||before.size>=3)drawLine(tint,map(before[if(i==0)before.lastIndex else i-1]),map(point),2.dp.toPx())
                drawCircle(tint,3.dp.toPx(),map(point))
            }
            marker?.let{
                drawCircle(androidx.compose.ui.graphics.Color.Black,9.dp.toPx(),map(it))
                drawCircle(androidx.compose.ui.graphics.Color.White,7.dp.toPx(),map(it))
                drawCircle(tint,4.dp.toPx(),map(it))
            }
        }
    }
    if(marker==null)Row{
        TextButton(enabled=enabled&&before.isNotEmpty(),onClick={change(layer.copy(matte=before.dropLast(1)))}){Text("Undo point")}
        TextButton(enabled=enabled&&before.isNotEmpty(),onClick={change(layer.copy(matte=emptyList()))}){Text("Full image")}
    }
}

@Composable internal fun AnimationStageEditor(take:E04Take,selected:Int,enabled:Boolean,update:(E04Shot)->Unit){
    val shot=take.shots[selected]
    val layers=shot.layers
    var expanded by remember{mutableStateOf(false)}
    var focus by remember{mutableStateOf<String?>(null)}
    OutlinedButton(onClick={expanded=!expanded},enabled=enabled){
        Text(if(expanded)"Hide staging" else "Stage subjects & effects · "+(layers.size+if(shot.surface==null)0 else 1))
    }
    if(!expanded)return
    if(shot.frames<=0){Text("Set the shot length before editing the stage.");return}
    AnimationSurfaceEditor(take,selected,enabled,update)
    HorizontalDivider()
    Text("Place approved artwork at different depths. These are flat layers, not inferred bodies. Move the camera independently; the closest layer covers the next.")
    val nearest=shot.nearest
    fun add(layer:E04Layer){
        update(shot.copy(layers=layers+layer))
        focus=layer.id
    }
    val carry=remember(take.shots,selected){
        val used=layers.mapTo(mutableSetOf()){it.id}
        take.shots.take(selected).asReversed().flatMap{it.layers}.filter{used.add(it.id)}
    }
    if(carry.isNotEmpty()){
        var carryError by remember(shot.id,layers){mutableStateOf(false)}
        Text("Carry artwork, closing keys and their parents. Active holds carry both holders for this cut. Set cue responses again.",style=MaterialTheme.typography.labelLarge)
        Row(Modifier.horizontalScroll(rememberScrollState())){
            for(item in carry)TextButton(enabled=enabled,onClick={
                val source=take.shots.take(selected).last{cut->cut.layers.any{it.id==item.id}}
                val imported=runCatching{E04Joint.carry(source.layers,layers,item.id,source.frames,shot.frames)}.getOrNull()
                if(imported==null)carryError=true else{
                    update(shot.copy(layers=layers+imported))
                    focus=item.id
                }
            }){
                Text(item.role+" · "+item.id.take(6))
            }
        }
        if(carryError)Text("Check the holders and hinge parents in both shots. A prop cannot drive another hold or hinge.",color=MaterialTheme.colorScheme.error)
    }
    AnimationArtPicker(enabled,take.project.takeIf{it.isNotBlank()}){art->
        add(E04Layer(art,path=listOf(E04Pose(z=-minOf(nearest/3,0.2)))))
    }
    if(layers.isEmpty())return
    val layer=layers.firstOrNull{it.id==focus}?:layers.first()
    fun edit(changed:E04Layer)=update(shot.copy(layers=layers.map{if(it.id==changed.id)changed else it}))
    Row(Modifier.horizontalScroll(rememberScrollState())){
        for(item in layers)FilterChip(selected=item.id==layer.id,onClick={focus=item.id},enabled=enabled,
            label={Text(item.role+" · "+item.id.take(6))})
    }
    Text(layer.art.label())
    Row(Modifier.horizontalScroll(rememberScrollState())){
        for(role in E04Layer.roles)FilterChip(selected=layer.role==role,onClick={edit(layer.copy(role=role))},
            enabled=enabled&&layer.hold==null,label={Text(role)})
    }
    Text("Basis of this depiction · your annotation, not independent evidence",style=MaterialTheme.typography.labelLarge)
    Row(Modifier.horizontalScroll(rememberScrollState())){
        for(origin in E04Layer.origins)FilterChip(selected=layer.origin==origin,onClick={edit(layer.copy(origin=origin))},
            enabled=enabled,label={Text(origin)})
    }
    key(layer.id){
        var matte by remember{mutableStateOf(false)}
        TextButton(enabled=enabled,onClick={matte=!matte}){
            Text(if(matte)"Close outline" else "Outline subject · "+layer.matte.size+" points")
        }
        if(matte)AnimationArtPoints(layer,enabled,::edit)
        if(layer.hold==null)AnimationJointEditor(shot,layer,enabled,::edit)
        AnimationHoldEditor(shot,layer,enabled,::edit)
        AnimationPulseEditor(take,selected,layer,enabled,::edit)
        Row(verticalAlignment=Alignment.CenterVertically){
            Checkbox(layer.light,{edit(layer.copy(light=it))},enabled=enabled)
            Text("Screen blend · light effect")
        }
        Row(verticalAlignment=Alignment.CenterVertically){
            Checkbox(layer.ease,{edit(layer.copy(ease=it))},enabled=enabled)
            Text("Ease between positions")
        }
        var at by remember{mutableIntStateOf(0)}
        val pose=layer.path.firstOrNull{it.at==at}?:layer.path.first()
        Text("Pose keys · frame 0 starts the shot. Hold the last pose until the cut.",style=MaterialTheme.typography.labelLarge)
        Row(Modifier.horizontalScroll(rememberScrollState())){
            for(item in layer.path)FilterChip(selected=item.at==pose.at,onClick={at=item.at},
                enabled=enabled,label={Text("Frame "+item.at)})
        }
        var entry by remember(shot.frames){mutableStateOf((shot.frames-1).coerceAtLeast(0).toString())}
        val frame=entry.toIntOrNull()
        Row(verticalAlignment=Alignment.CenterVertically){
            OutlinedTextField(entry,{entry=it.filter{ch->ch in '0'..'9'}.take(10)},Modifier.weight(1f),
                label={Text("New frame")},enabled=enabled,singleLine=true)
            TextButton(enabled=enabled&&frame!=null&&frame in 1 until shot.frames&&layer.path.none{it.at==frame},onClick={
                val next=checkNotNull(frame)
                edit(layer.copy(path=(layer.path+pose.copy(at=next)).sortedBy{it.at}));at=next
            }){Text("Copy pose")}
            TextButton(enabled=enabled&&pose.at!=0,onClick={
                edit(layer.copy(path=layer.path.filter{it.at!=pose.at}));at=0
            }){Text("Remove")}
        }
        fun move(next:E04Pose)=edit(layer.copy(path=layer.path.map{if(it.at==next.at)next else it}))
        val depth=maxOf(-nearest.toFloat()*0.999f,-32f)
        val fields=if(layer.joint==null)listOf("Center X","Center Y","Depth · negative is nearer","Height","Roll (°)","Opacity")
            else listOf("","","","Height at bind","Local roll (°)","Opacity")
        val values=listOf(pose.x,pose.y,pose.z,pose.height,pose.roll,pose.opacity)
        for(i in fields.indices){
            if(layer.joint!=null&&i<3)continue
            val range=when(i){2->depth..0f;3->0.02f..6f;4->-360f..360f;5->0f..1f;else->-4f..4f}
            Text(fields[i]+"   "+String.format("%.3f",values[i]),style=MaterialTheme.typography.labelLarge)
            Slider(values[i].toFloat().coerceIn(range),enabled=enabled,valueRange=range,onValueChange={raw->
                val value=raw.toDouble()
                move(when(i){
                    0->pose.copy(x=value);1->pose.copy(y=value);2->pose.copy(z=value)
                    3->pose.copy(height=value);4->pose.copy(roll=value);else->pose.copy(opacity=value)
                })
            })
        }
        if(layer.path.any{it.at>=shot.frames||(layer.joint==null&&it.z<= -nearest)})
            Text("A pose is behind the camera or beyond this cut. Adjust the pose or shot.",color=MaterialTheme.colorScheme.error)
        val parentOfAnother=layers.any{it.joint?.parent==layer.id||it.hold?.uses(layer.id)==true}
        if(parentOfAnother)Text("Detach this layer’s parts and release any held props before removing it.")
        Row{
            TextButton(enabled=enabled&&layer!=layers.last(),onClick={update(shot.copy(layers=(layers-layer)+layer))}){
                Text("Front at same depth")
            }
            TextButton(enabled=enabled&&!parentOfAnother,onClick={update(shot.copy(layers=layers-layer,focus=shot.focus?.takeUnless{it==layer.id}));focus=null}){Text("Remove from shot")}
        }
    }
}
