package com.asterion.nexus

import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicReference

/** Ordinary file-to-Animation Run. Reading a TeraBox or SAF document never
 * starts Animation, creates an approval, or opens Advanced automatically. */
private data class NexusSelectedE04File(val pin:NexusPrivateReviewSource.Binding,val task:NexusSignedE04File.Ready)

@Composable
internal fun NexusSignedE04FileView(pin:NexusPrivateReviewSource.Binding?,project:String,
                                    open:(NexusDirectorResultOpen.Target)->Unit,ordinaryInline:Boolean=false,
                                    hostIdle:Boolean=true){
    require(pin!=null||ordinaryInline)
    val context=LocalContext.current
    val app=context.applicationContext
    val owner=LocalLifecycleOwner.current.lifecycle
    val scope=rememberCoroutineScope()
    val staged=remember(pin,project){AtomicReference<NexusSignedE04File.Ready?>(null)}
    val pending=remember(pin,project){AtomicReference<NexusSignedE04File.Ready?>(null)}
    var selected by remember(pin,project){mutableStateOf<NexusSelectedE04File?>(null)}
    var busy by remember(pin,project){mutableStateOf<CancellationSignal?>(null)}
    var picking by rememberSaveable(pin?.sha,project){mutableStateOf(false)}
    var pendingUri by remember(pin,project){mutableStateOf<Uri?>(null)}
    var resumed by remember(owner){mutableStateOf(owner.currentState.isAtLeast(Lifecycle.State.RESUMED))}
    var blocked by remember(pin,project){mutableStateOf<NexusOrdinaryVisualEdition.Unavailable?>(null)}
    var ordinarySelection by remember(pin,project){
        mutableStateOf<((NexusPrivateReviewSource.Binding,CancellationSignal)->NexusSignedE04File.Ready)?>(null)
    }
    // Only the finished receipt address survives activity recreation or a
    // change of tab. A staged Knowledge file and its approval never do.
    var saved by rememberSaveable(pin?.sha,project){mutableStateOf<String?>(null)}
    var savedReceiver by rememberSaveable(pin?.sha,project){mutableStateOf<String?>(null)}
    var status by remember(pin,project){mutableStateOf("")}
    val running by rememberUpdatedState(busy)
    DisposableEffect(pin,project,owner){
        val observer=LifecycleEventObserver{_,event->when(event){
            Lifecycle.Event.ON_RESUME->resumed=true
            Lifecycle.Event.ON_PAUSE->{resumed=false;running?.cancel()}
            else->Unit
        }}
        owner.addObserver(observer)
        onDispose{
            owner.removeObserver(observer)
            running?.cancel()
            runCatching{staged.getAndSet(null)?.close()}
            runCatching{pending.getAndSet(null)?.close()}
        }
    }
    fun choose(load:(NexusPrivateReviewSource.Binding,CancellationSignal)->NexusSignedE04File.Ready){
        if(busy==null&&hostIdle&&owner.currentState.isAtLeast(Lifecycle.State.RESUMED)){
            if(ordinaryInline)ordinarySelection=load
            blocked=null
            // Selecting a different file clears the old run permission; a
            // previously saved result is a separate, still-openable receipt.
            selected=null
            runCatching{staged.getAndSet(null)?.close()}
            val signal=CancellationSignal()
            busy=signal;status="Checking the signed shot plan and approvals…"
            scope.launch{
                try{
                    val ready=withContext(Dispatchers.IO){
                        val exact=pin?:NexusOrdinaryVisualEdition.open(app,"E04",signal)
                        NexusSelectedE04File(exact,load(exact,signal).also{pending.set(it)})
                    }
                    signal.throwIfCanceled()
                    if(owner.currentState.isAtLeast(Lifecycle.State.RESUMED)){
                        check(pending.compareAndSet(ready.task,null))
                        runCatching{staged.getAndSet(ready.task)?.close()}
                        selected=ready;ordinarySelection=null
                        status="Approved Animation task selected."
                    }
                }catch(stop:CancellationException){signal.cancel();throw stop}
                catch(e:NexusOrdinaryVisualEdition.Unavailable){blocked=e;status=e.message.orEmpty()}
                catch(_:LinkageError){status="This task needs the matching native runtime."}
                catch(e:Exception){status=if(signal.isCanceled)"Stopped." else e.message?:"No current approval was found for this exact Animation file."}
                finally{
                    runCatching{pending.getAndSet(null)?.close()}
                    if(busy===signal)busy=null
                }
            }
        }
    }
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        val requested=picking
        picking=false
        if(requested)pendingUri=uri
    }
    LaunchedEffect(pendingUri,resumed,busy==null,hostIdle){
        val uri=pendingUri?:return@LaunchedEffect
        if(!resumed||busy!=null||!hostIdle||!owner.currentState.isAtLeast(Lifecycle.State.RESUMED))return@LaunchedEffect
        pendingUri=null
        choose{exact,signal->NexusSignedE04File.prepare(app,exact,project,uri,signal)}
    }
    val idle=busy==null&&!picking&&hostIdle
    Text("Choose signed Knowledge with the shots, frame timing and exact scene or sound inputs. A Motion reference alone cannot run.")
    val chooseSaved:(NexusSignedCarrierStage.RetainedChoice)->Unit={choice->
        choose{exact,signal->NexusSignedE04File.prepare(app,exact,project,choice,signal)}
    }
    if(ordinaryInline)NexusInlineVisualKnowledge(idle,project,NexusSignedE04Contract.profiles,chooseSaved)
    else NexusApprovedCarrierPicker(idle,project,NexusSignedE04Contract.profiles,chooseSaved)
    OutlinedButton(enabled=idle,onClick={
        if(!idle||!owner.currentState.isAtLeast(Lifecycle.State.RESUMED))return@OutlinedButton
        picking=true
        try{picker.launch(arrayOf(NexusAsterionPackage.MIME,"application/octet-stream"))}
        catch(_:android.content.ActivityNotFoundException){picking=false;status="The file picker could not be opened."}
    }){Text(if(ordinaryInline)"Choose a Knowledge file from storage" else "Choose Knowledge")}
    selected?.let{Text(it.task.summary,style=MaterialTheme.typography.bodyMedium)}
    Button(enabled=selected!=null&&idle,onClick={
        val exact=selected?:return@Button
        if(!idle||!owner.currentState.isAtLeast(Lifecycle.State.RESUMED))return@Button
        val signal=CancellationSignal()
        busy=signal;status="Opening the exact shots and inputs…"
        scope.launch{
            try{
                val plan=withContext(Dispatchers.IO){
                    val key=exact.task.run(app,signal){step->
                        scope.launch{if(busy===signal&&!signal.isCanceled)status=step}
                    }
                    signal.throwIfCanceled()
                    val retained=NexusIntegratedResults.sequence(app,exact.pin,key)
                    check(retained.take.project==project)
                    NexusIntegratedResults.verify(retained.file,retained.saved,signal)
                    NexusDirectorResultOpen.capture(exact.pin,key,retained)
                }
                signal.throwIfCanceled()
                val receipt=NexusDirectorResultOpen.saveSigned(app,plan)
                savedReceiver=NexusPrivateReviewSource.uri(app,exact.pin).toString()
                saved=receipt
                status="Animation saved."
            }catch(stop:CancellationException){signal.cancel();throw stop}
            catch(_:LinkageError){status="This task needs the matching native runtime."}
            catch(_:OutOfMemoryError){status="Not enough memory. Close other apps and resume the same task."}
            catch(e:Exception){status=if(signal.isCanceled)"Stopped. Completed Animation work was kept."
                else e.message?:"This exact Animation task did not finish."}
            finally{if(busy===signal)busy=null}
        }
    }){Text(if(ordinaryInline)"Generate" else "Run")}
    if(ordinaryInline)NexusOrdinaryEditionRecovery(context,blocked,idle){
        ordinarySelection?.let(::choose)
    }
    if(busy!=null)TextButton(onClick={busy?.cancel()}){Text("Stop")}
    if(status.isNotBlank())Text(status)
    saved?.let{token->
        Button(enabled=idle,onClick={
            if(!idle||!owner.currentState.isAtLeast(Lifecycle.State.RESUMED))return@Button
            val signal=CancellationSignal()
            busy=signal;status="Opening the saved animation…"
            scope.launch{
                try{
                    val result=withContext(Dispatchers.IO){
                        val pin=pin?:NexusPrivateReviewSource.parse(app,Uri.parse(checkNotNull(savedReceiver)))
                        require(pin.kind=="integrated"&&pin.profile=="E04")
                        NexusDirectorResultOpen.reopenSigned(app,pin,project,token,signal)
                    }
                    signal.throwIfCanceled()
                    if(owner.currentState.isAtLeast(Lifecycle.State.RESUMED)){
                        status=""
                        open(result)
                    }
                }catch(stop:CancellationException){signal.cancel();throw stop}
                catch(_:LinkageError){status="This animation needs the matching native runtime."}
                catch(_:Exception){status=if(signal.isCanceled)"Stopped." else
                    "This saved cut could not be opened. No other cut was opened."}
                finally{if(busy===signal)busy=null}
            }
        }){Text("Open saved animation")}
    }
}
