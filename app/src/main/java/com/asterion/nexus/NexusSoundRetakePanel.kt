package com.asterion.nexus

import android.os.CancellationSignal
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*

@Composable internal fun NexusSoundRetakePanel(first:NexusIntegratedResults.Saved,second:NexusIntegratedResults.Saved,
    lockedTarget:Int?=null,allowEdit:Boolean=true,busyChanged:(Boolean)->Unit={}){
    if(first.project==null||first.project!=second.project||first.producer!=second.producer||
        first.profile!="E05"||second.profile!="E05"||first.mime!="audio/wav"||second.mime!="audio/wav")return
    val context=LocalContext.current
    val c=context.applicationContext
    val scope=rememberCoroutineScope()
    var expanded by remember(first,second){mutableStateOf(false)}
    TextButton(enabled=allowEdit,onClick={expanded=!expanded}){
        Text(if(expanded)"Close section edit" else "Replace one score section in A with a section from B")
    }
    if(!expanded)return
    val token=remember(first,second){CancellationSignal()}
    var verified by remember(token){mutableStateOf<Pair<NexusSoundRetake.Take,NexusSoundRetake.Take>?>(null)}
    var message by remember(token){mutableStateOf("")}
    var result by remember(token){mutableStateOf<NexusIntegratedResults.Saved?>(null)}
    var target by remember(token,lockedTarget){mutableIntStateOf(lockedTarget?:0)}
    var source by remember(token){mutableIntStateOf(0)}
    var writing by remember(token){mutableStateOf<CancellationSignal?>(null)}
    DisposableEffect(token){onDispose{token.cancel();writing?.cancel();busyChanged(false)}}
    LaunchedEffect(token){
        try{
            verified=runInterruptible(Dispatchers.IO){NexusSoundRetake.open(c,first,second,token)}.also{
                require(lockedTarget==null||lockedTarget in 0 until it.first.grid.lastIndex)
            }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){message="Use retained arrangements with the same general edition, project, score timing and Knowledge."}
        catch(_:LinkageError){message="The native Sound runtime is unavailable."}
    }
    val pair=verified
    if(pair==null){if(message.isBlank())LinearProgressIndicator(Modifier.fillMaxWidth())else Text(message);return}
    val (base,donor)=pair
    @Composable fun select(label:String,value:Int,count:Int,change:(Int)->Unit){
        Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
            TextButton(enabled=allowEdit&&writing==null&&value>0,onClick={change(value-1)}){Text("Previous")}
            Text("$label ${value+1} / $count",Modifier.padding(top=13.dp))
            TextButton(enabled=allowEdit&&writing==null&&value+1<count,onClick={change(value+1)}){Text("Next")}
        }
    }
    if(lockedTarget==null)select("A section",target,base.grid.lastIndex){target=it}
    else Text("Requested section ${lockedTarget+1} of ${base.grid.lastIndex}")
    select("B section",source,donor.grid.lastIndex){source=it}
    val fits=NexusSoundRetake.fits(base,donor,target,source)
    Text(if(fits)"All other samples and the score clock stay unchanged. This is a hard splice. Listen across both joins."
        else "These sections have different sample counts. Choose another replacement.",style=MaterialTheme.typography.bodySmall)
    if(writing==null)OutlinedButton(enabled=allowEdit&&fits,onClick={
        val i=target;val j=source;val signal=CancellationSignal();writing=signal;result=null;busyChanged(true)
        scope.launch{
            try{
                result=runInterruptible(Dispatchers.IO){NexusSoundRetake.render(c,base,donor,i,j,signal){step->
                    scope.launch{if(writing===signal)message=step}
                }}
                message="Saved a separate arrangement. Listen across both joins."
            }catch(e:CancellationException){throw e}
            catch(e:Exception){message=if(signal.isCanceled)"Stopped. Neither original changed." else NexusAudioReadiness.advice(e)?:e.message?:"Could not keep the exact section edit."}
            catch(_:LinkageError){message="The native Sound runtime is unavailable."}
            finally{if(writing===signal){writing=null;busyChanged(false)}}
        }
    }){Text("Keep this section edit")}
    else TextButton(onClick={writing?.cancel()}){Text("Stop section edit")}
    result?.let{saved->
        Button(onClick={context.startActivity(NexusExecutableResultsActivity.focus(context,NexusResultIndex.media(saved)))}){
            Text("Listen to the saved edit or export")
        }
    }
    if(message.isNotBlank())Text(message)
}
