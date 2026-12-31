package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.Alignment
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import com.asterion.art.creation.DurableWorkspace
import com.asterion.art.creation.ProductionProject
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

internal object NexusAstraProfiles {
    data class Mode(val id:String,val title:String,val profile:String)
    fun modes(specialist:String)=when(specialist){
        "Executables"->NexusInitialBaselines.profiles.filterKeys{it.startsWith("E")}.map{(code,name)->Mode(code,name,code)}
        "Knowledge"->NexusInitialBaselines.profiles.filterKeys{it.startsWith("K")}.map{(code,name)->Mode(code,if(code=="K02")"Originals and methodologies" else name,code)}
        "Sound"->listOf(Mode("music","Music and sound effects","E05"),Mode("voice","Voice","E06"))
        "Writer"->listOf(Mode("writing","Writing","E07"))
        "Foundry"->listOf(Mode("geometry","3D construction","E03"),Mode("animation","Animation","E04"))
        else->listOf(Mode("anime","Artwork","E01"),Mode("realistic","Realistic artwork","E02"),
            Mode("originals","Originals and methodologies","K02"),Mode("temporal","Animated artwork and animation","E04"))
    }
}

/** Application workflow context around the existing native derivative UI.
 * No specialist Activity, second renderer, copied native Laboratory or model
 * service is launched. Projects retain donor identities and are optional. */
