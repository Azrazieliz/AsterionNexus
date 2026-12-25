package com.asterion.nexus

import android.content.Context
import android.content.Intent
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
    companion object{
        internal fun ordinary(c:Context,project:String?=null)=Intent(c,NexusIdentificationEvidenceActivity::class.java)
            .putExtra(NexusFirstUse.SIMPLE_TASK,true).putExtra("project",project)
    }
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val project=intent.getStringExtra("project").orEmpty()
        val simpleTask=intent.getBooleanExtra(NexusFirstUse.SIMPLE_TASK,false)
        val measured=intent.hasExtra(NexusMeasuredProduction.EXTRA)
        val permit=intent.getStringExtra(NexusMeasuredProduction.EXTRA)
        if(measured&&(simpleTask||permit==null)){finish();return}
        val data=intent.data
        val pin=data?.let{uri->
            runCatching{NexusPrivateReviewSource.parse(this,uri)}.getOrNull()
                ?.takeIf{it.kind=="integrated"&&it.profile=="E08"}
        }
        if(pin==null&&(!simpleTask||data!=null)){finish();return}
        val route=NexusIdentificationEntry.from(simpleTask,measured)
        setContent{NexusSkin{
            var signedMode by rememberSaveable { mutableStateOf(false) }
            when(route){
                NexusIdentificationEntry.DIRECT->if(signedMode)SignedTask(pin,project) else
                    NexusE08DirectStudio(this@NexusIdentificationEvidenceActivity,project,{signedMode=true})
                NexusIdentificationEntry.SIGNED_TASK->SignedTask(pin,project)
                NexusIdentificationEntry.ADVANCED->Evidence(checkNotNull(pin),project,null)
                NexusIdentificationEntry.REVIEWED->Evidence(checkNotNull(pin),project,permit)
            }
        }}
    }
    @Composable private fun SignedTask(pin:NexusPrivateReviewSource.Binding?,project:String){
        val scope=rememberCoroutineScope()
        val lifecycle=LocalLifecycleOwner.current.lifecycle
        var resumed by remember(lifecycle){mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))}
        var pendingUri by remember(pin,project){mutableStateOf<Uri?>(null)}
        var picking by rememberSaveable(pin?.sha,project){mutableStateOf(false)}
        fun foreground()=!isFinishing&&!isDestroyed&&lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)
        var current by remember(pin,project){mutableStateOf<CancellationSignal?>(null)}
        var message by remember(pin,project){mutableStateOf("")}
        var savedToken by rememberSaveable(pin?.sha,project){mutableStateOf<String?>(null)}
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
            onDispose{lifecycle.removeObserver(observer);liveRun?.cancel()}
        }
        BackHandler(enabled=current!=null){current?.cancel()}
        fun createWith(open:(NexusPrivateReviewSource.Binding,CancellationSignal)->NexusSignedIdentification.Choice){
            if(current!=null||picking||!foreground())return
            val signal=CancellationSignal()
            current=signal
            message="Checking the selected Knowledge…"
            scope.launch{
                var verified=false
                try{
                    val exact=withContext(Dispatchers.IO){
                        val receiver=NexusApprovedCreateEdition.open(applicationContext,"E08",pin,signal)
                        open(receiver,signal).use{task->
                            signal.throwIfCanceled()
                            verified=true
                            scope.launch{if(current===signal&&!signal.isCanceled)message="Examining the selected original…"}
                            NexusSignedIdentification.run(applicationContext,receiver,project,task,signal)
                        }
                    }
                    if(current===signal){
                        savedToken=NexusResultReference.save(applicationContext,exact.output)
                        message=exact.message
                    }
                }catch(cancel:CancellationException){signal.cancel();throw cancel}
                catch(_:OperationCanceledException){message="Stopped. Any saved observation remains in Saved evidence."}
                catch(_:NexusIntegratedExecutables.OrdinaryEditionChanged){
                    message="The Identification edition changed. Choose Knowledge for the current edition."
                }
                catch(blocked:NexusApprovedCreateEdition.Unavailable){message=blocked.message.orEmpty()}
                catch(_:LinkageError){message="Identification needs the matching installed native runtime."}
                catch(_:Exception){message=when{
                    signal.isCanceled->"Stopped. Any saved observation remains in Saved evidence."
                    !verified->"This file is not an approved task for this edition and project, or its exact revision is unavailable."
                    else->"This task could not finish. Check its approval, original and available space."
                }}finally{if(current===signal)current=null}
            }
        }
        val pick=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
            val expected=picking
            picking=false
            if(expected)pendingUri=uri
        }
        // Android may return the SAF result before the activity resumes.
        // Consume it once in the foreground, not while approvals are hidden.
        LaunchedEffect(pendingUri,resumed,current==null){
            val uri=pendingUri?:return@LaunchedEffect
            if(!resumed||!foreground()||current!=null)return@LaunchedEffect
            pendingUri=null
            createWith{exact,signal->NexusSignedIdentification.choose(applicationContext,exact,project,uri,signal)}
        }
        val idle=current==null&&!picking
        Surface{Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            TextButton(onClick={finish()}){Text("‹  Back")}
            Text("Identification",style=MaterialTheme.typography.headlineSmall)
            Text("Compatible Knowledge · Character",style=MaterialTheme.typography.bodyMedium)
            Text("Create with signed Character Knowledge containing the original to identify.")
            NexusInlineVisualKnowledge(idle,project,setOf("K01")){selected->
                createWith{exact,signal->NexusSignedIdentification.choose(applicationContext,exact,project,selected,signal)}
            }
            TextButton(enabled=idle,onClick={
                if(!idle||!foreground())return@TextButton
                picking=true
                try{pick.launch(arrayOf(NexusAsterionPackage.MIME,"application/octet-stream"))}
                catch(_:android.content.ActivityNotFoundException){picking=false;message="No Knowledge file picker is available."}
            }){Text("Choose Knowledge and create")}
            if(current!=null)TextButton(onClick={current?.cancel()}){Text("Cancel")}
            if(message.isNotBlank())Text(message,color=MaterialTheme.colorScheme.primary)
            savedToken?.let{token->
                TextButton(enabled=idle,onClick={
                    scope.launch{
                        try{
                            val exact=readResultWindow{
                                NexusResultReference.reopen(applicationContext,"E08",token).also{
                                    require(it.project.orEmpty()==project)
                                }
                            }
                            if(foreground()&&savedToken==token)
                                startActivity(NexusExecutableResultsActivity.focus(this@NexusIdentificationEvidenceActivity,NexusResultIndex.media(exact)))
                        }catch(cancel:CancellationException){throw cancel}
                        catch(_:Exception){message="The exact saved observation could not be opened."}
                    }
                }){Text("Open saved result")}
            }
            TextButton(enabled=idle,onClick={startActivity(NexusExecutableResultsActivity.intent(this@NexusIdentificationEvidenceActivity,"E08",project))}){
                Text("Saved evidence")
            }
        }}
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
