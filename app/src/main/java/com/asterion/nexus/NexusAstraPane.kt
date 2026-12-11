package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Bundle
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
@Composable internal fun NexusAstraPane(specialist:String,modifier:Modifier=Modifier,onSpecialist:(String)->Unit){
    val activity=LocalContext.current as Activity
    val prefs=remember(activity){activity.getSharedPreferences("nexus_astra_workspaces",Context.MODE_PRIVATE)}
    val scope=rememberCoroutineScope()
    val modes=remember(specialist){NexusAstraProfiles.modes(specialist)}
    var modeId by rememberSaveable(specialist){mutableStateOf(prefs.getString("mode:$specialist",modes.first().id).orEmpty())}
    val mode=modes.firstOrNull{it.id==modeId}?:modes.first()
    var projectId by rememberSaveable{mutableStateOf(prefs.getString("project","").orEmpty())}
    val workspace=NexusAstraRecents.workspaceKey(specialist,mode.id,projectId)
    // Preferences own workspace selection; saved composition state cannot
    // restore a different project's file over an explicitly chosen recent.
    var selectedUri by remember(workspace){mutableStateOf(prefs.getString("file:$workspace","").orEmpty())}
    var selectedRevision by remember(workspace){mutableStateOf(prefs.getString("revision:$workspace",null))}
    var selectionVersion by remember(workspace){mutableIntStateOf(0)}
    var pendingWorkspace by rememberSaveable{mutableStateOf<String?>(null)}
    var restoring by remember(specialist){mutableStateOf(prefs.getString("restoreSpecialist",null)==specialist)}
    LaunchedEffect(specialist){
        if(restoring){
            val restored=prefs.getString("restoreMode",null)
            if(modes.any{it.id==restored}){
                val nextMode=checkNotNull(restored)
                val nextProject=prefs.getString("restoreProject","").orEmpty()
                val nextWorkspace=NexusAstraRecents.workspaceKey(specialist,nextMode,nextProject)
                if(nextWorkspace==workspace){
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
    var chooseMode by remember{mutableStateOf(false)}
    var chooseProject by remember{mutableStateOf(false)}
    var showProjectFiles by remember{mutableStateOf(false)}
    var projectFileQuery by remember(projectId){mutableStateOf("")}
    var retainedProjectFiles by remember(projectId){mutableStateOf<List<NexusAstraRecents.Entry>>(emptyList())}
    var creatingProject by remember{mutableStateOf(false)}
    var projectName by rememberSaveable{mutableStateOf("")}
    var projects by remember{mutableStateOf<List<ProductionProject>>(emptyList())}
    var failure by remember{mutableStateOf("")}
    var loading by remember{mutableStateOf(false)}
    val journal=remember(activity){DurableWorkspace(File(activity.filesDir,"art-reconstruction-v1"))}
    LaunchedEffect(journal){
        try{projects=withContext(Dispatchers.IO){journal.projects()}}
        catch(e:Exception){failure=e.message?:"Projects could not be opened"}
    }
    LaunchedEffect(mode.id,projectId){prefs.edit().putString("mode:$specialist",mode.id).putString("project",projectId).apply()}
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
            Text("All specialists · "+rows.size+" of "+retainedProjectFiles.size+" inspected references",style=MaterialTheme.typography.bodySmall)
            if(rows.isEmpty())Text(if(retainedProjectFiles.isEmpty())"No inspected native files retained for this project yet." else "No matching retained references.")
            else LazyColumn(Modifier.fillMaxWidth().heightIn(max=360.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                items(rows,key={NexusAstraRecents.historyKey(it.uri.toString(),it.specialist,it.mode,it.project,it.namespace,it.revision)}){entry->
                    TextButton(onClick={
                        try{
                            NexusAstraRecents.activateProjectFile(activity,entry)
                            // Use the exact native revision; never substitute provider latest.
                            showProjectFiles=false;failure=""
                            if(entry.specialist!=specialist){
                                // Reuse the existing Astra destination and its
                                // exact stored restoration marker, not a second renderer.
                                onSpecialist(entry.specialist)
                            }else{
                                if(entry.mode==mode.id){selectedUri=entry.uri.toString();selectedRevision=entry.revision;selectionVersion++}
                                else modeId=entry.mode
                                prefs.edit().remove("restoreSpecialist").remove("restoreMode").remove("restoreProject").remove("restoreFile").apply()
                            }
                        }catch(e:Exception){failure=e.message?:"Retained file no longer available";showProjectFiles=false}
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
        val requested=pendingWorkspace;pendingWorkspace=null
        if(uri!=null&&requested!=null){
            // Retain genuine read access. Never claim a resumable workspace
            // if the selected provider cannot retain the document grant.
            runCatching{NexusRetainedRead.retain(activity,uri)}.onSuccess{
                prefs.edit().putString("file:$requested",uri.toString()).remove("revision:$requested").apply()
                // A late picker result belongs to its launch context, not
                // whichever mode or project happens to be displayed now.
                if(requested==workspace){
                    selectedUri=uri.toString();selectedRevision=null;selectionVersion++
                }
                failure=""
            }.onFailure{failure=it.message?:"Read access could not be retained"}
        }
    }
    fun chooseFile(){
        if(pendingWorkspace!=null)return
        pendingWorkspace=workspace
        try{select.launch(arrayOf("*/*"))}
        catch(e:Exception){pendingWorkspace=null;failure=e.message?:"Document selection unavailable"}
    }
    if(creatingProject)AlertDialog(onDismissRequest={creatingProject=false},title={Text("New project")},
        text={OutlinedTextField(projectName,{projectName=it},singleLine=true,label={Text("Name")})},
        confirmButton={TextButton(enabled=projectName.isNotBlank()&&!loading,onClick={
            loading=true;failure=""
            val name=projectName
            scope.launch{
                try{
                    val created=withContext(Dispatchers.IO){journal.createProject(name)}
                    projects=withContext(Dispatchers.IO){journal.projects()};projectId=created.id
                    projectName="";creatingProject=false
                }catch(e:Exception){failure=e.message?:"Project could not be saved"}
                finally{loading=false}
            }
        }){Text("Create")}},dismissButton={TextButton(onClick={creatingProject=false}){Text("Cancel")}})
    Column(modifier){
        if(LocalNexusChromeVisible.current||selectedUri.isEmpty())Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),
            horizontalArrangement=Arrangement.spacedBy(4.dp)){
            Box{
                TextButton(onClick={chooseMode=true}){Text(mode.title)}
                DropdownMenu(chooseMode,{chooseMode=false}){
                    modes.forEach{item->DropdownMenuItem(text={Text(item.title)},onClick={modeId=item.id;chooseMode=false})}
                }
            }
            Box(Modifier.weight(1f)){
                TextButton(onClick={chooseProject=true}){Text(if(projectId.isEmpty())"Independent work" else projects.firstOrNull{it.id==projectId}?.name?:"Retained project")}
                DropdownMenu(chooseProject,{chooseProject=false}){
                    DropdownMenuItem(text={Text("Independent work")},onClick={projectId="";chooseProject=false})
                    projects.forEach{project->DropdownMenuItem(text={Text(project.name)},onClick={projectId=project.id;chooseProject=false})}
                    DropdownMenuItem(text={Text("New project")},onClick={chooseProject=false;creatingProject=true})
                }
            }
            if(projectId.isNotBlank())TextButton(onClick={showProjectFiles=true}){Text("Files")}
            if(selectedUri.isNotEmpty())TextButton(onClick={chooseFile()}){Text("Change file")}
        }
        if(failure.isNotEmpty())Text(failure,color=MaterialTheme.colorScheme.error,modifier=Modifier.padding(8.dp))
        if(loading)LinearProgressIndicator(Modifier.fillMaxWidth())
        if(selectedUri.isNotEmpty()){
            val openedUri=selectedUri
            val openedVersion=selectionVersion
            key(workspace,openedUri,openedVersion){
                NexusEmbeddedNativeWorkspace(Uri.parse(openedUri),mode.profile,selectedRevision,projectId.takeIf{it.isNotBlank()},
                    Modifier.weight(1f).fillMaxWidth(),inspected={inspection->
                        if(selectedUri==openedUri&&selectionVersion==openedVersion){
                            NexusAstraRecents.record(activity,Uri.parse(openedUri),specialist,mode.id,projectId,inspection)
                            selectedRevision=inspection.getString("revision")
                        }
                    }){
                    if(selectedUri==openedUri&&selectionVersion==openedVersion){
                        prefs.edit().remove("file:$workspace").remove("revision:$workspace").apply()
                        selectedUri="";selectedRevision=null
                    }
                }
            }
        }else{
            LazyColumn(Modifier.weight(1f).fillMaxWidth(),contentPadding=PaddingValues(16.dp)){
                item{TextButton(onClick={chooseFile()}){Text("Open ${mode.title.lowercase()} file")}}
                if(projectId.isNotBlank())item{TextButton(onClick={showProjectFiles=true}){Text("Retained project files and revisions")}}
                // Only real saved project entries are displayed; no sample output cards.
                items(projects,key={it.id}){project->
                    TextButton(onClick={projectId=project.id}){Text(project.name)}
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
    AndroidView(factory={surface.create(retainedState);surface.content},modifier=modifier)
    BackHandler{close()}
}