@Composable internal fun NexusAstraPane(specialist:String,modifier:Modifier=Modifier,cloudAccount:String="",onSpecialist:(String)->Unit){
    val activity=LocalContext.current as Activity
    val prefs=remember(activity){activity.getSharedPreferences("nexus_astra_workspaces",Context.MODE_PRIVATE)}
    // Ordinary restored legacy categories migrate to their actual profiles.
    // An explicit historical reopen keeps its original inspected context
    // through this composition even after the restore marker is consumed.
    val legacyRoute=remember(specialist){specialist in setOf("Art","Sound","Writer","Foundry")&&
        prefs.getString("restoreSpecialist",null)!=specialist}
    if(legacyRoute){
        LaunchedEffect(specialist){
            val oldModes=NexusAstraProfiles.modes(specialist)
            val chosen=oldModes.firstOrNull{it.id==prefs.getString("mode:$specialist",null)}?:oldModes.first()
            val target=if(chosen.profile.startsWith("K"))"Knowledge" else "Executables"
            val project=prefs.getString("project","").orEmpty()
            val old=NexusAstraRecents.workspaceKey(specialist,chosen.id,project)
            val direct=NexusAstraRecents.workspaceKey(target,chosen.profile,project)
            val edit=prefs.edit().putString("restoreSpecialist",target).putString("restoreMode",chosen.profile)
                .putString("restoreProject",project)
            // Existing direct-profile state takes precedence; historical
            // inspected references and original keys stay readable.
            if(!prefs.contains("file:$direct")&&prefs.contains("file:$old")){
                edit.putString("file:$direct",prefs.getString("file:$old",""))
                    .putString("revision:$direct",prefs.getString("revision:$old",null))
                    .putBoolean("exact:$direct",prefs.getBoolean("exact:$old",false))
            }
            check(edit.commit())
            onSpecialist(target)
        }
        Box(modifier.fillMaxWidth().padding(16.dp)){LinearProgressIndicator(Modifier.fillMaxWidth())}
        return
    }
    val scope=rememberCoroutineScope()
    val modes=remember(specialist){NexusAstraProfiles.modes(specialist)}
    val executables=specialist=="Executables"
    val directRoster=executables||specialist=="Knowledge"
    var restoring by remember(specialist){mutableStateOf(prefs.getString("restoreSpecialist",null)==specialist)}
    var modeId by rememberSaveable(specialist){mutableStateOf(
        if(directRoster&&!restoring)"" else prefs.getString("mode:$specialist",modes.first().id).orEmpty())}
    val choosingExecutable=directRoster&&!restoring&&modes.none{it.id==modeId}
    val mode=modes.firstOrNull{it.id==modeId}?:modes.first()
    val integrated=mode.profile in NexusIntegratedExecutables.profiles
    var projectId by rememberSaveable{mutableStateOf(prefs.getString("project","").orEmpty())}
    val workspace=NexusAstraRecents.workspaceKey(specialist,mode.id,projectId)
    // Keep this state above the early returns. A late document grant must
    // also lose authority to redirect the screen when the chooser opens.
    val activeWorkspace by rememberUpdatedState(workspace.takeUnless{choosingExecutable||restoring})
    if(choosingExecutable){
        if(executables)NexusExecutableChooser(modes,modifier){chosen->modeId=chosen.id}
        else LazyColumn(modifier,contentPadding=PaddingValues(16.dp)){
            items(modes,key={it.id}){chosen->TextButton(onClick={modeId=chosen.id}){Text(chosen.title)}}
        }
        return
    }
    // Preferences own workspace selection; saved composition state cannot
    // restore a different project's file over an explicitly chosen recent.
    // A cached URI is not proof that the permanent producer is still current.
    // Mount it only after the native edition has been checked at this entry.
    // An explicitly reopened revision is distinct from the ordinary
    // operational edition. Restore the exact file instead of looking up latest.
    var exactSelection by remember(workspace){mutableStateOf(prefs.getBoolean("exact:$workspace",false))}
    var selectedUri by remember(workspace){mutableStateOf(
        if(integrated&&!exactSelection)"" else prefs.getString("file:$workspace","").orEmpty())}
    var selectedRevision by remember(workspace){mutableStateOf(
        if(integrated&&!exactSelection)null else prefs.getString("revision:$workspace",null))}
    var selectionVersion by remember(workspace){mutableIntStateOf(0)}
    var pendingWorkspace by rememberSaveable{mutableStateOf<String?>(null)}
    LaunchedEffect(specialist){
        if(restoring){
            val restored=prefs.getString("restoreMode",null)
            if(modes.any{it.id==restored}){
                val nextMode=checkNotNull(restored)
                val nextProject=prefs.getString("restoreProject","").orEmpty()
                val nextWorkspace=NexusAstraRecents.workspaceKey(specialist,nextMode,nextProject)
                if(nextWorkspace==workspace){
                    exactSelection=prefs.getBoolean("exact:$nextWorkspace",false)
                    selectedUri=prefs.getString("file:$nextWorkspace","").orEmpty()
                    selectedRevision=prefs.getString("revision:$nextWorkspace",null);selectionVersion++
                }
                modeId=nextMode;projectId=nextProject
            }
            prefs.edit().remove("restoreSpecialist").remove("restoreMode").remove("restoreProject").remove("restoreFile").apply()
            restoring=false
        }
    }
    // A previous saveable workspace must never briefly open its old file
    // while an exact cross-specialist history selection is being restored.
    if(restoring){
        Box(modifier.fillMaxWidth().padding(16.dp)){LinearProgressIndicator(Modifier.fillMaxWidth())}
        return
    }
    LaunchedEffect(mode.id,projectId){prefs.edit().putString("mode:$specialist",mode.id).putString("project",projectId).apply()}
    if(integrated&&!exactSelection){
        NexusExecutableEntry(activity,mode,projectId,cloudAccount,modifier,
            fromRoster=executables,alternateModes=if(executables)emptyList() else modes.takeIf{it.size>1}.orEmpty(),
            onMode={modeId=it.id},onBack={if(executables)modeId="" else onSpecialist("Executables")})
        return
    }
    var resume by remember(workspace){mutableStateOf<NexusAstraRecents.Entry?>(null)}
    var chooseMode by remember{mutableStateOf(false)}
    var chooseProject by remember{mutableStateOf(false)}
    var projectFilter by remember{mutableStateOf("")}
    var showProjectFiles by key(workspace){rememberSaveable{mutableStateOf(false)}}
    val projectQuerySaver=remember{androidx.compose.runtime.saveable.Saver<String,String>(
        save={value->value.takeIf{NexusNavigationFrame.validQuery(it)}},restore={it}
    )}
    var projectFileQuery by key(workspace){rememberSaveable(stateSaver=projectQuerySaver){mutableStateOf("")}}
    var retainedProjectFiles by remember(projectId){mutableStateOf<List<NexusAstraRecents.Entry>>(emptyList())}
    var creatingProject by remember{mutableStateOf(false)}
    var projectName by rememberSaveable{mutableStateOf("")}
    var projects by remember{mutableStateOf<List<ProductionProject>>(emptyList())}
    var failure by remember{mutableStateOf("")}
    var loading by remember{mutableStateOf(false)}
    var checkedEntry by remember(workspace){mutableStateOf(!integrated)}
    var checkingEdition by remember(workspace){mutableStateOf(false)}
    var integratedEpoch by remember(workspace){mutableIntStateOf(0)}
    val lifecycle=androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle,workspace){
        val observer=androidx.lifecycle.LifecycleEventObserver{_,event->
            if(event==androidx.lifecycle.Lifecycle.Event.ON_RESUME)integratedEpoch++
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer)}
    }
    fun clearSelection(){
        prefs.edit().remove("file:$workspace").remove("revision:$workspace").remove("exact:$workspace").apply()
        exactSelection=false;selectedUri="";selectedRevision=null
    }
    fun useIntelligence(selected:NexusIntegratedExecutables.Revision,explicit:Boolean=false){
        val uri=NexusPrivateReviewSource.uri(activity,selected.binding).toString()
        if(selectedUri!=uri||selectedRevision!=selected.binding.revision||exactSelection!=explicit){
            exactSelection=explicit
            selectedUri=uri;selectedRevision=selected.binding.revision;selectionVersion++
            prefs.edit().putString("file:$workspace",uri).putString("revision:$workspace",selectedRevision)
                .putBoolean("exact:$workspace",explicit).apply()
        }
    }
    LaunchedEffect(workspace,integratedEpoch,exactSelection){
        if(!integrated)return@LaunchedEffect
        if(exactSelection){checkedEntry=true;return@LaunchedEffect}
        // The direct production forms own their exact native sessions.
        // Show a deliberate entry rather than loading a second resident
        // package behind them. Recheck any separately opened full workspace.
        if(NexusFirstUse.directTarget(mode.profile)!=null&&selectedUri.isEmpty()){
            checkedEntry=true
            return@LaunchedEffect
        }
        val signal=android.os.CancellationSignal()
        checkingEdition=true
        try{
            // The empty landing page owns reconciliation and edition
            // preparation. Do not start a second preparation in the pane.
            val selected=withContext(Dispatchers.IO){
                val app=activity.applicationContext
                NexusIntegratedExecutables.current(app,mode.profile,signal)?.let{head->
                    NexusIntegratedExecutables.generalUse(app,head,signal)
                }
            }
            if(exactSelection)return@LaunchedEffect
            if(selected!=null)useIntelligence(selected)
            else{selectedUri="";selectedRevision=null}
        }catch(cancel:kotlinx.coroutines.CancellationException){signal.cancel();throw cancel}
        catch(_:LinkageError){
            if(!exactSelection){failure="The native runtime is unavailable.";selectedUri="";selectedRevision=null}
        }
        catch(problem:Exception){
            if(!exactSelection){failure=problem.message?:"Intelligence state unavailable";selectedUri="";selectedRevision=null}
        }
        finally{checkingEdition=false;checkedEntry=true}
    }
    // A card is an inspected reference, not a document grant. Recheck it
    // off the UI thread, and never fall back to a different or latest revision.
    LaunchedEffect(workspace,resume){
        val entry=resume?:return@LaunchedEffect
        try{
            withContext(Dispatchers.IO){
                require(NexusAstraRecents.sameWorkspace(workspace,entry.specialist,entry.mode,entry.project,entry.profile))
                val current=if(entry.project.isEmpty()) NexusAstraRecents.read(activity)
                    else NexusAstraRecents.projectFiles(activity,entry.project)
                require(entry in current){"The retained file changed. Choose it again."}
                require(NexusRetainedRead.has(activity,entry.uri)){"Read access expired. Choose the file again."}
            }
            if(selectedUri.isEmpty()&&pendingWorkspace==null){
                prefs.edit().putString("file:$workspace",entry.uri.toString())
                    .putString("revision:$workspace",entry.revision).putBoolean("exact:$workspace",true).apply()
                exactSelection=true
                selectedRevision=entry.revision;selectedUri=entry.uri.toString();selectionVersion++
                failure=""
            }
        }catch(e:kotlinx.coroutines.CancellationException){throw e}
        catch(e:Exception){failure=e.message.orEmpty().ifBlank{"This file could not be reopened."}}
        finally{resume=null}
    }
    val journal=remember(activity){DurableWorkspace(File(activity.filesDir,"art-reconstruction-v1"))}
    LaunchedEffect(journal){
        try{projects=withContext(Dispatchers.IO){journal.projects()}}
        catch(e:Exception){failure=e.message?:"Projects could not be opened"}
    }
    LaunchedEffect(projectId,selectedRevision,selectionVersion,showProjectFiles){
        if(projectId.isNotBlank()){
            try{retainedProjectFiles=withContext(Dispatchers.IO){NexusAstraRecents.projectFiles(activity,projectId)}}
            catch(e:kotlinx.coroutines.CancellationException){throw e}
            catch(e:Exception){failure=e.message?:"Retained project references unavailable"}
        }
    }
    if(showProjectFiles&&projectId.isNotBlank())AlertDialog(
        onDismissRequest={showProjectFiles=false},title={Text("Project files and revisions")},
        text={
            val rows=retainedProjectFiles.filter{
                NexusAstraRecents.matchesProjectQuery(projectFileQuery,it.specialist,it.mode,it.namespace,it.profile,it.revision)
            }
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
            OutlinedTextField(projectFileQuery,{projectFileQuery=it},singleLine=true,
                label={Text("Find specialist, file or revision")},modifier=Modifier.fillMaxWidth())
            LazyColumn(Modifier.fillMaxWidth().heightIn(max=440.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                item(key="retained-work"){
                    NexusRetainedWorkShelf(NexusResultIndex.Filter(project=projectId,query=projectFileQuery.take(256)),
                        "Outputs and Knowledge",epoch=integratedEpoch)
                }
                item(key="inspected"){
                    Text("All specialists · "+rows.size+" of "+retainedProjectFiles.size+" inspected references",style=MaterialTheme.typography.bodySmall)
                    if(rows.isEmpty())Text(if(retainedProjectFiles.isEmpty())"No inspected native files retained for this project yet." else "No matching retained references.")
                }
                items(rows,key={NexusAstraRecents.historyKey(it.uri.toString(),it.specialist,it.mode,it.project,it.namespace,it.revision)}){entry->
                    TextButton(enabled=!loading&&pendingWorkspace==null,onClick={
                        val requested=workspace
                        loading=true
                        scope.launch{
                            try{
                                val openApproved=withContext(Dispatchers.IO){
                                    NexusAstraRecents.approveProjectOpen(activity,entry)
                                }
                                if(activeWorkspace==requested){
                                    openApproved()
                                    // Never let a delayed provider grant overwrite
                                    // a different project the owner opened meanwhile.
                                    showProjectFiles=false;failure=""
                                    if(entry.specialist!=specialist)onSpecialist(entry.specialist)
                                    else{
                                        if(entry.mode==mode.id){
                                            exactSelection=true
                                            selectedUri=entry.uri.toString();selectedRevision=entry.revision;selectionVersion++
                                        }else modeId=entry.mode
                                        prefs.edit().remove("restoreSpecialist").remove("restoreMode")
                                            .remove("restoreProject").remove("restoreFile").apply()
                                    }
                                }
                            }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                            catch(e:Exception){if(activeWorkspace==requested)failure=e.message?:"Retained file no longer available"}
                            finally{loading=false}
                        }
                    }){
                        Column(Modifier.fillMaxWidth()){
                            Text(entry.namespace)
                            val title=NexusAstraProfiles.modes(entry.specialist).first{it.id==entry.mode}.title
                            Text(entry.specialist+" · "+title,style=MaterialTheme.typography.bodySmall)
                            Text(entry.profile+" · "+entry.revision.take(16),style=MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }
            }
        },confirmButton={TextButton(onClick={showProjectFiles=false}){Text("Close")}})
    val select=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        val requested=pendingWorkspace
        if(uri==null||requested==null){pendingWorkspace=null}
        else scope.launch {
            try{
                withContext(Dispatchers.IO){
                    NexusRetainedRead.retain(activity,uri)
                    prefs.edit().putString("file:$requested",uri.toString()).remove("revision:$requested")
                        .remove("exact:$requested").apply()
                }
                // A late picker result remains filed under the context
                // where it was launched. It cannot replace another project.
                if(requested==activeWorkspace){
                    exactSelection=false
                    selectedUri=uri.toString();selectedRevision=null;selectionVersion++
                    failure=""
                }
            }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
            catch(e:Exception){if(requested==activeWorkspace)failure=e.message?:"Read access could not be retained"}
            finally{if(pendingWorkspace==requested)pendingWorkspace=null}
        }
    }
    fun chooseFile(){
        if(pendingWorkspace!=null)return
        pendingWorkspace=workspace
        try{select.launch(arrayOf("*/*"))}
        catch(e:Exception){pendingWorkspace=null;failure=e.message?:"Document selection unavailable"}
    }
    if(chooseProject)AlertDialog(onDismissRequest={chooseProject=false},title={Text("Choose a project")},
        text={
            Column(verticalArrangement=Arrangement.spacedBy(8.dp)){
                Text("Choose where results belong before opening the tool. Nothing is moved or shared.",
                    style=MaterialTheme.typography.bodySmall)
                OutlinedTextField(projectFilter,{projectFilter=it.take(256)},singleLine=true,
                    label={Text("Find a project")},modifier=Modifier.fillMaxWidth())
                val matches=remember(projects,projectFilter){
                    projects.filter{projectFilter.isBlank()||it.name.contains(projectFilter.trim(),ignoreCase=true)}
                }
                LazyColumn(Modifier.heightIn(max=320.dp)){
                    item(key="independent"){
                        TextButton(onClick={projectId="";chooseProject=false;failure=""}){
                            Text(if(projectId.isEmpty())"Independent work · selected" else "Independent work")
                        }
                    }
                    items(matches,key={it.id}){project->
                        TextButton(onClick={projectId=project.id;chooseProject=false;failure=""},modifier=Modifier.fillMaxWidth()){
                            Text(project.name+if(project.id==projectId)" · selected" else "",
                                maxLines=2,overflow=TextOverflow.Ellipsis)
                        }
                    }
                    if(matches.isEmpty())item(key="empty"){
                        Text(if(projects.isEmpty())"No project has been created yet." else "No project matches.")
                    }
                }
            }
        },
        confirmButton={TextButton(onClick={chooseProject=false;creatingProject=true}){Text("New project")}},
        dismissButton={TextButton(onClick={chooseProject=false}){Text("Cancel")}})

    if(creatingProject)AlertDialog(onDismissRequest={creatingProject=false},title={Text("New project")},
        text={OutlinedTextField(projectName,{projectName=it},singleLine=true,label={Text("Name")})},
        confirmButton={TextButton(enabled=projectName.isNotBlank()&&!loading,onClick={
            loading=true;failure=""
            val name=projectName
            val requested=activeWorkspace
            scope.launch{
                try{
                    val (created,current)=withContext(Dispatchers.IO){
                        val created=journal.createProject(name)
                        created to journal.projects()
                    }
                    projects=current
                    if(activeWorkspace==requested)projectId=created.id
                    projectName="";creatingProject=false
                }catch(cancel:kotlinx.coroutines.CancellationException){throw cancel}
                catch(e:Exception){failure=e.message?:"Project could not be saved"}
                finally{loading=false}
            }
        }){Text("Create")}},dismissButton={TextButton(onClick={creatingProject=false}){Text("Cancel")}})
    BackHandler(enabled=executables&&selectedUri.isEmpty()&&pendingWorkspace==null){modeId=""}
    Column(modifier){
        if(LocalNexusChromeVisible.current&&selectedUri.isNotEmpty())Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).padding(horizontal=8.dp),
            horizontalArrangement=Arrangement.spacedBy(4.dp)){
            if(executables) TextButton(onClick={modeId=""},enabled=pendingWorkspace==null){Text("Executables · "+mode.profile)}
            else Box{
                TextButton(onClick={chooseMode=true}){Text(mode.title)}
                DropdownMenu(chooseMode,{chooseMode=false}){
                    modes.forEach{item->DropdownMenuItem(text={Text(item.title)},onClick={modeId=item.id;chooseMode=false})}
                }
            }
            TextButton(onClick={projectFilter="";chooseProject=true},enabled=pendingWorkspace==null,modifier=Modifier.widthIn(max=200.dp)){
                Text(if(projectId.isEmpty())"Independent work" else projects.firstOrNull{it.id==projectId}?.name?:"Retained project",
                    maxLines=1,overflow=TextOverflow.Ellipsis)
            }
            if(projectId.isNotBlank())TextButton(onClick={showProjectFiles=true}){Text("Files")}
            if(!integrated&&selectedUri.isNotEmpty())TextButton(onClick={chooseFile()}){Text("Change file")}
        }
        if(failure.isNotEmpty())Text(failure,color=MaterialTheme.colorScheme.error,modifier=Modifier.padding(8.dp))
        if(loading||checkingEdition)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(exactSelection&&(!NexusAstraRecents.validRevision(selectedRevision)||Uri.parse(selectedUri).scheme!="content")){
            Text("The saved revision is unavailable. No other revision was opened.",Modifier.padding(16.dp))
            TextButton(onClick=::clearSelection){Text("Back to workspace")}
        }else if(selectedUri.isNotEmpty()){
            val openedUri=selectedUri
            val openedVersion=selectionVersion
            key(workspace,openedUri,openedVersion){
                NexusEmbeddedNativeWorkspace(Uri.parse(openedUri),mode.profile,selectedRevision,projectId.takeIf{it.isNotBlank()},
                    Modifier.weight(1f).fillMaxWidth(),inspected={inspection->
                        if(selectedUri==openedUri&&selectionVersion==openedVersion){
                            if(!integrated)NexusAstraRecents.record(activity,Uri.parse(openedUri),specialist,mode.id,projectId,inspection)
                            selectedRevision=inspection.getString("revision")
                        }
                    }){
                    if(selectedUri==openedUri&&selectionVersion==openedVersion)clearSelection()
                }
            }
        }else if(!checkedEntry){
            Text("Checking the retained intelligence…",Modifier.padding(16.dp),style=MaterialTheme.typography.bodyMedium)
        }else{
            // The landing surface has work to do even without a project.
            // No stock imagery, fabricated work, or implicit compute action.
            val independent=remember(workspace,selectionVersion){
                if(projectId.isEmpty())NexusAstraRecents.read(activity) else emptyList()
            }
            val inspected=remember(workspace,independent,retainedProjectFiles){
                (if(projectId.isEmpty()) independent else retainedProjectFiles)
                    .asSequence().filter{!integrated&&
                        NexusAstraRecents.sameWorkspace(workspace,it.specialist,it.mode,it.project,it.profile)
                    }.take(4).toList()
            }
            val projectTitle=if(projectId.isEmpty())"Independent work"
                else projects.firstOrNull{it.id==projectId}?.name?:"Retained project"
            val idle=resume==null&&!loading&&!checkingEdition&&pendingWorkspace==null
            if(resume!=null)LinearProgressIndicator(Modifier.fillMaxWidth())
            LazyColumn(Modifier.weight(1f).fillMaxWidth(),
                contentPadding=PaddingValues(start=16.dp,end=16.dp,top=12.dp,bottom=100.dp),
                verticalArrangement=Arrangement.spacedBy(10.dp)){
                item(key="active"){
                    Surface(Modifier.fillMaxWidth(),shape=RoundedCornerShape(18.dp),color=NexusVisual.panel){
                        Column(Modifier.padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
                            Text(specialist,color=NexusVisual.muted,fontSize=13.sp)
                            Text(mode.title,color=NexusVisual.text,style=MaterialTheme.typography.headlineSmall,
                                fontWeight=FontWeight.SemiBold)
                            TextButton(onClick={projectFilter="";chooseProject=true},enabled=idle){
                                Text(projectTitle,maxLines=2,overflow=TextOverflow.Ellipsis)
                            }
                            if(mode.profile=="K02")Text(
                                "Review saved Methodology Knowledge or open an existing .asterion file.",
                                style=MaterialTheme.typography.bodySmall)
                            Button(onClick={chooseFile()},enabled=idle,modifier=Modifier.fillMaxWidth(),
                                colors=ButtonDefaults.buttonColors(containerColor=NexusVisual.silver,contentColor=NexusVisual.canvas)){
                                Text("Open .asterion file")
                            }
                            if(specialist=="Knowledge"){
                                TextButton(onClick={modeId=""},enabled=idle){Text("Knowledge")}
                                when(mode.profile){
                                    "K01"->Button(onClick={activity.startActivity(NexusKnowledgeCreationActivity.directAuthor(activity,"K01",projectId,"character"))},enabled=idle){Text("Create Character")}
                                    "K02"->Button(onClick={activity.startActivity(NexusKnowledgeCreationActivity.ordinary(activity,projectId))},enabled=idle){Text("Create or import Methodology")}
                                    "K03"->{
                                        Button(onClick={activity.startActivity(NexusKnowledgeCreationActivity.directAuthor(activity,"K03",projectId,"concept"))},enabled=idle){Text("Create Theme")}
                                        TextButton(onClick={activity.startActivity(NexusKnowledgeCreationActivity.directAuthor(activity,"K03",projectId,"references"))},enabled=idle){Text("Use references")}
                                    }
                                    "K04","K05"->Button(onClick={activity.startActivity(NexusKnowledgeCreationActivity.directAuthor(activity,mode.profile,projectId,"references"))},enabled=idle){Text("Create "+mode.title)}
                                    "K06"->{
                                        Button(onClick={activity.startActivity(NexusKnowledgeCreationActivity.directAuthor(activity,"K06",projectId,"concept"))},enabled=idle){Text("Create Motion")}
                                        TextButton(onClick={activity.startActivity(NexusKnowledgeCreationActivity.references(activity,"K06",projectId))},enabled=idle){Text("Use motion references")}
                                    }
                                }
                            }else TextButton(onClick={onSpecialist("Executables")},enabled=idle){Text("Executables")}
                            if(projectId.isNotBlank())TextButton(onClick={showProjectFiles=true},enabled=idle){
                                Text("All project files and revisions")
                            }
                        }
                    }
                }
                if(modes.size>1&&!executables)item(key="choose-tool"){
                    Box{
                        TextButton(onClick={chooseMode=true},enabled=idle){Text("Change tool")}
                        DropdownMenu(chooseMode,{chooseMode=false}){
                            modes.forEach{option->
                                DropdownMenuItem(text={Text(option.title)},enabled=option.id!=mode.id,
                                    onClick={modeId=option.id;chooseMode=false;failure=""})
                            }
                        }
                    }
                }
                if(mode.profile.startsWith("K"))item(key="saved-knowledge"){
                    NexusRetainedWorkShelf(NexusResultIndex.Filter(project=projectId,profile=mode.profile,knowledgeOnly=true),
                        "Saved "+mode.title,epoch=integratedEpoch)
                }
                if(inspected.isNotEmpty())item(key="reopen"){
                    Text("Resume a revision",style=MaterialTheme.typography.titleMedium,color=NexusVisual.text)
                }
                items(inspected,key={"recent:"+NexusAstraRecents.historyKey(it.uri.toString(),it.specialist,
                    it.mode,it.project,it.namespace,it.revision)}){entry->
                    Surface(Modifier.fillMaxWidth().clickable(enabled=idle){resume=entry},
                        shape=RoundedCornerShape(12.dp),color=NexusVisual.panel){
                        Column(Modifier.padding(14.dp)){
                            Text(entry.namespace,color=NexusVisual.text,maxLines=2,overflow=TextOverflow.Ellipsis)
                            Text(entry.profile+"  ·  "+entry.revision.take(16),color=NexusVisual.muted,fontSize=12.sp)
                        }
                    }
                }
            }
        }
    }
}

