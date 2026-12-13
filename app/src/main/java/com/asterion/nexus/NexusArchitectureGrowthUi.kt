package com.asterion.nexus

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject

@Composable
internal fun NexusArchitectureGrowthUi(profile:String){
    val c=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    var parent by remember(profile){mutableStateOf<JSONObject?>(null)}
    var retained by remember(profile){mutableStateOf(false)}
    var selected by remember(profile){mutableStateOf<JSONObject?>(null)}
    var expanded by remember(profile){mutableStateOf(false)}
    var edges by remember(profile){mutableStateOf(emptyList<NexusArchitectureEvolution.Edge>())}
    var edge by remember(profile){mutableStateOf<NexusArchitectureEvolution.Edge?>(null)}
    var mirrors by remember(profile){mutableStateOf(emptyList<NexusArchitectureEvolution.Edge>())}
    var matchResponse by remember(profile){mutableStateOf(false)}
    var replace by remember(profile){mutableStateOf(false)}
    var width by remember(profile){mutableStateOf("64")}
    var depth by remember(profile){mutableStateOf("1")}
    var heads by remember(profile){mutableStateOf("0")}
    var spatialKernel by remember(profile){mutableStateOf("3")}
    var message by remember(profile){mutableStateOf("")}
    var busy by remember(profile){mutableStateOf(false)}
    var menu by remember(profile){mutableStateOf(false)}
    LaunchedEffect(profile){
        retained=withContext(Dispatchers.IO){NexusIntegratedExecutables.hasRetainedState(c,profile)}
        selected=withContext(Dispatchers.IO){NexusIntegratedExecutables.expansion(c,profile)}
        try{
            val source=withContext(Dispatchers.IO){NexusCreatorTraining.architectureSource(c,profile)}
            parent=source;edges=NexusArchitectureEvolution.edges(source)
            edge=edges.firstOrNull();edge?.let{width=it.channels.toString();spatialKernel=if(it.rank==4&&minOf(it.spatialWidth,it.spatialHeight)==1)"1" else "3"}
        }catch(cancel:CancellationException){throw cancel}
        catch(_:Exception){parent=null}
    }
    if(parent==null){
        if(retained)Text("If the original learning journal is unavailable, the next approved learning run can recover embedded weights. It retains their provenance and starts new optimizer history.",style=MaterialTheme.typography.bodySmall)
        return
    }
    TextButton(onClick={expanded=!expanded}){Text(if(selected==null)"Extend learned capacity" else "Capacity extension selected")}
    if(!expanded)return
    Text("Add a trainable residual branch while retaining existing parameters. The selected width, depth and attention must fit the native resource grant. A learned successor requires independent qualification before activation.")
    selected?.let{Text("${it.getLong("parametersAdded")} additional parameters · ${it.getString("description")}")}
    Box{
        TextButton(onClick={menu=true},enabled=!busy){Text(edge?.label?:"No eligible learned feature edge")}
        DropdownMenu(expanded=menu,onDismissRequest={menu=false},modifier=Modifier.heightIn(max=300.dp)){
            for(item in edges)DropdownMenuItem(text={Text(item.label+" · "+item.id)},onClick={
                edge=item;replace=false;matchResponse=false;width=item.channels.toString();heads="0";mirrors=emptyList();menu=false
                spatialKernel=if(item.rank==4&&minOf(item.spatialWidth,item.spatialHeight)==1)"1" else "3"
            })
        }
    }
    OutlinedTextField(width,{width=it},label={Text("Branch width")},singleLine=true,enabled=!busy)
    OutlinedTextField(depth,{depth=it},label={Text("Layers")},singleLine=true,enabled=!busy)
    if(edge?.rank==4)OutlinedTextField(spatialKernel,{spatialKernel=it},label={Text("Spatial kernel · positive odd size")},singleLine=true,enabled=!busy)
    else OutlinedTextField(heads,{heads=it},label={Text("Attention heads · 0 disables attention")},singleLine=true,enabled=!busy)
    val current=edge
    if(current!=null){
        val nonlinear=setOf("silu","relu","softplus","sigmoid","tanh")
        if(current.operator in nonlinear){
            Row{
                Checkbox(replace,{replace=it;matchResponse=false;mirrors=emptyList()},enabled=!busy)
                Text("Replace the "+current.operator+" representation")
            }
            if(replace&&current.operator in setOf("silu","relu","softplus","sigmoid","tanh")){
                Row{
                    Checkbox(matchResponse,{matchResponse=it},enabled=!busy)
                    Text("Match the old activation on this teaching graph during migration")
                }
                Text("Adds 0.1 × mean squared response error on approved examples. Uses the current input and the original pointwise function. Extra reads and gradients count against this job. Shared mirrors receive the trained weights.")
            }
            if(replace)Text("This removes the old activation. A new trainable bottleneck uses its input and supplies all downstream consumers. Behavior changes immediately. Keep the current edition until independent preservation and improvement checks pass.")
        }
        val available=NexusArchitectureEvolution.mirrorEdges(checkNotNull(parent),current).filter{!replace||it.operator in nonlinear}
        if(available.isNotEmpty()){
            Text("Shared graph connections use the same trained branch. Select at most one matching edge in each graph. Shared visual encoders and decoders must include every corresponding teaching path; native admission checks the complete production layout.")
            for(item in available){
                Row{
                    Checkbox(item in mirrors,onCheckedChange={on->
                        mirrors=mirrors.filter{it.graph!=item.graph}+if(on)listOf(item)else emptyList()
                    },enabled=!busy)
                    Text(item.label+" · "+item.id)
                }
            }
        }
    }
    Button(enabled=!busy&&current!=null,onClick={scope.launch{
        busy=true;message=""
        try{
            withContext(Dispatchers.IO){NexusArchitectureEvolution.select(c,profile,checkNotNull(parent),checkNotNull(current),
                width.toInt(),depth.toInt(),heads.toInt(),mirrors,spatialKernel.toInt(),replace,matchResponse)}
            selected=withContext(Dispatchers.IO){NexusIntegratedExecutables.expansion(c,profile)}
            message="The constructed extension will be enrolled with the next approved originals."
        }catch(cancel:CancellationException){throw cancel}
        catch(problem:Exception){message=problem.message?:"The extension could not be admitted"}
        finally{busy=false}
    }}){Text("Use architecture for next learning run")}
    if(selected!=null)TextButton(enabled=!busy,onClick={scope.launch{
        try{withContext(Dispatchers.IO){NexusIntegratedExecutables.selectExpansion(c,profile,null)};selected=null}
        catch(cancel:CancellationException){throw cancel}
        catch(problem:Exception){message=problem.message?:"Selection cannot change during learning"}
    }}){Text("Clear selected extension")}
    if(message.isNotEmpty())Text(message)
}
