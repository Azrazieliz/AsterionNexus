package com.asterion.nexus

import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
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
                NexusIdentificationEntry.INVALID->LaunchedEffect(Unit){finish()}
                NexusIdentificationEntry.ADVANCED->Evidence(pin,project,null)
                NexusIdentificationEntry.REVIEWED->Evidence(pin,project,permit)
            }
        }}
    }
    @Composable private fun SignedTask(pin:NexusPrivateReviewSource.Binding,project:String){
        val scope=rememberCoroutineScope()
        val app=applicationContext
        var options by remember(pin,project){mutableStateOf<NexusSignedIdentification.Options?>(null)}
        var selected by remember(pin,project){mutableStateOf<NexusSignedIdentification.Task?>(null)}
        var epoch by remember{mutableIntStateOf(0)}
        var status by remember{mutableStateOf("")}
        var active by remember{mutableStateOf<CancellationSignal?>(null)}
        var saved by rememberSaveable(pin.sha,project){mutableStateOf<String?>(null)}
        val browsing=remember(pin,project,epoch){CancellationSignal()}
        DisposableEffect(browsing){onDispose{browsing.cancel()}}
        DisposableEffect(Unit){onDispose{active?.cancel()}}
        LaunchedEffect(browsing){
            options=null;selected=null;status=""
            try{options=withContext(Dispatchers.IO){NexusSignedIdentification.options(app,project,browsing)}}
            catch(stop:CancellationException){throw stop}
            catch(e:Exception){status=e.message?:"Could not check the signed tasks."}
            catch(_:LinkageError){status="The required native Identification runtime is unavailable."}
        }
        Surface{Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            TextButton(onClick={finish()}){Text("‹  Identification")}
            Text("E08 · Analyze an original",style=MaterialTheme.typography.headlineSmall)
            Text("Inspect visible regions, scene relationships, and possible matches to approved references. Evidence can leave identity undecided.")
            val choices=options
            if(choices==null && status.isEmpty())LinearProgressIndicator()
            if(choices!=null){
                if(choices.tasks.isEmpty())Text("No compatible signed task was found. This project needs an approved K01 with an E08 instruction and one embedded original.")
                if(choices.unavailable>0)Text("Some retained editions could not be verified and were not used.")
                for(task in choices.tasks){
                    OutlinedButton(enabled=active==null,onClick={selected=task;status="";saved=null}){
                        Text(task.brief.take(100)+" · "+task.pin.revision.take(10))
                    }
                }
            }
            selected?.let{task->
                Text(task.brief)
                Text("Original: "+task.size+" bytes · "+task.sha.take(12))
                Button(enabled=active==null,onClick={
                    val s=CancellationSignal()
                    active=s;saved=null;status="Examining the signed original…"
                    scope.launch{
                        try{
                            val item=withContext(Dispatchers.IO){
                                val result=NexusSignedIdentification.run(app,pin,project,task,s)
                                NexusResultReference.save(app,result.output) to result.message
                            }
                            saved=item.first;status=item.second
                        }catch(stop:CancellationException){throw stop}
                        catch(e:Exception){status=if(s.isCanceled)"Observation interrupted." else e.message?:"Could not run the signed task."}
                        catch(_:LinkageError){status="The required native Identification runtime is unavailable."}
                        finally{active=null}
                    }
                }){Text("Run")}
            }
            if(active!=null)TextButton(onClick={active?.cancel()}){Text("Stop observation")}
            else TextButton(onClick={epoch++}){Text("Refresh compatible Knowledge")}
            if(status.isNotBlank())Text(status)
            saved?.let{token->TextButton(enabled=active==null,onClick={
                scope.launch{
                    try{
                        val result=readResultWindow{NexusResultReference.reopen(app,"E08",token)}
                        startActivity(NexusExecutableResultsActivity.focus(this@NexusIdentificationEvidenceActivity,NexusResultIndex.media(result)))
                    }catch(stop:CancellationException){throw stop}
                    catch(_:Exception){status="The exact saved result is unavailable. No substitute was opened."}
                }
            }){Text("Open saved result")}}
            TextButton(onClick={startActivity(NexusExecutableResultsActivity.intent(this@NexusIdentificationEvidenceActivity,"E08",project))}){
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
