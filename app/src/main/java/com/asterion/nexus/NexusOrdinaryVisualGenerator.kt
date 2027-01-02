package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** An ordinary task may reopen a previously approved general edition. A
 * missing first E01/E02 edition can enroll the already authorized neutral
 * default; that work remains independent of the pending creative request.
 * It never admits selected Knowledge, a private trial, or a numerical
 * checkpoint as a general producer. */
internal object NexusOrdinaryVisualEdition {
    val profiles=setOf("E01","E02","E03","E04")
    class Unavailable(val missing:Boolean,cause:Throwable?=null,message:String?=null):IllegalStateException(
        message?:if(missing)"No approved edition is ready for this tool. Your Knowledge was not run."
        else "This tool’s approved edition could not be opened. Your Knowledge was not run.",cause)
    fun open(c:Context,profile:String,signal:CancellationSignal):NexusPrivateReviewSource.Binding{
        require(profile in profiles)
        val ready=try{
            NexusIntegratedExecutables.reopenSavedGeneralEdition(c,profile,signal)
                ?.also{revision->
                    require(!revision.candidate&&revision.binding.kind=="integrated"&&revision.binding.profile==profile)
                    NexusMeasuredProduction.current(c,revision.binding,null)
                }
        }catch(cancel:CancellationException){throw cancel}
        catch(failure:Exception){signal.throwIfCanceled();throw Unavailable(false,failure)}
        catch(failure:LinkageError){signal.throwIfCanceled();throw Unavailable(false,failure)}
        signal.throwIfCanceled()
        ready?.binding?.let{return it}
        if(profile in setOf("E01","E02")){
            // Enroll once through the same retained automatic course used by
            // charging-and-idle preparation. An explicitly paused/disabled,
            // approved Library, or already enrolled study takes precedence.
            // This does not read personal media or authorize a private edition.
            try{NexusInitialVisualCourse.requestInitial(c,profile,signal)}
            catch(cancel:CancellationException){throw cancel}
            catch(failure:Exception){signal.throwIfCanceled();throw Unavailable(true,failure,"No approved edition is ready. Initial source preparation could not be enrolled: ${failure.message.orEmpty()}")}
            catch(failure:LinkageError){signal.throwIfCanceled();throw Unavailable(true,failure,"No approved edition is ready. Initial native runtime unavailable.")}
            signal.throwIfCanceled()
            val row=NexusSelfTraining.status(c,profile)
            if(row!=null)throw Unavailable(true,message="No approved edition is ready. ${row.optString("message")} Your Knowledge was not run.")
            if(NexusInitialVisualCourse.sourceScheduled(c,profile))throw Unavailable(true,message="No approved edition is ready. An approved Library course owns its first acquisition. Your Knowledge was not run.")
        }
        throw Unavailable(true)
    }
}

@Composable
internal fun NexusOrdinaryVisualGenerator(activity:Activity,profile:String,project:String?,idle:Boolean) {
    val scope=project.orEmpty()
    require(profile in NexusOrdinaryVisualEdition.profiles)
    if(profile in setOf("E01","E02")){NexusArtworkStudio(activity,project,idle,profile);return}
    if(profile=="E03"){NexusGeometryStudio(activity,project,idle);return}
    if(profile=="E04"){NexusAnimationStudio(activity,project,idle);return}

}

/** Show actual compatible retained references in the generator. Like the
 * established picker, a row is an identity hint, not a signature/admission. */
@Composable
internal fun NexusInlineVisualKnowledge(enabled:Boolean,project:String,profiles:Set<String>,
                                         selectionOnly:Boolean=false,select:(NexusSignedCarrierStage.RetainedChoice)->Unit){
    val app=LocalContext.current.applicationContext
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var epoch by remember(project,profiles){mutableIntStateOf(0)}
    var retained by remember(project,profiles){mutableStateOf<NexusSignedCarrierStage.RetainedList?>(null)}
    var unavailable by remember(project,profiles){mutableStateOf(false)}
    val signal=remember(project,profiles,epoch){CancellationSignal()}
    DisposableEffect(lifecycle,signal){
        val observer=LifecycleEventObserver{_,event->when(event){
            Lifecycle.Event.ON_RESUME->if(signal.isCanceled)epoch++
            Lifecycle.Event.ON_PAUSE->signal.cancel()
            else->Unit
        }}
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer);signal.cancel()}
    }
    LaunchedEffect(app,signal){
        try{
            val checked=withContext(Dispatchers.IO){NexusSignedCarrierStage.choices(app,project,profiles,signal)}
            if(!signal.isCanceled){retained=checked;unavailable=false}
        }catch(cancel:CancellationException){throw cancel}
        catch(_:Exception){if(!signal.isCanceled){retained=null;unavailable=true}}
        catch(_:LinkageError){if(!signal.isCanceled){retained=null;unavailable=true}}
    }
    val current=retained
    when{
        unavailable->Text("Saved Knowledge could not be read. You can still choose an exact file from storage.")
        current==null->Text("Checking saved Knowledge…",style=MaterialTheme.typography.bodySmall)
        current.rows.isEmpty()->Text("No compatible saved Knowledge here. Choose a signed file from storage.",
            style=MaterialTheme.typography.bodySmall)
        else->{
            current.rows.take(4).forEach{row->
                TextButton(enabled=enabled,modifier=Modifier.fillMaxWidth(),onClick={select(row)}){
                    Column(Modifier.fillMaxWidth()){
                        Text(row.label)
                        Text((if(selectionOnly)"Select · " else "Create with this file · ")+row.pin.profile+" · revision "+row.pin.revision.take(12),
                            style=MaterialTheme.typography.bodySmall)
                    }
                }
            }
            if(current.rows.size>4)NexusApprovedCarrierPicker(enabled,project,profiles,startsCreation=!selectionOnly,select=select)
        }
    }
    if(current!=null&&current.unavailable>0)Text("Some saved files could not be checked.",
        style=MaterialTheme.typography.bodySmall)
}

@Composable
internal fun NexusOrdinaryEditionRecovery(context:Context,blocked:NexusOrdinaryVisualEdition.Unavailable?,
                                           enabled:Boolean,retry:()->Unit){
    if(blocked==null)return
    if(!blocked.missing){
        TextButton(enabled=enabled,onClick=retry){Text("Retry this edition check")}
        return
    }
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var returned by remember(blocked){mutableStateOf(false)}
    var restoreFailed by remember(blocked){mutableStateOf(false)}
    var resumed by remember(lifecycle){mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))}
    val latestRetry by rememberUpdatedState(retry)
    val restore=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){returned=true}
    DisposableEffect(lifecycle){
        val observer=LifecycleEventObserver{_,_->resumed=lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)}
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer)}
    }
    // Returning only rechecks the exact earlier selection, and never generates.
    LaunchedEffect(returned,resumed,enabled){
        if(returned&&resumed&&enabled){returned=false;latestRetry()}
    }
    TextButton(enabled=enabled,onClick={
        restoreFailed=false
        try{restore.launch(Intent(context,NexusExecutablePackActivity::class.java))}
        catch(_:android.content.ActivityNotFoundException){restoreFailed=true}
    }){Text("Restore an approved edition")}
    if(restoreFailed)Text("The approved edition restore screen is not available.")
}
