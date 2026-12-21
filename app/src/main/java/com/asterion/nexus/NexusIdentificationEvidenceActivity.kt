package com.asterion.nexus

import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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

class NexusIdentificationEvidenceActivity:ComponentActivity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val pin=runCatching{NexusPrivateReviewSource.parse(this,requireNotNull(intent.data))}.getOrNull()
        if(pin==null||pin.profile!="E08"||pin.kind!="integrated"){finish();return}
        val project=intent.getStringExtra("project").orEmpty()
        val permit=intent.getStringExtra(NexusMeasuredProduction.EXTRA)
        val route=NexusIdentificationEntry.from(intent.getBooleanExtra(NexusFirstUse.SIMPLE_TASK,false),permit!=null)
        setContent{NexusSkin{
            when(route){
                NexusIdentificationEntry.SIGNED_TASK->SignedTask(pin,project)
                NexusIdentificationEntry.ADVANCED->Evidence(pin,project,null)
                NexusIdentificationEntry.REVIEWED->Evidence(pin,project,permit)
            }
        }}
    }
    @Composable private fun SignedTask(pin:NexusPrivateReviewSource.Binding,project:String){
        val scope=rememberCoroutineScope()
        val lifecycle=LocalLifecycleOwner.current.lifecycle
        var resumed by remember(lifecycle){mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))}
        var pendingUri by remember(pin,project){mutableStateOf<Uri?>(null)}
        fun foreground()=!isFinishing&&!isDestroyed&&lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        var choice by remember(pin,project){mutableStateOf<NexusSignedIdentification.Choice?>(null)}
        var current by remember(pin,project){mutableStateOf<CancellationSignal?>(null)}
        var message by remember(pin,project){mutableStateOf("")}
        var savedToken by rememberSaveable(pin.sha,project){mutableStateOf<String?>(null)}
        val liveChoice by rememberUpdatedState(choice)
        val liveRun by rememberUpdatedState(current)
        DisposableEffect(lifecycle,pin,project){
            val observer=LifecycleEventObserver{_,event->
                when(event){
                    Lifecycle.Event.ON_RESUME->resumed=true
                    Lifecycle.Event.ON_PAUSE->{resumed=false;liveRun?.cancel()}
                    else->Unit
                }
            }
            lifecycle.addObserver(observer)
            onDispose{lifecycle.removeObserver(observer);liveRun?.cancel();runCatching{liveChoice?.close()}}
        }
        BackHandler(enabled=current!=null){current?.cancel()}
        fun checkSelection(open:(CancellationSignal)->NexusSignedIdentification.Choice){
            if(current==null&&foreground()){
                val previous=choice
                choice=null
                val signal=CancellationSignal()
                current=signal
                message="Checking the selected approval…"
                scope.launch{
                    var acquired:NexusSignedIdentification.Choice?=null
                    try{
                        withContext(NonCancellable+Dispatchers.IO){runCatching{previous?.close()}}
                        withContext(Dispatchers.IO){
                            acquired=open(signal)
                        }
                        signal.throwIfCanceled()
                        if(current!==signal||!foreground())return@launch
                        choice=checkNotNull(acquired)
                        acquired=null
                        message="Approved task and bound original are ready."
                    }catch(cancel:CancellationException){signal.cancel();throw cancel}
                    catch(_:OperationCanceledException){message="Selection cancelled."}
                    catch(_:NexusIntegratedExecutables.OrdinaryEditionChanged){
                        runCatching{choice?.close()};choice=null;message="Identification has a different active edition. Go back, reopen it, and choose Knowledge approved for that edition."
                    }
                    catch(_:LinkageError){message="Identification needs the matching native runtime."}
                    catch(_:Exception){message=if(signal.isCanceled)"Selection cancelled." else
                        "This file is not an approved task for this edition and project, or its exact revision is unavailable."}
                    finally{runCatching{acquired?.close()};if(current===signal)current=null}
                }
            }
        }
        val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->pendingUri=uri}
        // Android may return the SAF result before the activity resumes.
        // Consume it once in the foreground, not while approvals are hidden.
        LaunchedEffect(pendingUri,resumed,current==null){
            val uri=pendingUri?:return@LaunchedEffect
            if(!resumed||!foreground()||current!=null)return@LaunchedEffect
            pendingUri=null
            checkSelection{signal->NexusSignedIdentification.choose(applicationContext,pin,project,uri,signal)}
        }
        var shelf by remember(pin,project){mutableStateOf(false)}
        if(shelf)RetainedCharacters(project,{shelf=false}){selected->
            shelf=false
            checkSelection{signal->NexusSignedIdentification.choose(applicationContext,pin,project,selected,signal)}
        }
        Surface{Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            TextButton(onClick={finish()}){Text("‹  Identification")}
            Text("Identification from signed Knowledge",style=MaterialTheme.typography.headlineSmall)
            Text(NexusIdentificationEntry.SIGNED_INPUT_NOTICE)
            OutlinedButton(enabled=current==null,onClick={pick.launch(arrayOf(NexusAsterionPackage.MIME,"application/octet-stream"))}){
                Text(if(choice==null)"Choose Knowledge file" else "Change Knowledge file")
            }
            OutlinedButton(enabled=current==null,onClick={shelf=true}){Text("Choose saved Character")}
            choice?.let{chosen->
                Text(chosen.task.brief,style=MaterialTheme.typography.bodyMedium)
                Text("Original bound to this task · " + chosen.task.carrierRevision.take(12),style=MaterialTheme.typography.labelMedium)
                Button(enabled=current==null,onClick={
                    if(current!=null||!foreground())return@Button
                    val signal=CancellationSignal()
                    current=signal
                    message="Examining the exact original…"
                    scope.launch{
                        try{
                            val exact=withContext(Dispatchers.IO){
                                NexusSignedIdentification.run(applicationContext,pin,project,chosen,signal)
                            }
                            signal.throwIfCanceled()
                            if(current===signal&&foreground()){
                                savedToken=NexusResultReference.save(applicationContext,exact.output)
                                message=exact.message
                            }
                        }catch(cancel:CancellationException){signal.cancel();throw cancel}
                        catch(_:OperationCanceledException){message="Observation cancelled. Any already saved result remains in Saved evidence."}
                        catch(_:NexusIntegratedExecutables.OrdinaryEditionChanged){
                            runCatching{chosen.close()};choice=null;message="Identification has a different active edition. Go back, reopen it, and choose Knowledge approved for that edition."
                        }
                        catch(_:LinkageError){message="Identification needs the matching native runtime."}
                        catch(_:Exception){
                            message=if(signal.isCanceled)"Observation cancelled." else
                                "This exact task could not run. Recheck its approval, original and available space; no substitute was used."
                        }finally{if(current===signal)current=null}
                    }
                }){Text("Run")}
            }
            if(current!=null)TextButton(onClick={current?.cancel()}){Text("Cancel")}
            if(message.isNotBlank())Text(message,color=MaterialTheme.colorScheme.primary)
            savedToken?.let{token->
                TextButton(enabled=current==null,onClick={
                    scope.launch{
                        try{
                            val exact=readResultWindow{NexusResultReference.reopen(applicationContext,"E08",token)}
                            startActivity(NexusExecutableResultsActivity.focus(this@NexusIdentificationEvidenceActivity,NexusResultIndex.media(exact)))
                        }catch(cancel:CancellationException){throw cancel}
                        catch(_:Exception){message="The exact saved observation could not be opened."}
                    }
                }){Text("Open saved result")}
            }
            TextButton(onClick={startActivity(NexusExecutableResultsActivity.intent(this@NexusIdentificationEvidenceActivity,"E08",project))}){
                Text("Saved evidence")
            }
        }}
    }
    @Composable private fun RetainedCharacters(project:String,dismiss:()->Unit,
                                                 select:(NexusSignedIdentification.Retained)->Unit){
        val signal=remember(project){CancellationSignal()}
        DisposableEffect(signal){onDispose{signal.cancel()}}
        var choices by remember(project){mutableStateOf<List<NexusSignedIdentification.Retained>?>(null)}
        var unavailable by remember(project){mutableStateOf(false)}
        LaunchedEffect(signal){
            try{
                choices=withContext(Dispatchers.IO){NexusSignedIdentification.retained(applicationContext,project,signal)}
            }catch(cancel:CancellationException){throw cancel}
            catch(_:Exception){unavailable=true}
        }
        AlertDialog(onDismissRequest=dismiss,title={Text("Saved Characters")},text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("Choose the exact Character revision. Nexus checks whether it contains an Identification task approved for this edition and project.")
                val rows=choices
                when{
                    unavailable->Text("Saved Characters could not be checked.")
                    rows==null->LinearProgressIndicator(Modifier.fillMaxWidth())
                    rows.isEmpty()->Text("No saved Characters are available here. You can choose a Knowledge file instead.")
                    else->LazyColumn(Modifier.heightIn(max=320.dp)){
                        items(rows,key={it.pin.kind+":"+it.pin.namespace+":"+it.pin.revision+":"+it.pin.sha}){row->
                            TextButton(onClick={select(row)},modifier=Modifier.fillMaxWidth()){
                                Column{
                                    Text(row.label,maxLines=2)
                                    Text((if(row.pin.kind=="first")"First edition" else "Selected Knowledge")+
                                        " · "+row.pin.namespace.take(8)+" · revision "+row.pin.revision.take(12),
                                        style=MaterialTheme.typography.labelSmall)
                                }
                            }
                        }
                    }
                }
            }
        },confirmButton={TextButton(onClick=dismiss){Text("Close")}})
    }

    @Composable private fun Evidence(pin:NexusPrivateReviewSource.Binding,project:String,permit:String?){
        val scope=rememberCoroutineScope()
        var brief by remember{mutableStateOf("")}
        var image by remember{mutableStateOf<Uri?>(null)}
        var status by remember{mutableStateOf("")}
        var savedToken by rememberSaveable(pin.sha,project){mutableStateOf<String?>(null)}
        var job by remember{mutableStateOf<CancellationSignal?>(null)}
        val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
            if(uri!=null){image=uri;status=""}
        }
        DisposableEffect(Unit){onDispose{job?.cancel()}}
        Surface{Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            TextButton(onClick={finish()}){Text("‹  Identification")}
            Text(if(permit==null)"Inspect an original · Advanced" else "Inspect an original",
                style=MaterialTheme.typography.headlineSmall)
            Text(pin.revision.take(12)+" · "+if(project.isBlank())"Independent" else "Selected project",style=MaterialTheme.typography.labelMedium)
            if(permit!=null)Text("Reviewed route · visible regions and spatial relations. Whole-image comparisons require a separately reviewed Character roster.")
            Text("Choose a PNG, JPEG or WebP. The original stays intact. Compare only with already approved references. Neither a visual match nor a missing match establishes identity.")
            OutlinedButton(enabled=job==null,onClick={pick.launch(arrayOf("image/png","image/jpeg","image/webp"))}){
                Text(if(image==null)"Choose an original" else "Replace selected original")
            }
            OutlinedTextField(brief,{brief=it},enabled=job==null,label={Text("What should be observed?")},minLines=2,modifier=Modifier.fillMaxWidth())
            if(status.isNotBlank())Text(status,color=MaterialTheme.colorScheme.primary)
            if(job!=null)TextButton(onClick={job?.cancel()}){Text("Stop observation")}
            else Button(enabled=image!=null&&brief.isNotBlank(),onClick={
                val selected=checkNotNull(image)
                val prompt=brief.trim()
                val signal=CancellationSignal()
                status="Examining the selected original…"
                job=signal
                scope.launch{
                    try{
                        val exact=withContext(Dispatchers.IO){
                            NexusIdentificationEvidence.observe(applicationContext,pin,project,selected,prompt,permit,signal)
                        }
                        savedToken=NexusResultReference.save(applicationContext,exact.output)
                        status=exact.message
                    }catch(cancel:CancellationException){throw cancel}
                    catch(e:Exception){status=if(signal.isCanceled)"Observation interrupted." else e.message?:"Observation unavailable"}
                    finally{job=null}
                }
            }){Text("Inspect and save evidence")}
            savedToken?.let{token->
                TextButton(enabled=job==null,onClick={
                    scope.launch{
                        try{
                            val exact=readResultWindow{NexusResultReference.reopen(applicationContext,"E08",token)}
                            val ref=NexusResultIndex.media(exact)
                            startActivity(NexusExecutableResultsActivity.focus(this@NexusIdentificationEvidenceActivity,ref))
                        }catch(cancel:CancellationException){throw cancel}
                        catch(_:Exception){status="The exact saved observation is unavailable. No other result was opened."}
                    }
                }){Text("Open the saved observation")}
            }
            TextButton(onClick={startActivity(NexusExecutableResultsActivity.intent(this@NexusIdentificationEvidenceActivity,"E08",project))}){
                Text("Review saved evidence")
            }
        }}
    }
}