@Composable private fun NexusEmbeddedNativeWorkspace(uri:Uri,profile:String,expectedRevision:String?,project:String?,modifier:Modifier,inspected:(org.json.JSONObject)->Unit,onClose:()->Unit){
    val activity=LocalContext.current as Activity
    var controller by remember{mutableStateOf<NexusNativeSurface?>(null)}
    var pendingRequest by remember{mutableIntStateOf(-1)}
    val retainedState=rememberSaveable(uri.toString(),profile){Bundle().apply{
        expectedRevision?.let{putString("nexus.inspectedRevision",it)}
    }}
    val close by rememberUpdatedState(onClose)
    val onInspection by rememberUpdatedState(inspected)
    val interaction by rememberUpdatedState(LocalNexusContentInteraction.current)
    val picker=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){result->
        val request=pendingRequest;pendingRequest=-1
        if(request>=0)controller?.onActivityResult(request,result.resultCode,result.data)
    }
    val surface=remember(uri,profile,project){NexusNativeSurface(activity,Intent().setData(uri),{selection,request->
        pendingRequest=request;picker.launch(selection)
    },{close()},embedded=true,expectedProfile=profile,inspected={onInspection(it)},onInteraction={interaction()},productionProject=project)}
    DisposableEffect(surface){
        controller=surface
        onDispose{surface.saveState(retainedState);surface.close();if(controller===surface)controller=null}
    }
    AndroidView(factory={
        // rememberSaveable may restore a same-URI Bundle from an older visit.
        // An explicitly selected project revision wins over that navigation cache.
        expectedRevision?.let{retainedState.putString("nexus.inspectedRevision",it)}
        surface.create(retainedState);surface.content
    },modifier=modifier)
    BackHandler{close()}
}
