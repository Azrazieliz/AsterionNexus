package com.asterion.nexus

import android.content.Context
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

@Composable
internal fun NexusSignedVisualTaskPanel(context:Context,pin:NexusPrivateReviewSource.Binding,project:String?,
                                        back:()->Unit,savedResults:()->Unit,open:(NexusIntegratedResults.Saved)->Unit){
    val app=context.applicationContext
    val scope=rememberCoroutineScope()
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var active by remember(pin,project){mutableStateOf<CancellationSignal?>(null)}
    var source by remember(pin,project){mutableStateOf<NexusSignedVisualTask.Ready?>(null)}
    var picking by rememberSaveable(pin.sha,project){mutableStateOf(false)}
    var pendingUri by remember(pin,project){mutableStateOf<android.net.Uri?>(null)}
    var resumed by remember(lifecycle){mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))}
    fun foreground()=lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
    var feedback by remember(pin,project){mutableStateOf("")}
    // Keep only an immutable locator when Android recreates the task.
    var savedToken by rememberSaveable(pin.sha,project){mutableStateOf<String?>(null)}
    DisposableEffect(pin,project,lifecycle){
        val observer=LifecycleEventObserver{_,event->when(event){
            Lifecycle.Event.ON_RESUME->resumed=true
            Lifecycle.Event.ON_PAUSE->{resumed=false;active?.cancel()}
            else->Unit
        }}
        lifecycle.addObserver(observer)
        onDispose{
            lifecycle.removeObserver(observer)
            active?.cancel()
            runCatching{source?.close()}
        }
    }
    fun chooseSource(prepare:(CancellationSignal)->NexusSignedVisualTask.Ready){
        if(active!=null||!foreground())return
        val signal=CancellationSignal()
        active=signal
        var old=source;source=null
        feedback="Checking the selected original and signed task…"
        scope.launch{
            var pending:NexusSignedVisualTask.Ready?=null
            try{
                withContext(Dispatchers.IO){
                    val previous=old;old=null
                    previous?.close()
                    pending=prepare(signal)
                }
                signal.throwIfCanceled()
                if(active===signal&&foreground()){
                    source=pending
                    pending=null
                    feedback=""
                }
            }catch(cancel:CancellationException){signal.cancel();throw cancel}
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
                    try{old?.close()}finally{pending?.close()}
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
    LaunchedEffect(pendingUri,resumed,active==null){
        val uri=pendingUri?:return@LaunchedEffect
        if(!resumed||!foreground()||active!=null)return@LaunchedEffect
        pendingUri=null
        chooseSource{signal->NexusSignedVisualTask.prepare(app,pin,project,uri,signal)}
    }
    val chosen=source
    val idle=active==null&&!picking
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)){
        TextButton(onClick={active?.cancel();back()}){Text("‹  Workspace")}
        Text(if(pin.profile=="E03")"Build from Knowledge" else "Create from Knowledge",style=MaterialTheme.typography.headlineMedium)
        Text("Choose the signed Knowledge file that contains the task for this tool.")
        NexusApprovedCarrierPicker(idle,project.orEmpty(),NexusSignedVisualTask.profiles(pin.profile)){choice->
            chooseSource{signal->NexusSignedVisualTask.prepare(app,pin,project,choice,signal)}
        }
        TextButton(enabled=idle,onClick={
            if(!idle||!foreground())return@TextButton
            picking=true
            try{select.launch(arrayOf(NexusAsterionPackage.MIME,"application/octet-stream"))}
            catch(_:Exception){picking=false;feedback="No Knowledge file picker is available."}
        }){Text("Choose a Knowledge file from storage")}
        if(chosen!=null){
            Text("Approved task · "+chosen.revision.take(10))
            Button(enabled=idle,onClick={
                if(!idle||source!==chosen||!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))return@Button
                val signal=CancellationSignal()
                active=signal
                feedback="Checking the exact task…"
                scope.launch{
                    try{
                        val result=withContext(Dispatchers.IO){
                            chosen.run(app,signal){message->scope.launch{if(active===signal&&!signal.isCanceled)feedback=message}}
                        }
                        signal.throwIfCanceled()
                        if(active===signal){
                            savedToken=NexusResultReference.save(app,result)
                            feedback="Saved. You can reopen this result."
                        }
                    }catch(cancel:CancellationException){signal.cancel();throw cancel}
                    catch(_:LinkageError){if(active===signal)feedback="This installation cannot run signed Knowledge tasks."}
                    catch(_:Exception){if(active===signal)feedback=if(signal.isCanceled)
                        "Stopped. Any earlier saved result is unchanged." else
                        "This task could not run. Check the Knowledge access, approved tool and available storage."}
                    finally{if(active===signal)active=null}
                }
            }){Text("Run")}
        }
        if(feedback.isNotBlank())Text(feedback)
        if(active!=null)TextButton(onClick={active?.cancel()}){Text("Stop")}
        savedToken?.let{token->
            TextButton(enabled=idle,onClick={
                if(!idle||!foreground()||savedToken!=token)return@TextButton
                val signal=CancellationSignal()
                active=signal
                feedback="Checking the exact saved result…"
                scope.launch{
                    try{
                        val result=runInterruptible(Dispatchers.IO){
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
        TextButton(onClick=savedResults,enabled=idle){Text("Saved results")}
    }
}
