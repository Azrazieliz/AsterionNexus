package com.asterion.nexus

import android.app.Activity
import android.content.Intent
import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject

/** The normal E09 chooser operates on actual file derivatives. Automation's
 * E08/K07 are never offered here; machine construction routes are untouched. */
internal object NexusAstraCreatorChoices{
    val knowledge=listOf("K01","K02","K03","K04","K05","K06")
    val executables=listOf("E01","E02","E03","E04","E05","E06","E07","E09")
    fun label(profile:String)=when(profile){
        "E01"->"Illustration";"E02"->"Realistic image";"E03"->"3D creation";"E04"->"Animation"
        "E05"->"Music";"E06"->"Voice";"E07"->"Writing";"E09"->"File creator"
        else->NexusInitialBaselines.profiles[profile]?:profile
    }
    fun choices(family:String)=if(family=="Knowledge")knowledge else executables
    fun filename(profile:String)=label(profile).replace(" ","-")+".asterion"
}

@Composable
internal fun NexusAstraCreator(host:Activity,project:String="",onTraining:()->Unit){
    val app=host.applicationContext
    val scope=rememberCoroutineScope()
    var operation by rememberSaveable{mutableStateOf("Create")}
    var family by rememberSaveable{mutableStateOf("Knowledge")}
    var knowledge by rememberSaveable{mutableStateOf("K01")}
    var executable by rememberSaveable{mutableStateOf("E01")}
    val profile=if(family=="Knowledge")knowledge else executable
    var choose by rememberSaveable{mutableStateOf(false)}
    var output by rememberSaveable{mutableStateOf(false)}
    var original by rememberSaveable{mutableStateOf(true)}
    var name by rememberSaveable{mutableStateOf("")}
    var editName by rememberSaveable{mutableStateOf(false)}
    var evidence by rememberSaveable{mutableStateOf(false)}
    var improve by rememberSaveable{mutableStateOf(false)}
    var importUri by rememberSaveable{mutableStateOf<String?>(null)}
    var trustUri by rememberSaveable{mutableStateOf<String?>(null)}
    var requestId by rememberSaveable{mutableStateOf<String?>(null)}
    var workId by rememberSaveable{mutableStateOf<String?>(null)}
    var workPhase by rememberSaveable{mutableStateOf("")}
    var resultWire by rememberSaveable{mutableStateOf<String?>(null)}
    var result by remember{mutableStateOf<JSONObject?>(null)}
    var notice by rememberSaveable{mutableStateOf("")}
    var running by remember{mutableStateOf<CancellationSignal?>(null)}
    val active by rememberUpdatedState(running)
    DisposableEffect(Unit){onDispose{active?.cancel()}}
    val contextualChrome=LocalNexusContextualChrome.current
    val contextual=choose||output||evidence||improve||(profile=="K01"&&operation=="Create"&&original&&editName)
    DisposableEffect(contextual){contextualChrome(contextual);onDispose{contextualChrome(false)}}
    val idle=running==null&&workId==null
    fun reset(){notice="";requestId=null;workId=null;workPhase="";resultWire=null;result=null;importUri=null;trustUri=null}
    fun direct(type:String,mode:String){
        host.startActivity(NexusKnowledgeCreationActivity.directAuthor(host,type,project,mode))
    }
    fun launchProfile(){
        if(!idle)return
        when {
            family=="Executable"&&operation=="Create"->{
                val signal=CancellationSignal();running=signal;notice="Checking the exact learned edition…"
                scope.launch{
                    try{
                        val ready=withContext(Dispatchers.IO){NexusExecutableInitialReadiness.prepare(app,profile,signal)}
                        if(ready.revision!=null){
                            val binding=ready.revision.binding
                            host.startActivity(Intent(host,NexusNativeAsterionActivity::class.java)
                                .setData(NexusPrivateReviewSource.uri(host,binding)))
                            notice=ready.detail
                        }else{
                            // A fresh profile with no learned evidence must
                            // actually acquire its own skills before signing.
                            // The normal Train route owns the acquisition
                            // and automatic exact preparation; the historic
                            // sixteen-role benchmark is not an issuance gate.
                            notice=ready.detail
                            host.startActivity(NexusExecutableLearningActivity.training(host,profile,project.takeIf{it.isNotBlank()}))
                        }
                    }catch(e:CancellationException){signal.cancel();throw e}
                    catch(e:Exception){notice=e.message?:"The retained edition could not be prepared."}
                    catch(_:LinkageError){notice="The native runtime could not prepare the executable."}
                    finally{if(running===signal)running=null}
                }
            }
            family=="Executable"&&operation=="Acquire"->host.startActivity(NexusExecutableLearningActivity.training(host,profile,project.takeIf{it.isNotBlank()}))
            family=="Executable"&&operation=="Improve"->{
                val signal=CancellationSignal();running=signal;notice="Opening exact Executable…"
                scope.launch{
                    try{
                        val binding=withContext(Dispatchers.IO){NexusAstraWritingPlanning.pin(app,profile,signal)}
                        host.startActivity(Intent(host,NexusNativeAsterionActivity::class.java).setData(NexusPrivateReviewSource.uri(host,binding)))
                        notice=""
                    }catch(e:CancellationException){signal.cancel();throw e}
                    catch(e:Exception){notice=e.message?:"The active Executable is unavailable."}
                    finally{if(running===signal)running=null}
                }
            }
            operation=="Improve"->improve=true
            profile=="K01"&&operation=="Create"&&original->{
                val id=requestId?:java.util.UUID.randomUUID().toString().also{requestId=it}
                val signal=CancellationSignal();running=signal;notice="Preparing original character…"
                scope.launch{
                    try{workId=withContext(Dispatchers.IO){NexusOriginalInitiative.enqueueAuthoredCharacter(app,name,"",project,signal,id)}
                        notice="Original character creation is scheduled. Its exact Knowledge will be issued after construction."
                    }catch(e:CancellationException){signal.cancel();throw e}
                    catch(e:Exception){notice=e.message?:"The original character producer is unavailable."}
                    finally{if(running===signal)running=null}
                }
            }
            profile=="K01"->direct("K01","character")
            profile=="K02"&&operation=="Create"->direct("K02","written")
            profile=="K02"&&operation=="Acquire"->evidence=true
            profile=="K03"&&operation=="Create"->direct("K03","concept")
            profile=="K04"||profile=="K05"->direct(profile,"references")
            profile=="K06"&&operation=="Create"->direct("K06","concept")
            else->host.startActivity(NexusKnowledgeCreationActivity.references(host,profile,project))
        }
    }
    LaunchedEffect(workId){
        val id=workId?:return@LaunchedEffect
        while(isActive&&workId==id){
            try{
                val exact=withContext(Dispatchers.IO){
                    val state=NexusOriginalInitiative.authoredCharacterStatus(app,id)
                    val key=state?.optString("identityKey").orEmpty()
                    val owner=state?.optString("project").orEmpty()
                    val issued=if(key.isNotBlank()&&owner.isNotBlank())
                        NexusOriginalCharacterDesign.workingKnowledge(app,owner,key,CancellationSignal())else null
                    state to issued
                }
                if(exact.second!=null){
                    result=exact.second
                    resultWire=JSONObject().put("namespace",exact.second!!.getString("namespace")).put("sha",exact.second!!.getString("sha256")).toString()
                    notice="Character Knowledge saved.";workId=null;break
                }
                exact.first?.let{state->
                    workPhase=state.optString("phase")
                    val detail=state.optString("detail")
                    notice=if(detail.isNotBlank())detail else if(state.optString("phase")=="finished")"Original design retained; constructing Character Knowledge."
                        else "Original character · "+state.optString("phase").ifBlank{"waiting"}
                }
            }catch(e:CancellationException){throw e}
            catch(_:Exception){notice="The exact character operation will be checked again."}
            delay(1800L)
        }
    }
    LaunchedEffect(resultWire){
        val retained=resultWire?.let(::JSONObject)?:return@LaunchedEffect
        try{result=withContext(Dispatchers.IO){NexusKnowledgeFiles.resolve(app,retained.getString("namespace"),retained.getString("sha"))}}
        catch(e:CancellationException){throw e}catch(_:Exception){notice="The saved exact revision is unavailable. No substitute was opened."}
    }
    val importPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){
        if(it!=null){runCatching{NexusRetainedRead.retain(app,it)};importUri=it.toString();notice=""}
    }
    val trustPicker=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){
        if(it!=null){runCatching{NexusRetainedRead.retain(app,it)};trustUri=it.toString();notice=""}
    }
    fun acquireMethodology(){
        val document=importUri?:return
        val signal=CancellationSignal();running=signal;notice="Verifying authored Methodology…"
        scope.launch{
            try{
                val row=withContext(Dispatchers.IO){
                    val admission=trustUri?.let{NexusNativeTaskOptions.parse(NexusNativeMigration.readText(app,Uri.parse(it),signal))}
                        ?:NexusIntegratedExecutables.retained(app,NexusApprovedCreateEdition.open(app,"E09",null,signal)).admission
                    NexusKnowledgeFiles.importMethodology(app,Uri.parse(document),admission,signal)
                }
                result=row;resultWire=JSONObject().put("namespace",row.getString("namespace")).put("sha",row.getString("sha256")).toString()
                notice="Methodology saved.";evidence=false
            }catch(e:CancellationException){signal.cancel();throw e}
            catch(e:Exception){notice=e.message?:"Could not verify the exact authored file."}
            finally{if(running===signal)running=null}
        }
    }
    if(improve){
        AstraExactSelector(host,profile,onClose={improve=false}){item->
            scope.launch{
                try{
                    val exact=withContext(Dispatchers.IO){NexusKnowledgeFiles.resolve(app,item.ref.id,item.ref.sha)}
                    host.startActivity(NexusKnowledgeCreationActivity.develop(host,exact));improve=false
                }catch(e:CancellationException){throw e}catch(e:Exception){notice=e.message?:"The selected exact Knowledge cannot be developed."}
            }
        };return
    }
    if(evidence){
        BackHandler{if(running!=null)running?.cancel()else evidence=false}
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){Text("Acquire Methodology",Modifier.weight(1f),style=MaterialTheme.typography.headlineSmall)
                AstraPlainAction("Close",running==null){evidence=false}}
            Spacer(Modifier.height(20.dp));AstraPlainAction(if(importUri==null)"Choose authored .asterion file" else "Change authored file",running==null){importPicker.launch(arrayOf(NexusAsterionPackage.MIME,"application/octet-stream"))}
            AstraPlainAction(if(trustUri==null)"Publisher admission if needed" else "Change publisher admission",running==null){trustPicker.launch(arrayOf("application/json","text/plain","application/octet-stream"))}
            Text("The file supplies its own functions and controls. The exact authored source is verified before it is saved.",color=NexusVisual.muted)
            if(notice.isNotBlank())Text(notice,Modifier.padding(vertical=12.dp))
            if(running!=null)AstraPlainAction("Stop"){running?.cancel()}
            else AstraPlainAction("Acquire  →",importUri!=null,true,onClick=::acquireMethodology)
        };return
    }
    if(output||choose){
        BackHandler{output=false;choose=false}
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(20.dp)){
            Row(verticalAlignment=Alignment.CenterVertically){Text(if(output)"File output" else "Derivative",Modifier.weight(1f),style=MaterialTheme.typography.headlineSmall)
                AstraPlainAction("Close"){output=false;choose=false}}
            Spacer(Modifier.height(32.dp))
            if(choose){
                for(type in NexusAstraCreatorChoices.choices(family))AstraPlainAction(type+"  "+NexusAstraCreatorChoices.label(type),primary=profile==type){
                    if(family=="Knowledge")knowledge=type else executable=type;editName=false;reset();choose=false
                }
            }else{
                AstraQuietLabel(family);Spacer(Modifier.height(10.dp));Text(profile+" "+NexusAstraCreatorChoices.label(profile),style=MaterialTheme.typography.headlineSmall)
                if(profile=="K01")Text(if(original)"Original / Name optional" else "Existing identity / verified research",color=NexusVisual.muted)
                Spacer(Modifier.height(32.dp));AstraQuietLabel("File type");Spacer(Modifier.height(10.dp));Text(".asterion",style=MaterialTheme.typography.headlineSmall)
                Text(if(family=="Knowledge")"Preserve the exact derivative’s native contents and applicable representations." else "Preserve the exact executable identity, learned state and revisions.",
                    Modifier.padding(top=16.dp),color=NexusVisual.muted)
                AstraPlainAction("Done",primary=true){output=false}
            }
        };return
    }
    BackHandler(enabled=editName){editName=false}
    Column(Modifier.fillMaxSize().imePadding().verticalScroll(rememberScrollState()).padding(horizontal=20.dp,vertical=10.dp)){
        AstraLocalTabs(listOf("Create","Acquire","Improve"),operation,idle){operation=it;editName=false;reset()}
        Spacer(Modifier.height(35.dp));AstraQuietLabel("File family");Spacer(Modifier.height(10.dp))
        AstraLocalTabs(listOf("Knowledge","Executable"),family,idle){family=it;editName=false;reset()}
        Spacer(Modifier.height(35.dp));AstraQuietLabel("Derivative")
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
            Text(profile+" "+NexusAstraCreatorChoices.label(profile),Modifier.weight(1f).padding(vertical=10.dp),style=MaterialTheme.typography.headlineSmall,color=NexusVisual.text)
            AstraPlainAction("Change",idle){choose=true}
        }
        if(profile=="K01"&&operation=="Create"){
            AstraLocalTabs(listOf("Original","Existing identity"),if(original)"Original" else "Existing identity",idle){original=it=="Original";editName=false;reset()}
            if(original){
                if(editName){
                    AstraPlainField(name,{name=it;reset()},"Name (optional)")
                    AstraPlainAction("Done",idle){editName=false}
                }
                else AstraPlainAction(name.ifBlank{"Name optional"},idle){editName=true}
            }
        }
        if(profile=="K03"&&operation=="Create"){
            AstraPlainAction("Construct a Theme with references",idle){direct("K03","references")}
        }
        Spacer(Modifier.height(44.dp));AstraQuietLabel("Output")
        Row(verticalAlignment=Alignment.CenterVertically){
            Text(NexusAstraCreatorChoices.filename(profile),Modifier.weight(1f).clickable{output=true}.padding(vertical=14.dp),
                color=NexusVisual.accent,style=MaterialTheme.typography.titleMedium)
            NexusFloatingAction("Filter","Native file output"){output=true}
        }
        if(notice.isNotBlank())Text(notice,Modifier.padding(vertical=8.dp),color=NexusVisual.muted)
        result?.let{row->AstraPlainAction("Open "+NexusAstraCreatorChoices.label(row.getString("profile")),true,true){
            host.startActivity(NexusKnowledgeFiles.opening(host,row))
        }}
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
            when{
                running!=null->AstraPlainAction("Pause"){running?.cancel()}
                workId!=null->{
                    val id=workId!!
                    if(workPhase=="paused")AstraPlainAction("Resume"){
                        scope.launch{withContext(Dispatchers.IO){NexusOriginalInitiative.resumeObjective(app,id);NexusInitiativeWorker.nudge(app,"creative")};workPhase=""}
                    }else if(workPhase in setOf("unfinished","withdrawn"))AstraPlainAction("New file"){reset()}
                    else if(workPhase!="finished")AstraPlainAction("Pause"){
                        scope.launch{withContext(Dispatchers.IO){NexusOriginalInitiative.pauseObjective(app,id)};workPhase="paused"}
                    }else Text("Constructing",color=NexusVisual.muted)
                }
                result!=null->AstraPlainAction("New file",primary=true){reset()}
                else->AstraPlainAction("$operation  →",idle,true,onClick=::launchProfile)
            }
        }
        Spacer(Modifier.height(22.dp))
    }
}
