package com.asterion.nexus

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** All samples live on the same shot clock as the camera, object pose,
 * drawings and cues. Picking a joint never renames or retargets it. */
@Composable internal fun E04RigEditor(
    id:String,rig:E04Rig,frame:Int,frames:Int,enabled:Boolean,
    seek:(Int)->Unit,phaseChoices:List<E04PhaseEvent> = emptyList(),bindAction:((E04PivotKey,E04PhaseEvent)->Unit)?=null,change:(E04Rig)->Unit
){
    var open by remember(id){mutableStateOf(false)}
    var choose by remember(id){mutableStateOf(false)}
    var phasePicker by remember(id){mutableStateOf(false)}
    var joint by remember(id,rig.palette){mutableIntStateOf(0)}
    val track=remember(rig,joint){rig.keys.filter{it.joint==joint}}
    val angles=rig.at(joint,frame)
    val keyed=track.any{it.frame==frame}
    OutlinedCard(Modifier.fillMaxWidth()){
        Column(Modifier.padding(12.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
            TextButton(onClick={open=!open},enabled=enabled){
                Text((if(open)"Hide rig" else "Pose rig")+" · "+rig.joints+" pivots · "+rig.keys.size+" keys")
            }
            if(!open)return@Column
            Text("Frame "+(frame+1)+" of "+frames+" · "+if(keyed)"keyed" else "interpolated",
                style=MaterialTheme.typography.labelLarge)
            Text("Move a joint in its parent’s coordinates. Children follow it with their own weights. Local X → Y → Z, then the whole object moves. Pivot numbers do not imply anatomy.")
            Row(Modifier.horizontalScroll(rememberScrollState()),verticalAlignment=Alignment.CenterVertically){
                OutlinedButton(enabled=enabled,onClick={choose=true}){Text("pivot-"+joint+" ▾")}
                val before=track.lastOrNull{it.frame<frame}
                val after=track.firstOrNull{it.frame>frame&&it.frame<frames}
                TextButton(enabled=enabled&&before!=null,onClick={before?.let{seek(it.frame)}}){Text("‹ Key")}
                TextButton(enabled=enabled&&frame>0,onClick={seek(frame-1)}){Text("‹ Frame")}
                TextButton(enabled=enabled&&frame<frames-1,onClick={seek(frame+1)}){Text("Frame ›")}
                TextButton(enabled=enabled&&after!=null,onClick={after?.let{seek(it.frame)}}){Text("Key ›")}
            }
            for((axis,label) in listOf("X · pitch","Y · yaw","Z · roll").withIndex()){
                Text(label+"  "+String.format("%.1f°",angles[axis]),style=MaterialTheme.typography.labelLarge)
                Slider(value=angles[axis].toFloat().coerceIn(-360f,360f),valueRange=-360f..360f,
                    enabled=enabled,onValueChange={value->
                        change(rig.set(joint,frame,angles.toMutableList().apply{set(axis,value.toDouble())}))
                    })
            }
            Row(Modifier.horizontalScroll(rememberScrollState())){
                if(!keyed)TextButton(enabled=enabled,onClick={change(rig.set(joint,frame,angles))}){Text("Key this angle")}
                else TextButton(enabled=enabled,onClick={
                    change(rig.copy(keys=rig.keys.filterNot{it.joint==joint&&it.frame==frame}))
                }){Text("Remove key")}
                TextButton(enabled=enabled,onClick={change(rig.set(joint,frame,listOf(0.0,0.0,0.0)))}){Text("Key rest pose")}
                TextButton(enabled=enabled&&track.isNotEmpty(),onClick={
                    change(rig.copy(keys=rig.keys.filterNot{it.joint==joint}))
                }){Text("Clear pivot-"+joint)}
            }
            if(keyed&&phaseChoices.isNotEmpty()&&bindAction!=null)TextButton(enabled=enabled,onClick={phasePicker=true}){Text("Schedule this key at a Motion event")}
            Row(verticalAlignment=Alignment.CenterVertically){
                Checkbox(rig.smooth,{change(rig.copy(smooth=it))},enabled=enabled)
                Text("Ease all joint curves")
            }
            Text("Starts at rest unless the opening frame is keyed. Holds the last angle through the cut. Uses the unlit texture and a coverage pattern for partial opacity, not engine lighting.",style=MaterialTheme.typography.bodySmall)
        }
    }
    if(rig.keys.any{it.frame>=frames})TextButton(enabled=enabled,onClick={
        change(rig.copy(keys=rig.keys.filter{it.frame<frames}))
    }){Text("Remove joint keys outside the shortened shot")}
    if(phasePicker)AlertDialog(onDismissRequest={phasePicker=false},title={Text("Schedule existing joint action")},
        text={Column{
            Text("Choose an exact authored event time. The current pivot angles and every other key stay unchanged.")
            androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max=330.dp)){
                items(phaseChoices.size){i->val event=phaseChoices[i]
                    TextButton(enabled=enabled&&keyed,onClick={track.singleOrNull{it.frame==frame}?.let{bindAction?.invoke(it,event)};phasePicker=false}){
                        Text(event.target+" · "+event.event+" · "+event.numerator+"/"+event.denominator+" · frame "+(event.frame(frames)+1))
                    }
                }
            }
        }},confirmButton={TextButton(onClick={phasePicker=false}){Text("Cancel")}})
    if(choose)AlertDialog(onDismissRequest={choose=false},title={Text("Choose a pivot")},
        text={
            val counts=remember(rig){rig.keys.groupingBy{it.joint}.eachCount()}
            androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max=330.dp)){
                items(rig.joints){index->
                    TextButton(enabled=enabled,onClick={joint=index;choose=false}){
                        Text("pivot-"+index+(if(index==0)" · root" else "")+" · "+(counts[index]?:0)+" keys")
                    }
                }
            }
        },confirmButton={TextButton(onClick={choose=false}){Text("Close")}})
}
