package com.asterion.nexus

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.json.JSONArray
import org.json.JSONObject

internal data class E04CameraKey(val frame:Int,val pose:List<Double>){
    fun json()=JSONObject().put("frame",frame).put("pose",JSONArray(pose))
    companion object {
        fun read(row:JSONObject):E04CameraKey{
            val values=row.getJSONArray("pose");require(values.length()==7)
            return E04CameraKey(row.getInt("frame"),List(7){values.getDouble(it)})
        }
    }
}

/** E04 samples the motion. The editor passes the same exact trajectory
 * and selected subject to every depth page and final projected window. */
internal fun E04Shot.camera(offset:Int,count:Int,fitted:JSONObject?=null):JSONObject{
    require(offset>=0&&count>0&&offset.toLong()+count<=frames)
    val request=JSONObject().put("mode","project").put("count",count)
        .put("duration",frames).put("offset",offset)
        .put("from",JSONArray(from)).put("to",JSONArray(to))
        .put("interpolation",if(ease)"ease" else "linear")
    if(cameraKeys.isNotEmpty())request.put("cameraKeys",JSONArray(cameraKeys.map{it.json()}))
    if(fitted!=null){
        require(fitted.get("id")==focus)
        request.put("focus",fitted)
    }else if(focus!=null){
        val target=layers.single{it.id==focus}
        require(target.joint==null&&target.pulse==null&&target.hold==null){"A tracked part needs its fitted anchors and performance on this grid"}
        request.put("focus",JSONObject().put("id",target.id).put("ease",target.ease)
            .put("path",JSONArray(target.path.map{it.json()})))
    }
    return request
}

/** An explicit edit to ordinary endpoints, not a second camera renderer.
 * Offer it only on an empty centered path; never erase an authored key. */
internal fun E04Shot.canSetZoom()=frames>1&&from==E04Shot.neutral&&to==E04Shot.neutral&&
    cameraKeys.isEmpty()&&focus==null&&surface?.followVertex==null
internal fun E04Shot.zoomIn(inward:Boolean):E04Shot{
    require(canSetZoom())
    val wide=E04Shot.neutral.dropLast(1)+80.0
    val close=E04Shot.neutral.dropLast(1)+60.0
    return if(inward)copy(from=wide,to=close)else copy(from=close,to=wide)
}

