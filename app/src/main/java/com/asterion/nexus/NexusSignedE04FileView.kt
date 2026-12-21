package com.asterion.nexus

import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*
import java.util.concurrent.atomic.AtomicReference

/** Ordinary file-to-Animation Run. Reading a TeraBox or SAF document never
 * starts Animation, creates an approval, or opens Advanced automatically. */
@Composable
internal fun NexusSignedE04FileView(pin:NexusPrivateReviewSource.Binding,project:String,
                                    open:(NexusDirectorResultOpen.Target)->Unit){
    val app=LocalContext.current.applicationContext
    val owner=LocalLifecycleOwner.current.lifecycle
    val scope=rememberCoroutineScope()
    val staged=remember(pin,project){AtomicReference<NexusSignedE04File.Ready?>(null)}
    val pending=remember(pin,project){AtomicReference<NexusSignedE04File.Ready?>(null)}
    var selected by remember(pin,project){mutableStateOf<NexusSignedE04File.Ready?>(null)}
    var busy by remember(pin,project){mutableStateOf<CancellationSignal?>(null)}
    // Only the finished receipt address survives activity recreation or a
    // change of tab. A staged Knowledge file and its approval never do.
    var saved by rememberSaveable(pin.sha,project){mutableStateOf<String?>(null)}
    var status by remember(pin,project){mutableStateOf("")}
    val running by rememberUpdatedState(busy)
    DisposableEffect(pin,project){
        onDispose{
            running?.cancel()
            runCatching{staged.getAndSet(null)?.close()}
            runCatching{pending.getAndSet(null)?.close()}
        }
    }
    fun choose(load:(CancellationSignal)->NexusSignedE04File.Ready){
        if(busy==null){
            // Selecting a different file clears the old run permission; a
            // previously saved result is a separate, still-openable receipt.
            selected=null
            runCatching{staged.getAndSet(null)?.close()}
            val signal=CancellationSignal()
            busy=signal;status="Checking the signed shot plan and approvals…"
            scope.launch{
                try{
                    val ready=withContext(Dispatchers.IO){
                        load(signal).also{pending.set(it)}
                    }
                    signal.throwIfCanceled()
                    check(pending.compareAndSet(ready,null))
                    runCatching{staged.getAndSet(ready)?.close()}
                    selected=ready;status="Approved Animation task selected."
                }catch(stop:CancellationException){signal.cancel();throw stop}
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
        if(uri!=null)choose{signal->NexusSignedE04File.prepare(app,pin,project,uri,signal)}
    }
    Text("Choose signed Knowledge with the shots, frame timing and exact scene or sound inputs. A Motion reference alone cannot run.")
    OutlinedButton(enabled=busy==null,onClick={
        try{picker.launch(arrayOf(NexusAsterionPackage.MIME,"application/octet-stream"))}
        catch(_:android.content.ActivityNotFoundException){status="The file picker could not be opened."}
    }){Text("Choose Knowledge")}
    NexusApprovedCarrierPicker(busy==null,project,NexusSignedE04Contract.profiles){choice->
        choose{signal->NexusSignedE04File.prepare(app,pin,project,choice,signal)}
    }
    selected?.let{Text(it.summary,style=MaterialTheme.typography.bodyMedium)}
    Button(enabled=selected!=null&&busy==null,onClick={
        val exact=selected?:return@Button
        if(busy!=null||!owner.currentState.isAtLeast(Lifecycle.State.RESUMED))return@Button
        val signal=CancellationSignal()
        busy=signal;status="Opening the exact shots and inputs…"
        scope.launch{
            try{
                val plan=withContext(Dispatchers.IO){
                    val key=exact.run(app,signal){step->
                        scope.launch{if(busy===signal&&!signal.isCanceled)status=step}
                    }
                    signal.throwIfCanceled()
                    val retained=NexusIntegratedResults.sequence(app,pin,key)
                    check(retained.take.project==project)
                    NexusIntegratedResults.verify(retained.file,retained.saved,signal)
                    NexusDirectorResultOpen.capture(pin,key,retained)
                }
                signal.throwIfCanceled()
                saved=NexusDirectorResultOpen.saveSigned(app,plan)
                status="Animation saved."
            }catch(stop:CancellationException){signal.cancel();throw stop}
            catch(_:LinkageError){status="This task needs the matching native runtime."}
            catch(_:OutOfMemoryError){status="Not enough memory. Close other apps and resume the same task."}
            catch(e:Exception){status=if(signal.isCanceled)"Stopped. Completed Animation work was kept."
                else e.message?:"This exact Animation task did not finish."}
            finally{if(busy===signal)busy=null}
        }
    }){Text("Run")}
    if(busy!=null)TextButton(onClick={busy?.cancel()}){Text("Stop")}
    if(status.isNotBlank())Text(status)
    saved?.let{token->
        Button(enabled=busy==null,onClick={
            if(busy!=null||!owner.currentState.isAtLeast(Lifecycle.State.RESUMED))return@Button
            val signal=CancellationSignal()
            busy=signal;status="Opening the saved animation…"
            scope.launch{
                try{
                    val result=withContext(Dispatchers.IO){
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
