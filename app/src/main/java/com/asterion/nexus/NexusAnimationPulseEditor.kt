package com.asterion.nexus

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.unit.dp
import kotlin.math.roundToInt

/** Only the selected shot receives a performance link. Cutting or
 * reordering footage leaves cue timing in sequence coordinates. */
@Composable internal fun AnimationPulseEditor(take:E04Take,index:Int,layer:E04Layer,enabled:Boolean,edit:(E04Layer)->Unit){
    val link=layer.pulse
    if(take.cues.isEmpty()&&link==null)return
    var show by remember{mutableStateOf(false)}
    TextButton(enabled=enabled,onClick={show=!show}){
        Text(if(show)"Close cue response" else link?.let{"Cue response · "+it.channel}?:"Respond to a sound cue")
    }
    if(!show)return
    val first=take.shots.take(index).sumOf{it.frames.toLong()}
    val frames=take.shots[index].frames
    val total=take.shots.sumOf{it.frames.toLong()}
    val rate=take.mixRate
    val available=remember(take.cues,first,frames,total,take.fps){
        if(total !in 1..Int.MAX_VALUE.toLong()||first<0||frames<1||take.fps !in 1..65535)emptyList()
        else take.cues.filter{cue->
            runCatching{
                val placement=cue.place(total.toInt(),take.fps,rate)
                E04Pulse(cue.id,"opacity",100).overlap(placement,first.toInt(),frames,take.fps,rate)
            }.getOrDefault(false)
        }
    }
    Text("Drive a hinged part or a light from one cue’s actual loudness after fades and gain. This is not phoneme matching or acting. The silent picture draft still uses the cue.")
    if(available.isEmpty())Text("Place a valid cue across this shot first.")
    LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
        items(available,key={it.id}){cue->
            FilterChip(link?.cue==cue.id,{
                val gesture=link?.copy(cue=cue.id)?:if(layer.joint==null)E04Pulse(cue.id,"opacity",100)
                    else E04Pulse(cue.id,"hinge",12)
                edit(layer.copy(pulse=gesture))
            },label={Text(cue.role+" · frame "+cue.frame+" · "+cue.sound.sha.take(7))},enabled=enabled)
        }
    }
    if(link==null)return
    if(available.none{it.id==link.cue})Text("The selected cue no longer overlaps this shot.",color=MaterialTheme.colorScheme.error)
    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
        FilterChip(link.channel=="hinge",{
            if(link.channel!="hinge")edit(layer.copy(pulse=link.copy(channel="hinge",amount=12)))
        },enabled=enabled&&layer.joint!=null,label={Text("Hinge")})
        FilterChip(link.channel=="opacity",{
            if(link.channel!="opacity")edit(layer.copy(pulse=link.copy(channel="opacity",amount=100)))
        },enabled=enabled,label={Text("Opacity")})
    }
    if(link.channel=="hinge"){
        Text("Additional turn at full response · "+link.amount+"°")
        Slider(link.amount.toFloat(),{angle->
            val degrees=angle.roundToInt()
            if(degrees!=0)edit(layer.copy(pulse=link.copy(amount=degrees)))
        },valueRange=-180f..180f,enabled=enabled)
    }else{
        Text("Dim by "+link.amount+"% in silence. Full response restores keyed opacity.")
        Slider(link.amount.toFloat(),{edit(layer.copy(pulse=link.copy(amount=it.roundToInt())))},
            valueRange=1f..100f,enabled=enabled)
    }
    Text("Full response at "+link.reference+"‰ RMS. Raise it to reduce sensitivity.")
    Slider(link.reference.toFloat(),{edit(layer.copy(pulse=link.copy(reference=it.roundToInt())))},
        valueRange=1f..1000f,enabled=enabled)
    TextButton(enabled=enabled,onClick={edit(layer.copy(pulse=null))}){Text("Unlink cue response")}
}