@Composable internal fun AnimationCameraEditor(shot:E04Shot,enabled:Boolean,custom:Boolean,update:(E04Shot)->Unit){
    var selected by remember{mutableStateOf(0)}
    var destination by remember(shot.frames){mutableStateOf((shot.frames/2).toString())}
    val key=shot.cameraKeys.firstOrNull{it.frame==selected}
    val last=selected==-1&&shot.frames>1
    val camera=key?.pose?:if(last)shot.to else shot.from
    val aimed=shot.focus!=null||shot.surface?.followVertex!=null
    Text("Camera · frame 0 opens the shot",style=MaterialTheme.typography.titleMedium)
    Text("Eye and aim use half-image heights. The camera looks toward the backdrop. Unseen edges are transparent.")
    if(shot.canSetZoom()){
        Row(Modifier.horizontalScroll(rememberScrollState())){
            TextButton(enabled=enabled,onClick={update(shot.zoomIn(true));selected=-1}){Text("Zoom in · 80° to 60°")}
            TextButton(enabled=enabled,onClick={update(shot.zoomIn(false));selected=-1}){Text("Zoom out · 60° to 80°")}
        }
    }
    LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
        item { FilterChip(!last&&key==null,{selected=0},label={Text("In")},enabled=enabled) }
        if(custom)items(shot.cameraKeys,key={it.frame}){entry->
            FilterChip(key==entry,{selected=entry.frame},label={Text("Frame "+entry.frame)},enabled=enabled)
        }
        item { FilterChip(last,{selected=-1},label={Text("Out")},enabled=enabled&&shot.frames>1) }
    }
    if(custom){
        if(shot.frames>2)Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(6.dp)){
            val next=destination.toIntOrNull()
            OutlinedTextField(destination,{destination=it},Modifier.weight(1f),enabled=enabled,
                singleLine=true,label={Text("New frame")})
            TextButton(enabled=enabled&&next!=null&&next in 1 until shot.frames-1&&shot.cameraKeys.none{it.frame==next},onClick={
                val at=checkNotNull(next)
                update(shot.copy(cameraKeys=(shot.cameraKeys+E04CameraKey(at,camera)).sortedBy{it.frame}))
                selected=at
            }){Text("Copy pose here")}
        }
        if(key!=null)TextButton(enabled=enabled,onClick={
            update(shot.copy(cameraKeys=shot.cameraKeys-key));selected=0
        }){Text("Remove frame "+key.frame)}
        if(shot.cameraKeys.any{it.frame>=shot.frames-1})
            Text("A camera key is outside the shot. Remove that key or extend the shot.",color=MaterialTheme.colorScheme.error)
        if(shot.layers.isNotEmpty()||shot.surface?.skin!=null){
            Text("Aim",style=MaterialTheme.typography.labelLarge)
            LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                item { FilterChip(!aimed,{update(shot.copy(focus=null,surface=shot.surface?.copy(followVertex=null)))},
                    enabled=enabled,label={Text("Fixed points")}) }
                items(shot.layers.filter{it.hold==null},key={it.id}){layer->
                    FilterChip(shot.focus==layer.id,{update(shot.copy(focus=layer.id,surface=shot.surface?.copy(followVertex=null)))},enabled=enabled,
                        label={Text("Track "+layer.role+" · "+layer.id.take(6))})
                }
            }
            if(shot.focus!=null)Text("Follows the layer’s authored center even behind another subject. Aim becomes lead. Use zero lead to center it.")
            if(shot.surface?.skin!=null)Text(shot.surface.followVertex?.let{
                "Tracking vertex "+it+" through the pose. Use zero lead to center it. Change the point under 3D surface."
            }?:"To follow a moving vertex, open your 3D surface and select a point.")
        }
    }
    val aim=if(!aimed)"Aim" else "Lead"
    val labels=listOf("Eye X","Eye Y","Distance",aim+" X",aim+" Y","Roll (°)","Vertical field (°)")
    for(i in labels.indices){
        val range=when(i){2->0.1f..4f;5->-180f..180f;6->5f..155f;else->-2f..2f}
        Text(labels[i]+"    "+String.format("%.2f",camera[i]),style=MaterialTheme.typography.labelLarge)
        Slider(value=camera[i].toFloat().coerceIn(range),enabled=enabled,valueRange=range,onValueChange={v->
            val changed=camera.toMutableList().apply{set(i,v.toDouble())}
            update(when{
                key!=null->shot.copy(cameraKeys=shot.cameraKeys.map{if(it==key)it.copy(pose=changed)else it})
                shot.frames==1->shot.copy(from=changed,to=changed)
                last->shot.copy(to=changed)
                else->shot.copy(from=changed)
            })
        })
    }
    Row(verticalAlignment=Alignment.CenterVertically){
        Checkbox(shot.ease,{update(shot.copy(ease=it))},enabled=enabled)
        Text(if(shot.cameraKeys.isEmpty())"Ease in and out" else "Smooth through keys without overshoot")
    }
    Row(Modifier.horizontalScroll(rememberScrollState())){
        if(aimed)TextButton(enabled=enabled,onClick={
            fun center(pose:List<Double>)=pose.mapIndexed{i,v->if(i==3||i==4)0.0 else v}
            update(shot.copy(from=center(shot.from),to=center(shot.to),
                cameraKeys=shot.cameraKeys.map{it.copy(pose=center(it.pose))}))
        }){Text("Center target at all keys")}
        TextButton(enabled=enabled,onClick={
            update(shot.copy(from=E04Shot.neutral,to=E04Shot.neutral,cameraKeys=emptyList(),focus=null,
                surface=shot.surface?.copy(followVertex=null)));selected=0
        }){Text("Reset camera path")}
    }
}
