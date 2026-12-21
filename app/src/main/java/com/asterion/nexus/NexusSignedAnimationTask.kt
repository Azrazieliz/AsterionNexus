package com.asterion.nexus

import android.os.CancellationSignal
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*

/** Ordinary Animation selects only owner-accepted, immutable signed tasks.
 * It cannot draft, edit, claim an approval, share a result or pick a new
 * provider. The full sequence runner owns exact dependencies and recovery. */
@Composable internal fun NexusSignedAnimationTask(pin:NexusPrivateReviewSource.Binding,project:String,
                                           open:(NexusDirectorResultOpen.Target)->Unit){
    val app=LocalContext.current.applicationContext
    val owner=LocalLifecycleOwner.current.lifecycle
    val scope=rememberCoroutineScope()
    var after by remember(pin,project){mutableStateOf<String?>(null)}
    var page by remember(pin,project){mutableStateOf<NexusControlAnimation.OrdinaryPage?>(null)}
    var reading by remember(pin,project){mutableStateOf(true)}
    var loadFailed by remember(pin,project){mutableStateOf(false)}
    var revision by remember(pin,project){mutableIntStateOf(0)}
    var selected by remember(pin,project){mutableStateOf<NexusControlAnimation.OrdinaryChoice?>(null)}
    var finished by remember(pin,project){mutableStateOf<NexusDirectorResultOpen.Target?>(null)}
    var shot by remember(pin,project){mutableIntStateOf(0)}
    var status by remember(pin,project){mutableStateOf("")}
    var run by remember(pin,project){mutableStateOf<CancellationSignal?>(null)}
    val active by rememberUpdatedState(run)
    DisposableEffect(pin,project){onDispose{active?.cancel()}}
    LaunchedEffect(pin,project,after,revision){
        reading=true;loadFailed=false;page=null
        try{
            page=withContext(Dispatchers.IO){
                NexusControlAnimation.approvedTasks(app,pin,project,after){ensureActive()}
            }
        }catch(cancel:CancellationException){throw cancel}
        catch(_:Exception){loadFailed=true}
        catch(_:LinkageError){loadFailed=true}
        finally{reading=false}
    }
    val shown=page
    when{
        reading->Text("Checking previously approved animation tasks…")
        loadFailed->Text("The approved task list couldn’t be read. Your original files were not changed.")
        shown?.rows.isNullOrEmpty()->Text(NexusAnimationEntry.SIGNED_TASK_NOTICE)
    }
    if(shown?.damaged==true)Text("Some approvals couldn’t be read. Restore the exact signed task if it’s missing.",
        style=MaterialTheme.typography.bodySmall)
    for(choice in shown?.rows.orEmpty())key(choice.approval){
        OutlinedButton(enabled=run==null,modifier=Modifier.fillMaxWidth(),onClick={
            if(selected!=choice){selected=choice;status="";shot=0;finished=null}
        }){Text((if(selected==choice)"Selected · " else "")+choice.name)}
    }
    if(!reading&&run==null)Row{
        if(after!=null)TextButton(onClick={after=null}){Text("First page")}
        if(shown?.more==true)TextButton(onClick={after=shown.rows.last().approval}){Text("More approved tasks")}
        TextButton(onClick={revision++}){Text("Check again")}
    }
    selected?.let{chosen->
        Column(Modifier.fillMaxWidth().padding(top=8.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
            Text(chosen.name,style=MaterialTheme.typography.titleMedium)
            Text(chosen.workspace+" · "+chosen.shots+" shots · "+chosen.fps+" fps · "+
                if(chosen.timed)"signed soundtrack" else "signed silent cut")
            val result=finished
            if(result!=null){
                Text("Shot "+(shot+1)+" of "+chosen.shots)
                Row{
                    TextButton(enabled=shot>0,onClick={shot--}){Text("Previous shot")}
                    TextButton(enabled=shot+1<chosen.shots,onClick={shot++}){Text("Next shot")}
                }
                key(result,shot){
                    AnimationPlayback(pin,result.plan,shot,true,soundExpected=chosen.timed,expectedSelection=result.selection)
                }
                TextButton(onClick={open(result)}){Text("Open saved animation")}
            }else if(run!=null){
                TextButton(onClick={run?.cancel()}){Text("Stop and keep progress")}
            }else{
                Text("Run uses this exact signed task and Animation edition. It does not approve the output’s quality or grant sharing.",
                    style=MaterialTheme.typography.bodySmall)
                Button(enabled=!reading,onClick={
                    if(run!=null||!owner.currentState.isAtLeast(Lifecycle.State.RESUMED))return@Button
                    val signal=CancellationSignal()
                    run=signal;status="Rechecking the signed plan and its selected originals…"
                    scope.launch{
                        try{
                            val result=withContext(Dispatchers.IO){
                                val exact=NexusControlAnimation.openApprovedTask(app,pin,project,chosen,signal)
                                ensureActive();signal.throwIfCanceled()
                                // This consent is attached only to the exact
                                // choice whose Run the owner just pressed.
                                val id=NexusAnimationSequence.run(app,pin,exact.take,signal,
                                    NexusDirectorReview.gate(pin,exact.take),controlTask=exact){step->
                                    scope.launch{if(run===signal&&!signal.isCanceled)status=step}
                                }
                                check(id==chosen.plan)
                                signal.throwIfCanceled()
                                val retained=NexusIntegratedResults.sequence(app,pin,id)
                                check(retained.take.project==chosen.project&&(retained.take.cues.isNotEmpty()==chosen.timed))
                                NexusDirectorResultOpen.capture(pin,id,retained)
                            }
                            finished=result;shot=0
                            status="Saved the exact animation. Play a shot to check the timing."
                        }catch(cancel:CancellationException){signal.cancel();throw cancel}
                        catch(_:NexusIntegratedExecutables.OrdinaryEditionChanged){
                            status="Animation has a different active edition. Go back and choose a plan approved for it. Earlier results are still in Saved animations."
                        }
                        catch(_:LinkageError){status="This animation needs the matching native runtime."}
                        catch(_:OutOfMemoryError){status="Not enough memory. Close other apps and run the same task again."}
                        catch(_:Exception){
                            status=if(signal.isCanceled)"Stopped. Run the same task to reuse saved progress."
                            else "Couldn’t open or finish this exact task. Check its approved Motion, scene and sound revisions, then retry."
                        }finally{if(run===signal)run=null}
                    }
                }){Text("Run signed task")}
            }
            if(status.isNotBlank())Text(status,style=MaterialTheme.typography.bodySmall)
        }
    }
}
