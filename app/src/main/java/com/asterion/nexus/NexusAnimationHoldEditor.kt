package com.asterion.nexus

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp

/** Select two independent holders, then mark the two pairs of points
 * on approved source artwork. No model or generated image leaves E04. */
@Composable internal fun AnimationHoldEditor(shot:E04Shot,layer:E04Layer,enabled:Boolean,edit:(E04Layer)->Unit){
    if(layer.role!="prop"||layer.joint!=null)return
    val current=layer.hold
    var open by remember(shot.id,layer.id){mutableStateOf(false)}
    TextButton(enabled=enabled,onClick={open=!open}){
        Text(if(open)"Close two-point hold" else current?.let{"Held · frames "+it.start+" to "+it.end}?:"Hold between two layers")
    }
    if(!open)return
    val candidates=remember(shot.layers,layer.id){shot.layers.filter{it.id!=layer.id&&it.hold==null}}
    val attached=shot.layers.any{it.joint?.parent==layer.id||it.hold?.uses(layer.id)==true}
    if(current==null){
        when{
            shot.focus==layer.id->Text("Aim at one of the holders or a fixed point first.")
            attached->Text("Release the other prop or detach this prop’s child parts first.")
            candidates.size<2->Text("Add two independently moving layers in this shot. Hinged parts can be holders.")
            else->{
                var left by remember{mutableStateOf<String?>(null)}
                var right by remember{mutableStateOf<String?>(null)}
                for(i in 0..1){
                    Text(if(i==0)"Holder A" else "Holder B",style=MaterialTheme.typography.labelLarge)
                    LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        items(candidates,key={it.id}){part->
                            FilterChip(part.id==(if(i==0)left else right),{
                                if(i==0)left=part.id else right=part.id
                            },enabled=enabled&&part.id!=(if(i==0)right else left),label={Text(part.role+" · "+part.id.take(6))})
                        }
                    }
                }
                val a=candidates.firstOrNull{it.id==left}
                val b=candidates.firstOrNull{it.id==right}
                OutlinedButton(enabled=enabled&&a!=null&&b!=null&&a.id!=b.id,onClick={
                    if(a!=null&&b!=null){
                        val center=E04Point(0.5,0.5)
                        edit(layer.copy(hold=E04Hold(
                            E04Contact(a.id,center,E04Point(0.25,0.5)),
                            E04Contact(b.id,center,E04Point(0.75,0.5)),0,shot.frames-1,1.25)))
                    }
                }){Text("Set contact points")}
            }
        }
        return
    }
    TextButton(enabled=enabled,onClick={edit(layer.copy(hold=null))}){Text("Release and restore the free path")}
    var slot by remember(shot.id,layer.id){mutableIntStateOf(0)}
    val active=if(slot<2)current.a else current.b
    val driver=candidates.firstOrNull{it.id==active.source}
    if(driver==null){Text("Missing holder. Release the prop to choose again.");return}
    val onDriver=slot%2==0
    Text("Mark where each holder touches the prop. The two sockets must stay at the same depth and cannot coincide.")
    val tabs=listOf("A · "+current.a.source.take(6),"A · prop","B · "+current.b.source.take(6),"B · prop")
    LazyRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){
        items(tabs.size){i->FilterChip(slot==i,{slot=i},enabled=enabled,label={Text(tabs[i])})}
    }
    val point=if(onDriver)active.socket else active.grip
    var duplicate by remember(slot,current){mutableStateOf(false)}
    AnimationArtPoints(if(onDriver)driver else layer,enabled,edit,point){p->
        if(!onDriver&&p==(if(slot<2)current.b.grip else current.a.grip))duplicate=true
        else{
            val next=if(onDriver)active.copy(socket=p)else active.copy(grip=p)
            edit(layer.copy(hold=if(slot<2)current.copy(a=next)else current.copy(b=next)))
        }
    }
    if(duplicate)Text("Choose a different grip point on the prop.",color=MaterialTheme.colorScheme.error)
    Text("While held, the two points set position, depth, roll and height. Before and after, the free path below applies. Match the approach and release in the draft.")
    var start by remember(current.start){mutableStateOf(current.start.toString())}
    var end by remember(current.end){mutableStateOf(current.end.toString())}
    var factor by remember(current.factor){mutableStateOf(current.factor.toString())}
    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
        OutlinedTextField(start,{start=it},Modifier.weight(1f),singleLine=true,enabled=enabled,label={Text("First frame")})
        OutlinedTextField(end,{end=it},Modifier.weight(1f),singleLine=true,enabled=enabled,label={Text("Last frame")})
    }
    OutlinedTextField(factor,{factor=it},singleLine=true,enabled=enabled,label={Text("Allowed size factor")})
    Text("1 keeps the keyed height. 1.25 permits 80% to 125% of that height. Exceeding the range stops the shot instead of detaching.")
    val a=start.toIntOrNull();val b=end.toIntOrNull();val scale=factor.replace(',','.').toDoubleOrNull()
    val next=if(a!=null&&b!=null&&a>=0&&b in a until shot.frames&&scale!=null&&scale.isFinite()&&scale>=1)
        current.copy(start=a,end=b,factor=scale)else null
    if(next==null)Text("Use frame numbers from 0 to "+(shot.frames-1)+" and a factor of at least 1.",color=MaterialTheme.colorScheme.error)
    TextButton(enabled=enabled&&next!=null&&next!=current,onClick={if(next!=null)edit(layer.copy(hold=next))}){Text("Apply timing and size")}
}
