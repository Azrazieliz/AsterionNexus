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
                NexusIdentificationEntry.SIGNED_INPUT_UNAVAILABLE->SignedInputsUnavailable(project)
                NexusIdentificationEntry.ADVANCED->Evidence(pin,project,null)
                NexusIdentificationEntry.REVIEWED->Evidence(pin,project,permit)
            }
        }}
    }
    @Composable private fun SignedInputsUnavailable(project:String){
        Surface{Column(Modifier.fillMaxSize().safeDrawingPadding().padding(18.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            TextButton(onClick={finish()}){Text("‹  Identification")}
            Text("Identification from signed Knowledge",style=MaterialTheme.typography.headlineSmall)
            Text(NexusIdentificationEntry.SIGNED_INPUT_NOTICE)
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
