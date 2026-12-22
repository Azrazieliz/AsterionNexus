package com.asterion.nexus

import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.*
import org.json.JSONObject

/** Opening the ordinary screen does not grant anything. Only a selected
 * Knowledge file can supply the task, and Run is a separate user action. */
@Composable
internal fun NexusSignedCreatorScreen(activity:NexusKnowledgeCreationActivity,pin:NexusPrivateReviewSource.Binding,
                                      project:String){
    val app=activity.applicationContext
    val owner=LocalLifecycleOwner.current.lifecycle
    val scope=rememberCoroutineScope()
    val staged=remember(pin,project){AtomicReference<NexusSignedCreatorTask.Ready?>(null)}
    val pending=remember(pin,project){AtomicReference<NexusSignedCreatorTask.Ready?>(null)}
    var chosen by remember(pin,project){mutableStateOf<NexusSignedCreatorTask.Ready?>(null)}
    var active by remember(pin,project){mutableStateOf<CancellationSignal?>(null)}
    var status by remember(pin,project){mutableStateOf("")}
    // An immutable result address may survive activity recreation. Never
    // restore an approval, carrier snapshot, or pending Run from saved state.
    var saved by rememberSaveable(pin.sha,project){mutableStateOf<String?>(null)}
    val running by rememberUpdatedState(active)
    DisposableEffect(pin,project){
        onDispose{
            running?.cancel()
            runCatching{staged.getAndSet(null)?.close()}
            runCatching{pending.getAndSet(null)?.close()}
        }
    }
    fun select(read:(CancellationSignal)->NexusSignedCreatorTask.Ready){
        if(active==null){
            chosen=null
            runCatching{staged.getAndSet(null)?.close()}
            val signal=CancellationSignal()
            active=signal;status="Checking the exact saved Knowledge and its approval…"
            scope.launch{
                try{
                    val next=withContext(Dispatchers.IO){
                        read(signal).also{pending.set(it)}
                    }
                    signal.throwIfCanceled()
                    check(pending.compareAndSet(next,null))
                    runCatching{staged.getAndSet(next)?.close()}
                    chosen=next;status="Approved task selected."
                }catch(stop:CancellationException){signal.cancel();throw stop}
                catch(_:LinkageError){status="Creator needs the matching installed native runtime."}
                catch(_:Exception){status=if(signal.isCanceled)"Stopped." else
                    "This file has no current approved Creator task for this edition and project, or its exact bytes could not be opened."}
                finally{
                    runCatching{pending.getAndSet(null)?.close()}
                    if(active===signal)active=null
                }
            }
        }
    }

    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)select{signal->NexusSignedCreatorTask.prepare(app,pin,project,uri,signal)}
    }

    Surface(Modifier.fillMaxSize()){
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp)){
            TextButton(onClick={activity.finish()}){Text("‹  Back")}
            Text("Create Knowledge",style=MaterialTheme.typography.headlineSmall)
            Text(NexusSignedCreatorTask.outputs.filterNot{it=="K06"}.joinToString(" · "){
                NexusInitialBaselines.profiles.getValue(it)
            },style=MaterialTheme.typography.bodyMedium)
            Text("Choose a Knowledge file. Its approved task sets what to create and supplies the originals.")
            NexusApprovedCarrierPicker(active==null,project,NexusSignedCreatorTask.carriers){choice->
                select{signal->NexusSignedCreatorTask.prepare(app,pin,project,choice,signal)}
            }
            TextButton(enabled=active==null,onClick={
                try{picker.launch(arrayOf(NexusAsterionPackage.MIME,"application/octet-stream"))}
                catch(_:android.content.ActivityNotFoundException){status="The file picker could not be opened."}
            }){Text("Open another Knowledge file")}
            chosen?.let{Text(it.summary(),style=MaterialTheme.typography.bodyMedium)}
            Button(enabled=chosen!=null&&active==null,onClick={
                val exact=chosen?:return@Button
                if(active!=null||!owner.currentState.isAtLeast(Lifecycle.State.RESUMED))return@Button
                val signal=CancellationSignal()
                active=signal;status="Opening the exact Creator task…"
                scope.launch{
                    try{
                        val result=withContext(Dispatchers.IO){
                            exact.run(app,signal){step->
                                scope.launch{if(active===signal&&!signal.isCanceled)status=step}
                            }
                        }
                        saved=JSONObject().put("namespace",result.id).put("sha256",result.sha)
                            .put("revision",result.revision).put("key",result.key).toString()
                        status="Private Knowledge saved. It has not been published or quality-qualified."
                    }catch(stop:CancellationException){signal.cancel();throw stop}
                    catch(_:LinkageError){status="Creator needs the matching installed native runtime."}
                    catch(_:Exception){status=if(signal.isCanceled)"Stopped. Completed work was kept." else
                        "This exact Creator task could not finish. Check its approval, originals and available space."}
                    finally{if(active===signal)active=null}
                }
            }){Text("Generate")}
            if(active!=null)TextButton(onClick={active?.cancel()}){Text("Stop")}
            if(status.isNotBlank())Text(status)
            saved?.let{token->
                TextButton(enabled=active==null,onClick={
                    scope.launch{
                        try{
                            val next=readResultWindow{
                                val key=JSONObject(token)
                                val row=NexusKnowledgeFiles.resolve(app,key.getString("namespace"),key.getString("sha256"))
                                val ref=NexusResultIndex.knowledge(row)
                                require(ref.key==key.getString("key")&&ref.revision==key.getString("revision")&&
                                    ref.project.orEmpty()==project&&row.getString("producerSha256")==pin.sha&&
                                    row.has("signedCreator"))
                                NexusResultIndex.resolve(app,ref)
                                NexusKnowledgeFiles.opening(activity,row).putExtra("project",ref.project)
                            }
                            if(owner.currentState.isAtLeast(Lifecycle.State.RESUMED))activity.startActivity(next)
                        }catch(stop:CancellationException){throw stop}
                        catch(_:Exception){status="Could not reopen the exact saved Knowledge. No other revision was opened."}
                    }
                }){Text("Open saved Knowledge")}
            }
            TextButton(enabled=active==null,onClick={
                activity.startActivity(NexusExecutableResultsActivity.knowledgeHistory(activity,project))
            }){Text("Saved Knowledge")}
            TextButton(enabled=active==null,onClick={
                activity.startActivity(NexusFirstFilesActivity.firstCharacter(activity))
            }){Text("Character")}
        }
    }
}
