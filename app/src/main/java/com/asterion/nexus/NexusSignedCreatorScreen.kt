package com.asterion.nexus

import android.net.Uri
import android.os.CancellationSignal
import android.os.OperationCanceledException
import androidx.activity.compose.BackHandler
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
import org.json.JSONObject

private sealed interface CreatorSelection {
    data class Picked(val uri: Uri) : CreatorSelection
    data class Saved(val row: NexusSignedCarrierStage.RetainedChoice) : CreatorSelection
}

/** Selection is passive. Only Run may open the exact approved Creator task. */
@Composable
internal fun NexusSignedCreatorScreen(activity:NexusKnowledgeCreationActivity,pin:NexusPrivateReviewSource.Binding?,
                                      project:String){
    val app=activity.applicationContext
    val owner=LocalLifecycleOwner.current.lifecycle
    val scope=rememberCoroutineScope()
    var active by remember(pin,project){mutableStateOf<CancellationSignal?>(null)}
    var status by remember(pin,project){mutableStateOf("")}
    var selection by remember(pin,project){mutableStateOf<CreatorSelection?>(null)}
    var picking by rememberSaveable(pin?.sha,project){mutableStateOf(false)}
    // Persist only the immutable result address, never its original grants,
    // a staged input, or a request to create.
    var saved by rememberSaveable(pin?.sha,project){mutableStateOf<String?>(null)}
    var importSource by remember{mutableStateOf<Uri?>(null)}
    var importTrust by remember{mutableStateOf<Uri?>(null)}
    var imported by rememberSaveable{mutableStateOf<String?>(null)}
    var resumed by remember(owner){mutableStateOf(owner.currentState.isAtLeast(Lifecycle.State.RESUMED))}
    fun foreground()=!activity.isFinishing&&!activity.isDestroyed&&owner.currentState.isAtLeast(Lifecycle.State.RESUMED)
    val running by rememberUpdatedState(active)
    DisposableEffect(owner,pin,project){
        val observer=LifecycleEventObserver{_,event->when(event){
            Lifecycle.Event.ON_RESUME->resumed=true
            Lifecycle.Event.ON_PAUSE->{resumed=false;running?.cancel()}
            else->Unit
        }}
        owner.addObserver(observer)
        onDispose{
            owner.removeObserver(observer)
            running?.cancel()
        }
    }
    BackHandler(enabled=active!=null){active?.cancel()}
    fun runSelected(chosen:CreatorSelection){
        if(active!=null||picking||!foreground())return
        val signal=CancellationSignal()
        active=signal
        status="Checking the selected Knowledge…"
        scope.launch{
            var verified=false
            try{
                val (receiver,result)=withContext(Dispatchers.IO){
                    val exact=NexusApprovedCreateEdition.open(app,"E09",pin,signal)
                    val ready=when(chosen){
                        is CreatorSelection.Picked->NexusSignedCreatorTask.prepare(app,exact,project,chosen.uri,signal)
                        is CreatorSelection.Saved->NexusSignedCreatorTask.prepare(app,exact,project,chosen.row,signal)
                    }
                    ready.use{task->
                        signal.throwIfCanceled()
                        verified=true
                        exact to task.run(app,signal){step->
                            scope.launch{if(active===signal&&!signal.isCanceled)status=step}
                        }
                    }
                }
                if(active===signal){
                    saved=JSONObject().put("namespace",result.id).put("sha256",result.sha)
                        .put("revision",result.revision).put("key",result.key)
                        .put("producer",receiver.sha).toString()
                    status="Knowledge saved privately."
                }
            }catch(stop:CancellationException){signal.cancel();throw stop}
            catch(_:OperationCanceledException){status="Stopped. Completed work was kept."}
            catch(blocked:NexusApprovedCreateEdition.Unavailable){status=blocked.message.orEmpty()}
            catch(_:NexusIntegratedExecutables.OrdinaryEditionChanged){status="The Creator edition changed. Choose Knowledge for the current edition."}
            catch(_:LinkageError){status="Creator needs the matching installed native runtime."}
            catch(_:Exception){status=when{
                signal.isCanceled->"Stopped. Completed work was kept."
                !verified->"This file is not an approved Creator task for this edition and project, or its exact revision is unavailable."
                else->"This Creator task could not finish. Check its approval, originals and available space."
            }}finally{if(active===signal)active=null}
        }
    }

    val picker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        val expected=picking
        picking=false
        if(expected&&uri!=null){
            selection=CreatorSelection.Picked(uri)
            status=""
        }
    }
    val externalPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null){importSource=uri;imported=null;status=""}
    }
    val publicTrustPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null){importTrust=uri;status=""}
    }
    fun importMethodology(){
        val source=importSource?:return
        val trust=importTrust
        if(active!=null||picking||!foreground())return
        val signal=CancellationSignal();active=signal;status="Verifying the signed Methodology…"
        scope.launch{
            try{
                val row=withContext(Dispatchers.IO){
                    val admission=if(trust!=null)NexusNativeTaskOptions.parse(NexusNativeMigration.readText(app,trust,signal))
                    else{
                        val producer=NexusApprovedCreateEdition.open(app,"E09",pin,signal)
                        NexusIntegratedExecutables.retained(app,producer).admission
                    }
                    NexusKnowledgeFiles.importMethodology(app,source,admission,signal)
                }
                imported=JSONObject().put("namespace",row.getString("namespace")).put("sha256",row.getString("sha256")).toString()
                status="Independent Methodology saved in Knowledge."
            }catch(stop:CancellationException){signal.cancel();throw stop}
            catch(_:OperationCanceledException){status="Import stopped. Existing Knowledge is unchanged."}
            catch(failure:Exception){status=failure.message?:"Could not import the signed Methodology."}
            finally{if(active===signal)active=null}
        }
    }
    val idle=active==null&&!picking&&resumed

    Surface(Modifier.fillMaxSize()){
        Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement=Arrangement.spacedBy(10.dp)){
            TextButton(onClick={activity.finish()}){Text("‹  Back")}
            Text("Create Knowledge",style=MaterialTheme.typography.headlineSmall)
            OutlinedButton(enabled=idle,onClick={
                if(idle&&foreground())activity.startActivity(NexusFirstFilesActivity.firstCharacter(activity))
            }){Text("Create a Character")}
            Text("Start with a Character name and series, without an existing Knowledge file.")
            OutlinedButton(enabled=idle,onClick={
                if(idle&&foreground())activity.startActivity(android.content.Intent(activity,NexusNativeAcquisitionActivity::class.java)
                    .putExtra(NexusNativeAcquisitionActivity.EXTRA_PRIVATE_METHODOLOGY,true))
            }){Text("Create a Methodology")}
            Text("Use an authored Methodology document or independently approved comparative references. No existing K02 needed.")
            OutlinedButton(enabled=idle,onClick={
                if(idle&&foreground())activity.startActivity(android.content.Intent(activity,NexusNativeAcquisitionActivity::class.java)
                    .putExtra(NexusNativeAcquisitionActivity.EXTRA_PRIVATE_THEME,true))
            }){Text("Create a Theme")}
            Text("Create the native thematic systems, relationships and complete versions. No existing K03 needed.")
            OutlinedButton(enabled=idle,onClick={
                if(idle&&foreground())activity.startActivity(android.content.Intent(activity,NexusNativeAcquisitionActivity::class.java)
                    .putExtra(NexusNativeAcquisitionActivity.EXTRA_PRIVATE_STYLE,true))
            }){Text("Create an Art Style")}
            Text("Acquire independent visual grammar, complete references and construction studies. No existing K04 needed.")
            OutlinedButton(enabled=idle,onClick={
                if(idle&&foreground())activity.startActivity(android.content.Intent(activity,NexusNativeAcquisitionActivity::class.java)
                    .putExtra(NexusNativeAcquisitionActivity.EXTRA_PRIVATE_ARTIST,true))
            }){Text("Create an Artist")}
            Text("Acquire musical grammar, creative eras, audible studies and the artist's vocal package. No existing K05 needed.")
            OutlinedButton(enabled=idle,onClick={
                if(idle&&foreground())activity.startActivity(android.content.Intent(activity,NexusNativeAcquisitionActivity::class.java)
                    .putExtra(NexusNativeAcquisitionActivity.EXTRA_PRIVATE_MOTION,true))
            }){Text("Create a Motion")}
            Text("A complete cycle, finite action or continuously responsive native behavior. No existing K06 or Character needed.")

            OutlinedButton(enabled=idle,onClick={externalPicker.launch(arrayOf(NexusAsterionPackage.MIME,"application/octet-stream"))}){
                Text("Import a finished Methodology")
            }
            importSource?.let{
                Text("Signed K02 selected. Its own native operations will be preserved.")
                TextButton(enabled=idle,onClick={publicTrustPicker.launch(arrayOf("application/json","text/plain"))}){
                    Text(if(importTrust==null)"Choose publisher public trust (optional if already approved)" else "Change selected public trust")
                }
                Button(enabled=idle,onClick={importMethodology()}){Text("Verify and save Methodology")}
            }
            imported?.let{token->
                TextButton(enabled=idle,onClick={
                    scope.launch{
                        try{
                            val next=readResultWindow{
                                val key=JSONObject(token)
                                val row=NexusKnowledgeFiles.resolve(app,key.getString("namespace"),key.getString("sha256"))
                                require(row.getString("profile")=="K02")
                                NexusKnowledgeFiles.opening(activity,row)
                            }
                            if(foreground()&&imported==token)activity.startActivity(next)
                        }catch(stop:CancellationException){throw stop}
                        catch(_:Exception){status="Could not reopen the exact imported Methodology."}
                    }
                }){Text("Open imported Methodology")}
            }
            Text(NexusSignedCreatorTask.outputs.filterNot{it=="K06"}.joinToString(" · "){
                NexusInitialBaselines.profiles.getValue(it)
            },style=MaterialTheme.typography.bodyMedium)
            Text("Create with signed Knowledge. The file sets what to create and provides the originals.")
            NexusInlineVisualKnowledge(idle,project,NexusSignedCreatorTask.carriers,selectionOnly=true){choice->
                if(idle&&foreground()){selection=CreatorSelection.Saved(choice);status=""}
            }
            TextButton(enabled=idle,onClick={
                if(!idle||!foreground())return@TextButton
                picking=true
                try{picker.launch(arrayOf(NexusAsterionPackage.MIME,"application/octet-stream"))}
                catch(_:android.content.ActivityNotFoundException){picking=false;status="No Knowledge file picker is available."}
            }){Text("Choose Knowledge from storage")}
            selection?.let{chosen->
                Text(when(chosen){
                    is CreatorSelection.Picked->"Knowledge file selected"
                    is CreatorSelection.Saved->chosen.row.label
                })
                Button(enabled=idle,onClick={
                    if(idle&&selection===chosen&&foreground())runSelected(chosen)
                }){Text("Run")}
            }
            if(active!=null)TextButton(onClick={active?.cancel()}){Text("Stop")}
            if(status.isNotBlank())Text(status)
            saved?.let{token->
                TextButton(enabled=idle,onClick={
                    scope.launch{
                        try{
                            val next=readResultWindow{
                                val key=JSONObject(token)
                                val row=NexusKnowledgeFiles.resolve(app,key.getString("namespace"),key.getString("sha256"))
                                val ref=NexusResultIndex.knowledge(row)
                                require(ref.key==key.getString("key")&&ref.revision==key.getString("revision")&&
                                    ref.project.orEmpty()==project&&row.getString("producerSha256")==key.getString("producer")&&
                                    row.has("signedCreator"))
                                NexusResultIndex.resolve(app,ref)
                                NexusKnowledgeFiles.opening(activity,row).putExtra("project",ref.project)
                            }
                            if(foreground()&&saved==token)activity.startActivity(next)
                        }catch(stop:CancellationException){throw stop}
                        catch(_:Exception){status="Could not reopen the exact saved Knowledge. No other revision was opened."}
                    }
                }){Text("Open saved Knowledge")}
            }
            TextButton(enabled=idle,onClick={
                activity.startActivity(NexusExecutableResultsActivity.knowledgeHistory(activity,project))
            }){Text("Saved Knowledge")}
        }
    }
}
