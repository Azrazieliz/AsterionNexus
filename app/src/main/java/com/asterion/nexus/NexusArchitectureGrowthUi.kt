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
    var parent by remember(profile){mutableStateOf<NexusCreatorTraining.ArchitectureSource?>(null)}
    var retained by remember(profile){mutableStateOf(false)}
    var selected by remember(profile){mutableStateOf<JSONObject?>(null)}
    var expanded by remember(profile){mutableStateOf(false)}
    var edges by remember(profile){mutableStateOf(emptyList<NexusArchitectureEvolution.Edge>())}
    var edge by remember(profile){mutableStateOf<NexusArchitectureEvolution.Edge?>(null)}
    var mirrors by remember(profile){mutableStateOf(emptyList<NexusArchitectureEvolution.Edge>())}
    var matchResponse by remember(profile){mutableStateOf(false)}
    var gated by remember(profile){mutableStateOf(false)}
    var replace by remember(profile){mutableStateOf(false)}
    var adapter by remember(profile){mutableStateOf(false)}
    var optionalSpecialist by remember(profile){mutableStateOf(true)}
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
            val source=withContext(Dispatchers.IO){NexusCreatorTraining.architectureSelectionSource(c,profile)}
            parent=source;edges=NexusArchitectureEvolution.edges(source.request)
            edge=edges.firstOrNull();edge?.let{width=(if(it.matrix!=null)it.maximumRank else it.channels).toString();spatialKernel=if(it.spatial&&it.spatialAxes.minOrNull()==1)"1" else "3"}
        }catch(cancel:CancellationException){throw cancel}
        catch(_:Exception){parent=null}
    }
    if(parent==null){
        if(retained)Text("If the original learning journal is unavailable, the next approved learning run can recover embedded weights. It retains their provenance and starts new optimizer history.",style=MaterialTheme.typography.bodySmall)
        return
    }
    TextButton(onClick={expanded=!expanded}){Text(if(selected==null)"Change learned architecture" else "Successor selected")}
    if(!expanded)return
    Text("Choose a learned branch, replace an activation or reduce a private matrix. Neutral branches learn without changing their existing foundation. Width, depth and attention follow actual resources. A learned successor requires independent qualification before activation.")
    selected?.let{Text("${it.getLong("parametersAdded")} new parameters · ${it.getString("description")}")}
    Box{
        TextButton(onClick={menu=true},enabled=!busy){Text(edge?.label?:"No eligible learned feature edge")}
        DropdownMenu(expanded=menu,onDismissRequest={menu=false},modifier=Modifier.heightIn(max=300.dp)){
            for(item in edges)DropdownMenuItem(text={Text(item.label+" · "+item.id)},onClick={
                edge=item;adapter=false;replace=false;matchResponse=false;gated=false;depth="1";width=(if(item.matrix!=null)item.maximumRank else item.channels).toString();heads="0";mirrors=emptyList();menu=false
                spatialKernel=if(item.spatial&&item.spatialAxes.minOrNull()==1)"1" else "3"
            })
        }
    }
    val factor=edge?.matrix!=null
    OutlinedTextField(width,{width=it},label={Text(if(factor)"Factor rank" else "Branch width")},singleLine=true,enabled=!busy)
    if(!factor)OutlinedTextField(depth,{depth=it},label={Text("Layers")},singleLine=true,enabled=!busy)
    if(edge?.spatial==true)OutlinedTextField(spatialKernel,{spatialKernel=it},label={Text("Spatial kernel · positive odd size")},singleLine=true,enabled=!busy)
    else if(!factor)OutlinedTextField(heads,{heads=it},label={Text("Attention heads · 0 disables attention")},singleLine=true,enabled=!busy)
    val current=edge
    if(current!=null){
        if(factor){
            Text("Two new linear maps replace one private matrix. Rank 1 to ${current.maximumRank} reduces weight and optimizer storage. Both maps learn from new approved evidence. The old map stays in the prior edition.")
            width.toIntOrNull()?.takeIf{it in 1..current.maximumRank}?.let{r->
                val saved=current.channels.toLong()*current.inputChannels-r.toLong()*(current.channels.toLong()+current.inputChannels)
                Text("$saved fewer weights · ${saved*4} fewer FP32 bytes · ${saved*16} fewer dense moment bytes per generation")
            }
        }else{
            Row{
                Checkbox(optionalSpecialist,{optionalSpecialist=it},enabled=!busy&&!replace)
                Text("Make this new residual independently routable for controlled production")
            }
            Row{
                Checkbox(adapter,{on->adapter=on;if(on){gated=false;replace=false;matchResponse=false;depth="1";heads="0";spatialKernel="1";width=maxOf(1,current.channels/4).toString()}},enabled=!busy)
                Text("Learn only a low-rank adapter; preserve existing weights and optimizer history")
            }
            Row{
                Checkbox(gated,{gated=it},enabled=!busy&&!adapter)
                Text("Learn a separate sigmoid gate for each hidden response")
            }
        }
        val nonlinear=setOf("silu","relu","softplus","sigmoid","tanh")
        if(!current.spatial&&current.operator in nonlinear){
            Row{
                Checkbox(replace,{replace=it;matchResponse=false;mirrors=emptyList()},enabled=!busy&&!adapter)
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
        val available=NexusArchitectureEvolution.mirrorEdges(checkNotNull(parent).request,current).filter{!replace||it.operator in nonlinear}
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
                width.toInt(),if(adapter)1 else depth.toInt(),if(adapter)0 else heads.toInt(),mirrors,if(adapter)1 else spatialKernel.toInt(),replace,matchResponse,gated,adapter,optionalSpecialist&&!replace&&!factor)}
            selected=withContext(Dispatchers.IO){NexusIntegratedExecutables.expansion(c,profile)}
            message="The constructed successor will be enrolled with the next approved originals."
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
