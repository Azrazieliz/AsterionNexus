package com.asterion.nexus

import android.content.Context
import android.net.Uri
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
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*

private data class NexusSelectedVisualTask(val pin:NexusPrivateReviewSource.Binding,val task:NexusSignedVisualTask.Ready)

@Composable
internal fun NexusSignedVisualTaskPanel(context:Context,pin:NexusPrivateReviewSource.Binding?,project:String?,
                                        back:()->Unit,savedResults:()->Unit,open:(NexusIntegratedResults.Saved)->Unit,
                                        profile:String=checkNotNull(pin).profile,ordinaryInline:Boolean=false,
                                        hostIdle:Boolean=true){
    require(pin!=null||ordinaryInline)
    val app=context.applicationContext
    val scope=rememberCoroutineScope()
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var active by remember(pin,profile,project){mutableStateOf<CancellationSignal?>(null)}
    var source by remember(pin,profile,project){mutableStateOf<NexusSelectedVisualTask?>(null)}
    var picking by rememberSaveable(pin?.sha,profile,project){mutableStateOf(false)}
    var pendingUri by remember(pin,profile,project){mutableStateOf<Uri?>(null)}
    var blocked by remember(pin,profile,project){mutableStateOf<NexusOrdinaryVisualEdition.Unavailable?>(null)}
    var ordinarySelection by remember(pin,profile,project){
        mutableStateOf<((NexusPrivateReviewSource.Binding,CancellationSignal)->NexusSignedVisualTask.Ready)?>(null)
    }
    var resumed by remember(lifecycle){mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))}
    fun foreground()=lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    var feedback by remember(pin,profile,project){mutableStateOf("")}
    var canCreate by remember(pin,profile,project){mutableStateOf(false)}
    val currentHostIdle by rememberUpdatedState(hostIdle)
    // Keep only the published result's immutable address and its display label.
    var savedToken by rememberSaveable(pin?.sha,profile,project){mutableStateOf<String?>(null)}
    var savedReceiver by rememberSaveable(pin?.sha,profile,project){mutableStateOf<String?>(null)}
    var savedName by rememberSaveable(pin?.sha,profile,project){mutableStateOf<String?>(null)}
    DisposableEffect(pin,profile,project,lifecycle){
        val observer=LifecycleEventObserver{_,event->when(event){
            Lifecycle.Event.ON_RESUME->resumed=true
            Lifecycle.Event.ON_PAUSE->{resumed=false;active?.cancel()}
            else->Unit
        }}
        lifecycle.addObserver(observer)
        onDispose{
            lifecycle.removeObserver(observer)
            active?.cancel()
            runCatching{source?.task?.close()}
        }
    }
    suspend fun create(selected:NexusSelectedVisualTask,signal:CancellationSignal){
        canCreate=false
        feedback="Creating from the verified Knowledge…"
        try{
            signal.throwIfCanceled()
            val result=withContext(Dispatchers.IO){
                selected.task.run(app,signal){message->scope.launch{if(active===signal&&!signal.isCanceled)feedback=message}}
            }
            signal.throwIfCanceled()
            if(active===signal){
                val token=NexusResultReference.save(app,result)
                savedReceiver=NexusPrivateReviewSource.uri(app,selected.pin).toString()
                savedToken=token
                savedName=result.name
                feedback="Saved. You can reopen this result."
            }
        }catch(cancel:CancellationException){signal.cancel();throw cancel}
        catch(_:LinkageError){if(active===signal)feedback="This installation cannot run signed Knowledge tasks."}
        catch(_:Exception){if(active===signal){
            feedback=if(signal.isCanceled)"Stopped. Any earlier saved result is unchanged." else
                "This task could not run. Check the Knowledge access, approved tool and available storage."
            canCreate=true
        }}
    }
    fun chooseSource(createAfterVerification:Boolean,
                     prepare:(NexusPrivateReviewSource.Binding,CancellationSignal)->NexusSignedVisualTask.Ready){
        if(active!=null||!foreground()||!hostIdle)return
        if(ordinaryInline)ordinarySelection=prepare
        blocked=null
        val signal=CancellationSignal()
        active=signal
        var old=source;source=null
        canCreate=false
        feedback="Checking the selected original and signed task…"
        scope.launch{
            var pending:NexusSelectedVisualTask?=null
            try{
                withContext(Dispatchers.IO){
                    val previous=old;old=null
                    previous?.task?.close()
                    val exact=pin?:NexusOrdinaryVisualEdition.open(app,profile,signal)
                    pending=NexusSelectedVisualTask(exact,prepare(exact,signal))
                }
                signal.throwIfCanceled()
                if(active===signal&&foreground()){
                    val verified=checkNotNull(pending)
                    source=verified
                    pending=null
                    ordinarySelection=null
                    // Only a deliberate selection in Create can start this one run.
                    // Restored state, metadata discovery and edition recovery cannot.
                    if(ordinaryInline&&createAfterVerification&&currentHostIdle)create(verified,signal)
                    else{
                        canCreate=ordinaryInline
                        feedback=""
                    }
                }
            }catch(cancel:CancellationException){signal.cancel();throw cancel}
            catch(e:NexusOrdinaryVisualEdition.Unavailable){if(active===signal){
                blocked=e;feedback=e.message.orEmpty()
            }}
            catch(_:LinkageError){if(active===signal)feedback="This installation cannot run signed Knowledge tasks."}
            catch(e:Exception){if(active===signal)feedback=when{
                signal.isCanceled->"Stopped checking the task."
                e is NexusSignedVisualTask.ReferencesUnavailable->"The task’s approved Knowledge references are not available."
                e.message?.contains("E_UNAVAILABLE: no approved task export")==true->
                    "This Knowledge is a reference, not an approved task for this tool."
                else->"This file could not be verified as an approved task for this tool and project."
            }}
            finally{
                try{withContext(NonCancellable+Dispatchers.IO){
                    try{old?.task?.close()}finally{pending?.task?.close()}
                }}
                finally{if(active===signal)active=null}
            }
        }
    }
    val select=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        val requested=picking
        picking=false
        if(requested)pendingUri=uri
    }
    LaunchedEffect(pendingUri,resumed,active==null,hostIdle){
        val uri=pendingUri?:return@LaunchedEffect
        if(!resumed||!foreground()||active!=null||!hostIdle)return@LaunchedEffect
        pendingUri=null
        chooseSource(createAfterVerification=ordinaryInline){exact,signal->
            NexusSignedVisualTask.prepare(app,exact,project,uri,signal)
        }
    }
    val chosen=source
    val idle=active==null&&!picking&&hostIdle
    val layout=if(ordinaryInline)Modifier.fillMaxWidth()
        else Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp)
    Column(layout,verticalArrangement=Arrangement.spacedBy(12.dp)){
        if(!ordinaryInline){
            TextButton(onClick={active?.cancel();back()}){Text("‹  Workspace")}
            Text(if(profile=="E03")"Build from Knowledge" else "Create from Knowledge",style=MaterialTheme.typography.headlineMedium)
        }
        Text(if(ordinaryInline)"Choose a signed Knowledge file to create the result."
            else "Choose the signed Knowledge file that contains the task for this tool.")
        val profiles=NexusSignedVisualTask.profiles(profile)
        val chooseSaved:(NexusSignedCarrierStage.RetainedChoice)->Unit={choice->
            chooseSource(createAfterVerification=ordinaryInline){exact,signal->
                NexusSignedVisualTask.prepare(app,exact,project,choice,signal)
            }
        }
        if(ordinaryInline)NexusInlineVisualKnowledge(idle,project.orEmpty(),profiles,chooseSaved)
        else NexusApprovedCarrierPicker(idle,project.orEmpty(),profiles,chooseSaved)
        TextButton(enabled=idle,onClick={
            if(!idle||!foreground())return@TextButton
            picking=true
            try{select.launch(arrayOf(NexusAsterionPackage.MIME,"application/octet-stream"))}
            catch(_:Exception){picking=false;feedback="No Knowledge file picker is available."}
        }){Text(if(ordinaryInline)"Choose Knowledge from storage to create" else "Choose a Knowledge file from storage")}
        if(chosen!=null)Text("Approved task · "+chosen.task.revision.take(10))
        if(chosen!=null&&(!ordinaryInline||canCreate&&active==null)){
            Button(enabled=idle,onClick={
                if(!idle||source!==chosen||!foreground())return@Button
                val signal=CancellationSignal()
                active=signal
                scope.launch{
                    try{create(chosen,signal)}
                    finally{if(active===signal)active=null}
                }
            }){Text(if(ordinaryInline)"Create with checked Knowledge" else "Run")}
        }
        if(feedback.isNotBlank())Text(feedback)
        if(ordinaryInline)NexusOrdinaryEditionRecovery(context,blocked,idle){
            ordinarySelection?.let{chooseSource(createAfterVerification=false,prepare=it)}
        }
        if(active!=null)TextButton(onClick={active?.cancel()}){Text("Stop")}
        savedToken?.let{token->
            if(ordinaryInline)savedName?.let{Text(it,style=MaterialTheme.typography.titleMedium)}
            TextButton(enabled=idle,onClick={
                if(!idle||!foreground()||savedToken!=token)return@TextButton
                val signal=CancellationSignal()
                active=signal
                feedback="Checking the exact saved result…"
                scope.launch{
                    try{
                        val result=runInterruptible(Dispatchers.IO){
                            val pin=pin?:NexusPrivateReviewSource.parse(app,Uri.parse(checkNotNull(savedReceiver)))
                            require(pin.kind=="integrated"&&pin.profile==profile)
                            val exact=NexusResultReference.reopen(app,pin.profile,token)
                            require(exact.producer==pin.sha&&exact.namespace==pin.namespace&&
                                exact.revision==pin.revision&&exact.project.orEmpty()==project.orEmpty())
                            val expectedMime=if(pin.profile=="E03")"model/gltf-binary" else "image/png"
                            require(exact.mime==expectedMime)
                            val (current,file)=NexusIntegratedResults.resolve(app,NexusIntegratedResults.uri(app,exact))
                            require(current==exact)
                            NexusIntegratedResults.verify(file,exact,signal)
                            exact
                        }
                        signal.throwIfCanceled()
                        if(active===signal&&foreground()&&savedToken==token){
                            feedback=""
                            open(result)
                        }
                    }catch(cancel:CancellationException){signal.cancel();throw cancel}
                    catch(_:Exception){if(active===signal)feedback=if(signal.isCanceled)
                        "Stopped checking the saved result." else
                        "The exact saved result could not be opened. No other result was substituted."}
                    finally{if(active===signal)active=null}
                }
            }){Text("Open saved result")}
        }
        if(!ordinaryInline)TextButton(onClick=savedResults,enabled=idle){Text("Saved results")}
    }
}
