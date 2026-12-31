package com.asterion.nexus

import android.content.Intent
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicReference

/** Ordinary Sound and Voice have no prompt editor or editable audio
 * settings. Selecting a file never starts a render or grants use. */
@Composable
internal fun NexusApprovedAudioScreen(activity:NexusArrangementActivity,pin:NexusPrivateReviewSource.Binding,project:String){
    val app=activity.applicationContext
    val owner=LocalLifecycleOwner.current.lifecycle
    val scope=rememberCoroutineScope()
    val staged=remember(pin,project){AtomicReference<NexusApprovedAudioTask.Ready?>(null)}
    val pending=remember(pin,project){AtomicReference<NexusApprovedAudioTask.Ready?>(null)}
    var chosen by remember(pin,project){mutableStateOf<NexusApprovedAudioTask.Ready?>(null)}
    var active by remember(pin,project){mutableStateOf<CancellationSignal?>(null)}
    var status by remember(pin,project){mutableStateOf("")}
    var saved by remember(pin,project){mutableStateOf<NexusIntegratedResults.Saved?>(null)}
    var savedFor by remember(pin,project){mutableStateOf<NexusApprovedAudioTask.Ready?>(null)}
    val running by rememberUpdatedState(active)
    DisposableEffect(pin,project){
        onDispose{
            running?.cancel()
            runCatching{staged.getAndSet(null)?.close()}
            runCatching{pending.getAndSet(null)?.close()}
        }
    }
    fun choose(load:(CancellationSignal)->NexusApprovedAudioTask.Ready){
        if(active==null){
            // A new explicit selection must retire the prior Run choice
            // even if its approval fails. Keep any already saved WAV.
            chosen=null
            runCatching{staged.getAndSet(null)?.close()}
            val signal=CancellationSignal()
            active=signal;status="Checking the selected Knowledge and its exact approval…"
            scope.launch{
                try{
                    val next=withContext(Dispatchers.IO){
                        load(signal).also{pending.set(it)}
                    }
                    signal.throwIfCanceled()
                    check(pending.compareAndSet(next,null))
                    runCatching{staged.getAndSet(next)?.close()}
                    chosen=next;status="Approved task selected."
                }catch(stop:CancellationException){signal.cancel();throw stop}
                catch(_:LinkageError){status="This task needs the matching native runtime."}
                catch(e:Exception){status=if(signal.isCanceled)"Stopped." else e.message?:"This file has no current approval for this exact edition."}
                finally{
                    runCatching{pending.getAndSet(null)?.close()}
                    if(active===signal)active=null
                }
            }
        }
    }

    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)choose{signal->NexusApprovedAudioTask.prepare(app,pin,project,uri,signal)}
    }

    val voice=pin.profile=="E06"
    Surface(Modifier.fillMaxSize()){
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp)){
            TextButton(onClick={activity.finish()}){Text("‹  Workspace")}
            Text(if(voice)"Create voice" else "Create sound",style=MaterialTheme.typography.headlineSmall)
            Text(if(voice)
                "Choose a signed K01 task for this Voice edition. It must bind the words, phrase timing and exact approved vocal evidence."
            else "Choose an Artist for its native musical studio, or reopen a saved signed Sound task.")
            if(!voice)NexusSoundArtistPicker(activity,pin,project,active==null)
            OutlinedButton(enabled=active==null,onClick={
                // TeraBox is an existing scoped SAF root; a new account,
                // copying into Downloads, or a new connection is not required.
                try{picker.launch(arrayOf(NexusAsterionPackage.MIME,"application/octet-stream"))}
                catch(_:android.content.ActivityNotFoundException){status="The file picker could not be opened."}
            }){Text(if(voice)"Choose Knowledge" else "Open signed Sound task")}
            NexusApprovedCarrierPicker(active==null,project,setOf(NexusApprovedAudioTask.carrierProfile(pin.profile))){choice->
                choose{signal->NexusApprovedAudioTask.prepare(app,pin,project,choice,signal)}
            }
            chosen?.let{Text(it.summary(),style=MaterialTheme.typography.bodyMedium)}
            Button(enabled=chosen!=null&&active==null,onClick={
                val exact=chosen?:return@Button
                if(active!=null||!owner.currentState.isAtLeast(Lifecycle.State.RESUMED))return@Button
                val signal=CancellationSignal()
                active=signal;status="Opening the exact task…"
                scope.launch{
                    try{
                        val result=withContext(Dispatchers.IO){
                            exact.run(app,signal){step->
                                scope.launch{if(active===signal&&!signal.isCanceled)status=step}
                            }
                        }
                        signal.throwIfCanceled()
                        saved=result;savedFor=exact;status="WAV saved."
                    }catch(stop:CancellationException){signal.cancel();throw stop}
                    catch(_:LinkageError){status="This task needs the matching native runtime."}
                    catch(e:Exception){status=if(signal.isCanceled)"Stopped. Completed audio work was kept."
                        else NexusAudioReadiness.advice(e)?:e.message?:"This exact audio task could not finish."}
                    finally{if(active===signal)active=null}
                }
            }){Text("Run")}
            if(active!=null)TextButton(onClick={active?.cancel()}){Text("Stop")}
            if(status.isNotBlank())Text(status)
            saved?.let{result->
                Button(onClick={activity.startActivity(NexusExecutableResultsActivity.focus(activity,NexusResultIndex.media(result))) }){
                    Text(if(savedFor===chosen)"Listen to saved WAV" else "Listen to previous saved WAV")
                }
            }
            TextButton(onClick={activity.startActivity(NexusExecutableResultsActivity.intent(activity,pin.profile,project))}){
                Text(if(voice)"Saved Voice performances" else "Saved sounds")
            }
            if(!voice){
                OutlinedButton(enabled=active==null,onClick={NexusSoundEditActivity.open(activity)}){Text("Edit Library recording")}
                OutlinedButton(enabled=active==null,onClick={
                    activity.startActivity(Intent(activity,NexusArrangementActivity::class.java)
                        .setData(NexusPrivateReviewSource.uri(activity,pin)).putExtra("project",project)
                        .putExtra(NexusArrangementActivity.ORIGINAL_ENSEMBLE,true))
                }){Text("Create original song or complete arrangement")}
                OutlinedButton(enabled=active==null,onClick={
                    activity.startActivity(Intent(activity,NexusArrangementActivity::class.java)
                        .setData(NexusPrivateReviewSource.uri(activity,pin)).putExtra("project",project)
                        .putExtra(NexusArrangementActivity.ELAPSED_SOUND,true))
                }){Text("Effects / ambience")}
            }
            if(!voice)TextButton(enabled=active==null,onClick={
                if(!owner.currentState.isAtLeast(Lifecycle.State.RESUMED))return@TextButton
                activity.startActivity(Intent(activity,NexusNativeAsterionActivity::class.java)
                    .setData(NexusPrivateReviewSource.uri(activity,pin)).putExtra("project",project)
                    .putExtra("title","Native Sound studio"))
            }){Text("Native Sound studio")}
            TextButton(enabled=active==null,onClick={
                if(!owner.currentState.isAtLeast(Lifecycle.State.RESUMED))return@TextButton
                activity.startActivity(Intent(activity,NexusArrangementActivity::class.java)
                    .setData(NexusPrivateReviewSource.uri(activity,pin)).putExtra("project",project))
            }){Text(if(voice)"Open Advanced Voice" else "Create sound with optional Methodology")}
        }
    }
}
