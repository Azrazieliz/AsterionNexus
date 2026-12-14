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

/** A rigid observation, not a free-view reconstructed body. Closing transforms
 * are authored independently of the camera. Carrying a previous ending pose
 * never rescales it to make a new lens appear valid. */
@Composable private fun AnimationSurfaceEditor(take:E04Take,selected:Int,enabled:Boolean,update:(E04Shot)->Unit){
    val shot=take.shots[selected]
    val mesh=shot.surface
    var expanded by remember(shot.id){mutableStateOf(mesh!=null)}
    val distance=minOf(shot.from[2],shot.to[2])
    if(!distance.toFloat().isFinite()||distance.toFloat()<=0f){
        Text("Review the camera distance before placing a 3D surface.")
        return
    }
    var error by remember(shot.id,mesh){mutableStateOf<String?>(null)}
    OutlinedButton(enabled=enabled,onClick={expanded=!expanded}){
        Text(if(expanded)"Hide 3D placement" else if(mesh==null)"Place a 3D surface" else "3D surface · "+mesh.id.take(6))
    }
    if(!expanded)return
    Text("One observed surface per shot. Animation moves the actual triangles, their baked texture and the camera. The unseen back stays open. This does not rig or relight the subject.")
    if(mesh==null){
        val earlier=take.shots.take(selected).asReversed().mapNotNull{it.surface}.distinctBy{it.id}
        for(previous in earlier)TextButton(enabled=enabled,onClick={
            update(shot.copy(surface=previous.copy(from=previous.to)))
        }){Text("Keep ending pose · "+previous.id.take(6))}
        Text("Choose a Stereo surface from this project.",style=MaterialTheme.typography.labelLarge)
        CreativeResultPicker(listOf("E03"),"model/gltf-binary",enabled,take.project){source->
            val next=try{E04Surface.select(source,distance)}catch(_:Exception){null}
            if(next==null)error="This result has no supported Stereo surface receipt."
            else update(shot.copy(surface=next))
        }
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        return
    }
    fun put(next:E04Surface)=update(shot.copy(surface=next))
    var end by remember(mesh.id,shot.frames){mutableStateOf(false)}
    val pose=if(end)mesh.to else mesh.from
    Text("Object "+mesh.id.take(6)+" · retained E03 revision "+mesh.revision.take(10),style=MaterialTheme.typography.titleSmall)
    if(shot.frames>1)Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
        FilterChip(selected=!end,enabled=enabled,onClick={end=false},label={Text("Opening")})
        FilterChip(selected=end,enabled=enabled,onClick={end=true},label={Text("Closing")})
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
        Slider(value=pose[i].toFloat().coerceIn(range),enabled=enabled,valueRange=range,onValueChange={value->
            val revised=pose.toMutableList().apply{set(i,value.toDouble())}
            put(when{
                shot.frames==1->mesh.copy(from=revised,to=revised)
                end->mesh.copy(to=revised)
                else->mesh.copy(from=revised)
            })
        })
    }
    val ready=try{mesh.check(shot.frames,distance);true}catch(_:IllegalArgumentException){false}
    if(!ready)Text("The object must fit between the camera and the background at both ends. Adjust depth and span, or reset this pose.",color=MaterialTheme.colorScheme.error)
    if(shot.frames>1)Row(verticalAlignment=Alignment.CenterVertically){
        Checkbox(mesh.ease,{put(mesh.copy(ease=it))},enabled=enabled)
        Text("Ease the object’s motion")
    }
    Row(Modifier.horizontalScroll(rememberScrollState())){
        TextButton(enabled=enabled,onClick={
            val neutral=E04Surface.neutral.toMutableList().apply{set(2,-distance/2);set(3,distance*0.65)}
            put(when{
                shot.frames==1->mesh.copy(from=neutral,to=neutral)
                end->mesh.copy(to=neutral)
                else->mesh.copy(from=neutral)
            })
        }){Text("Reset pose")}
        TextButton(enabled=enabled,onClick={put(mesh.copy(from=pose,to=pose))}){Text("Hold this pose")}
        TextButton(enabled=enabled,onClick={update(shot.copy(surface=null))}){Text("Remove surface")}
    }
}

/** Only the owner draws the matte. Its vertices refer to source artwork,
 * not screen pixels or a particular output grid. */
@Composable private fun MatteEditor(layer:E04Layer,enabled:Boolean,change:(E04Layer)->Unit){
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
    Text("Tap around the subject to keep its outline. The final edge closes automatically. With no points the whole image moves.")
    Box(Modifier.fillMaxWidth().aspectRatio(1f)){
        Image(pair.first.asImageBitmap(),"Approved layer artwork",Modifier.fillMaxSize())
        Canvas(Modifier.fillMaxSize().pointerInput(enabled,layer){
            if(enabled)detectTapGestures{at->
                val u=(at.x*extent/size.width-bounds.left)/bounds.width()
                val v=(at.y*extent/size.height-bounds.top)/bounds.height()
                if(u in 0f..1f&&v in 0f..1f)change(layer.copy(matte=before+E04Point(u.toDouble(),v.toDouble())))
            }
        }){
            fun map(p:E04Point)=Offset((bounds.left+bounds.width()*p.u.toFloat())*size.width/extent,
                (bounds.top+bounds.height()*p.v.toFloat())*size.height/extent)
            for((i,point) in before.withIndex()){
                if(i>0||before.size>=3)drawLine(tint,map(before[if(i==0)before.lastIndex else i-1]),map(point),2.dp.toPx())
                drawCircle(tint,3.dp.toPx(),map(point))
            }
        }
    }
    Row{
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
    AnimationSurfaceEditor(take,selected,enabled,update)
    HorizontalDivider()
    Text("Place approved artwork at different depths. These are flat layers, not inferred bodies. Move the camera independently; the closest layer covers the next.")
    val nearest=minOf(shot.from[2],shot.to[2])
    fun add(layer:E04Layer){
        update(shot.copy(layers=layers+layer))
        focus=layer.id
    }
    val carry=remember(take.shots,selected){
        val used=layers.mapTo(mutableSetOf()){it.id}
        take.shots.take(selected).asReversed().flatMap{it.layers}.filter{used.add(it.id)}
    }
    if(carry.isNotEmpty()){
        Text("Carry the last pose and exact artwork from a previous cut",style=MaterialTheme.typography.labelLarge)
        Row(Modifier.horizontalScroll(rememberScrollState())){
            for(item in carry)TextButton(enabled=enabled,onClick={add(item.copy(path=listOf(item.path.last().copy(at=0))))}){
                Text(item.role+" · "+item.id.take(6))
            }
        }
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
            enabled=enabled,label={Text(role)})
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
        if(matte)MatteEditor(layer,enabled,::edit)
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
        val fields=listOf("Center X","Center Y","Depth · negative is nearer","Height","Roll (°)","Opacity")
        val values=listOf(pose.x,pose.y,pose.z,pose.height,pose.roll,pose.opacity)
        for(i in fields.indices){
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
        if(layer.path.any{it.at>=shot.frames||it.z<= -nearest})
            Text("A pose is behind the camera or beyond this cut. Adjust the pose or shot.",color=MaterialTheme.colorScheme.error)
        Row{
            TextButton(enabled=enabled&&layer!=layers.last(),onClick={update(shot.copy(layers=(layers-layer)+layer))}){
                Text("Front at same depth")
            }
            TextButton(enabled=enabled,onClick={update(shot.copy(layers=layers-layer));focus=null}){Text("Remove from shot")}
        }
    }
}
