package com.asterion.nexus

import android.app.Activity
import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.util.concurrent.atomic.AtomicReference

/** The ordinary E07 surface chooses a file; it never exposes an editable
 * instruction or creates an approval. A readback is verified before Run. */
@Composable
internal fun NexusSignedWritingView(activity:Activity,pin:NexusPrivateReviewSource.Binding,project:String,
                                    advanced:()->Unit){
    val app=activity.applicationContext
    val scope=rememberCoroutineScope()
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var active by remember(pin,project){mutableStateOf<CancellationSignal?>(null)}
    var notice by remember(pin,project){mutableStateOf("")}
    var candidates by remember(pin,project){mutableStateOf<List<NexusSignedWritingTask.CarrierChoice>?>(null)}
    var failedList by remember(pin,project){mutableStateOf(false)}
    var missing by remember(pin,project){mutableIntStateOf(0)}
    var refresh by remember(pin,project){mutableIntStateOf(0)}
    var selected by remember(pin,project){mutableStateOf<NexusSignedWritingTask.Selection?>(null)}
    var savedToken by rememberSaveable(pin.sha,project){mutableStateOf<String?>(null)}
    var latestSelection by remember(pin,project){mutableStateOf<NexusSignedWritingTask.Selection?>(null)}
    var stage by remember(pin,project){mutableStateOf<NexusSignedCarrierStage?>(null)}
    var pendingUri by remember(pin,project){mutableStateOf<Uri?>(null)}
    var resumed by remember(lifecycle){mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))}
    var showAdvanced by remember(pin,project){mutableStateOf(false)}
    fun foreground()=!activity.isFinishing&&!activity.isDestroyed&&lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    fun clearSelection(){selected=null;stage?.close();stage=null}
    DisposableEffect(lifecycle,pin,project){
        val observer=LifecycleEventObserver{_,event->
            when(event){
                Lifecycle.Event.ON_RESUME->resumed=true
                Lifecycle.Event.ON_PAUSE->{resumed=false;active?.cancel()}
                else->Unit
            }
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer);active?.cancel();clearSelection()}
    }
    BackHandler(enabled=active!=null){active?.cancel()}
    LaunchedEffect(pin,project,refresh){
        failedList=false
        val reading=CancellationSignal()
        try{
            val known=runInterruptible(Dispatchers.IO){
                var unavailable=0
                val rows=NexusSignedWritingTask.retained(app,project,reading){unavailable++}
                rows to unavailable
            }
            candidates=known.first;missing=known.second
        }catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){failedList=true}
        finally{reading.cancel()}
    }
    fun action(label:String,blocked:String,work:suspend (CancellationSignal)->Unit){
        if(active!=null||!foreground())return
        val signal=CancellationSignal()
        active=signal;notice=label
        scope.launch{
            try{work(signal)}
            catch(cancelled:CancellationException){signal.cancel();throw cancelled}
            catch(_:OperationCanceledException){notice="Stopped. No new document was opened."}
            catch(_:LinkageError){notice="This build needs the matching native Writing runtime."}
            catch(_:Exception){notice=if(signal.isCanceled)"Stopped. No new document was opened." else blocked}
            finally{if(active===signal)active=null}
        }
    }
    val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->pendingUri=uri}
    LaunchedEffect(pendingUri,resumed,active==null){
        val uri=pendingUri?:return@LaunchedEffect
        if(!resumed||!foreground()||active!=null)return@LaunchedEffect
        pendingUri=null
        clearSelection()
        action("Checking this Knowledge original…","The selected original no longer opens, or it has no approved Writing task for this edition."){signal->
            val pending=AtomicReference<NexusSignedCarrierStage?>()
            try{
                val checked=runInterruptible(Dispatchers.IO){
                    val original=NexusSignedCarrierStage.stage(app,uri,pin,NexusSignedWritingContract.profiles,signal)
                    pending.set(original)
                    NexusSignedWritingTask.inspect(app,pin,NexusSignedWritingTask.Source.Picked(original),project,signal)
                }
                signal.throwIfCanceled()
                if(active===signal&&foreground()){
                    stage=pending.getAndSet(null);selected=checked;notice="Approved Writing task selected."
                }
            }finally{pending.getAndSet(null)?.close()}
        }
    }
    Surface(Modifier.fillMaxSize()){
        LazyColumn(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal=18.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp),contentPadding=PaddingValues(vertical=12.dp)){
            item{
                TextButton(onClick={activity.finish()},enabled=active==null){Text("‹  Writing")}
                Text("Create writing from Knowledge",style=MaterialTheme.typography.headlineSmall)
                Text("Choose a Knowledge file with an approved Writing task for this edition. Nexus uses the instructions in the file.")
                OutlinedButton(enabled=active==null,onClick={pick.launch(arrayOf(NexusAsterionPackage.MIME,"application/octet-stream"))}){
                    Text("Choose a Knowledge file from device or cloud")
                }
                if(failedList){
                    Text("Couldn’t read saved Knowledge.")
                    TextButton(onClick={refresh++},enabled=active==null){Text("Retry")}
                }else if(candidates==null)LinearProgressIndicator(Modifier.fillMaxWidth())
                else if(candidates.orEmpty().isEmpty())Text("No saved Writing Knowledge in this project.")
                else Text("Saved Knowledge",style=MaterialTheme.typography.titleMedium)
                if(!failedList&&candidates!=null)TextButton(onClick={refresh++},enabled=active==null){
                    Text("Refresh saved Knowledge")
                }
                if(missing>0)Text("Some saved Knowledge is unavailable.")
            }
            items(candidates.orEmpty(),key={it.pin.kind+":"+it.pin.namespace+":"+it.pin.revision+":"+it.pin.sha}){row->
                OutlinedButton(modifier=Modifier.fillMaxWidth(),enabled=active==null,onClick={
                    clearSelection()
                    action("Checking this Knowledge file…","This file doesn’t have an approved Writing task for the current edition and scope."){signal->
                        val checked=runInterruptible(Dispatchers.IO){
                            NexusSignedWritingTask.inspect(app,pin,NexusSignedWritingTask.Source.Retained(row,project),project,signal)
                        }
                        signal.throwIfCanceled()
                        if(active===signal&&foreground()){selected=checked;notice="Approved Writing task selected."}
                    }
                }){
                    Column{
                        Text(row.label,maxLines=2)
                        Text(row.pin.profile+" · revision "+row.pin.revision.take(12),style=MaterialTheme.typography.labelSmall)
                    }
                }
            }
            item{
                if(active!=null){
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    TextButton(onClick={active?.cancel()}){Text("Stop")}
                }
                if(notice.isNotEmpty())Text(notice)
                selected?.let{exact->
                    exact.accepted.revision?.let{Text("This approved task corrects only passage ${it.section} of its saved document.")}
                    Button(enabled=active==null,onClick={
                        action("Opening Writing…","Couldn’t finish this approved Writing task. Check the selected file and saved edition, then retry."){signal->
                            val saved=runInterruptible(Dispatchers.IO){
                                NexusSignedWritingTask.run(app,pin,project,exact,signal){message->
                                    scope.launch{if(active===signal&&!signal.isCanceled)notice=message}
                                }
                            }
                            signal.throwIfCanceled()
                            if(active===signal&&foreground()){
                                savedToken=NexusResultReference.save(app,saved.saved)
                                latestSelection=exact
                                notice=saved.notice
                            }
                        }
                    }){Text(if(exact.accepted.revision==null)"Run Writing" else "Run correction")}
                }
                savedToken?.let{token->
                    TextButton(enabled=active==null,onClick={
                        action("Checking the saved document…","The exact saved document could not be opened. No other document was substituted."){signal->
                            val reopened=runInterruptible(Dispatchers.IO){
                                val exact=NexusResultReference.reopen(app,"E07",token)
                                require(exact.producer==pin.sha&&exact.namespace==pin.namespace&&exact.revision==pin.revision&&
                                    exact.project.orEmpty()==project&&exact.mime=="text/plain")
                                val (live,file)=NexusIntegratedResults.resolve(app,NexusIntegratedResults.uri(app,exact))
                                require(live==exact)
                                NexusIntegratedResults.verify(file,exact,signal)
                                exact
                            }
                            signal.throwIfCanceled()
                            if(active===signal&&foreground()){
                                activity.startActivity(NexusExecutableResultsActivity.focus(activity,NexusResultIndex.media(reopened)))
                                notice=""
                            }
                        }
                    }){Text(if(selected!=null&&latestSelection!==selected)"Open previous saved document" else "Open saved document")}
                }
                TextButton(enabled=active==null,onClick={activity.startActivity(NexusExecutableResultsActivity.intent(activity,"E07",project))}){
                    Text("Saved documents")
                }
                TextButton(enabled=active==null,onClick={showAdvanced=!showAdvanced}){
                    Text(if(showAdvanced)"Hide advanced options" else "Advanced options")
                }
                if(showAdvanced)TextButton(onClick=advanced,enabled=active==null){Text("Open manual Writing")}
            }
        }
    }
}
