package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File

/** Direct E03 surface editing and checked portable revisions. No E04 or
 * regeneration of an existing rig is needed for a material-only change. */
@Composable
internal fun NexusGeometryMaterialPanel(activity:Activity,project:String?,hostIdle:Boolean,initial:NexusIntegratedResults.Saved?=null){
    val app=activity.applicationContext
    val scope=rememberCoroutineScope()
    val projectKey=project.orEmpty()
    val revisions=NexusGeometryMaterialRevisionJobs
    var source by remember(project,initial?.sha){mutableStateOf<E04ModelSource?>(initial?.let{E04ModelSource.Retained(it)})}
    var retained by remember(project){mutableStateOf(revisions.latest(app,projectKey))}
    var pending by remember(project){mutableStateOf(revisions.pending(app,projectKey))}
    var editingLatest by remember(project){mutableStateOf(false)}
    var surfaces by remember(project){mutableStateOf<List<NexusGeometryMaterialEdit.Surface>>(emptyList())}
    var surface by remember(project){mutableStateOf<NexusGeometryMaterialEdit.Surface?>(null)}
    var color by remember(project){mutableStateOf("")}
    var metal by remember(project){mutableStateOf("")}
    var rough by remember(project){mutableStateOf("")}
    var search by remember(project){mutableStateOf("")}
    var choose by remember(project){mutableStateOf(false)}
    var status by remember(project){mutableStateOf("")}
    var busy by remember(project){mutableStateOf<CancellationSignal?>(null)}
    val idle=hostIdle&&busy==null
    DisposableEffect(project){onDispose{busy?.cancel();source?.close()}}
    fun run(block:suspend (CancellationSignal)->Unit){
        if(!idle)return
        val s=CancellationSignal();busy=s
        scope.launch{try{block(s)}catch(e:CancellationException){s.cancel();throw e}
            catch(e:Exception){status=if(s.isCanceled)"Stopped; previous material revisions retained" else e.message?:"Material editing unavailable"}
            finally{if(busy===s)busy=null}}
    }
    fun file(row:JSONObject):File=revisions.file(app,projectKey,row)
    fun <T> open(signal:CancellationSignal,block:(File,String)->T):T{
        if(editingLatest){
            val row=checkNotNull(retained)
            val actual=file(row);val sha=row.getString("sha256")
            NexusGeometryMaterialEdit.verify(actual,sha,signal)
            return block(actual,sha)
        }
        val model=checkNotNull(source)
        return when(model){
            is E04ModelSource.Original->block(model.item.open(app,signal),model.sha)
            is E04ModelSource.Retained->model.inspect(app,signal){f,current->current();block(f,model.sha).also{current()}}
        }
    }
    suspend fun refresh(signal:CancellationSignal){
        surfaces=withContext(Dispatchers.IO){open(signal){f,_->NexusGeometryMaterialEdit.surfaces(f,signal)}}
        require(surfaces.isNotEmpty()){"No editable model surfaces were found"}
        surface=null;choose=true
    }
    suspend fun complete(request:JSONObject,signal:CancellationSignal){
        val row=withContext(Dispatchers.IO){revisions.execute(app,request,signal)}
        retained=row;pending=null;editingLatest=true
        status="Editable surface revision saved to Gallery"
        surfaces=withContext(Dispatchers.IO){open(signal){f,_->NexusGeometryMaterialEdit.surfaces(f,signal)}}
    }
    LaunchedEffect(project,hostIdle){
        if(hostIdle&&busy==null){
            val request=pending
            if(request!=null)run{signal->
                status="Continuing the retained material revision";complete(request,signal)
            }else if(initial!=null&&source!=null&&surfaces.isEmpty())run{signal->refresh(signal)}
        }
    }
    val modelFile=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)run{signal->
            val actual=withContext(Dispatchers.IO){E04OriginalModel.capture(app,uri,signal)}
            source?.close();source=E04ModelSource.Original(actual);editingLatest=false
            refresh(signal)
        }
    }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){reply->
        val uri=reply.data?.data;val row=retained
        if(uri!=null&&row!=null&&reply.resultCode==Activity.RESULT_OK)run{signal->
            withContext(Dispatchers.IO){
                val actual=file(row);val sha=row.getString("sha256")
                NexusGeometryMaterialEdit.verify(actual,sha,signal)
                val flags=Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                val grant=NexusNativeOutputGrant
                require(grant.admitted(reply.data?.flags?:0,flags,grant.identity(app,uri),emptyList())&&
                    app.contentResolver.getType(uri)==NexusGeometryRetained.MIME){"Choose a readable, writable GLB document"}
                grant.export(app,actual,actual.length(),sha,uri,signal){}
            }
            activity.startActivity(Intent(activity,NexusGltfActivity::class.java).setData(uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).putExtra("title","Editable surface revision.glb"))
            status="Exported and independently reopened the revised surface model"
        }
    }
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text("Surface materials",style=MaterialTheme.typography.titleLarge)
        Text("Edit an actual model surface independently of other surfaces sharing its original material. The existing textures, rig and animation are retained.")
        CreativeResultPicker(listOf("E03"),NexusGeometryRetained.MIME,idle,project,personalRelevance=true){saved->
            run{signal->
                source?.close();source=E04ModelSource.Retained(saved);editingLatest=false
                refresh(signal)
            }
        }
        OutlinedButton(enabled=idle,onClick={modelFile.launch(arrayOf(NexusGeometryRetained.MIME,"application/octet-stream"))}){Text("Choose original model")}
        if(retained!=null||pending!=null)OutlinedButton(enabled=idle,onClick={run{signal->
            val request=pending
            if(request!=null)complete(request,signal)else editingLatest=true
            refresh(signal)
        }}){Text("Continue latest material revision")}
        if(surfaces.isNotEmpty())OutlinedButton(enabled=idle,onClick={choose=true}){Text(surface?.name?:"Choose actual surface")}
        surface?.let{chosen->
            OutlinedTextField(color,{color=it},enabled=idle,label={Text("Base colour RGBA (0–1, comma separated)")},singleLine=true)
            OutlinedTextField(metal,{metal=it},enabled=idle,label={Text("Metallic (0–1)")},singleLine=true)
            OutlinedTextField(rough,{rough=it},enabled=idle,label={Text("Roughness (0–1)")},singleLine=true)
            Button(enabled=idle&&pending==null,onClick={
                run{signal->
                    val edit=NexusGeometryMaterialEdit.Edit(chosen.mesh,chosen.primitive,color.split(',').map{it.trim().toDouble()},metal.toDouble(),rough.toDouble())
                    status="Revising selected surface"
                    val request=withContext(Dispatchers.IO){
                        val sourcePin=revisions.source(app,projectKey,source,retained.takeIf{editingLatest})
                        revisions.begin(app,projectKey,sourcePin,edit)
                    }
                    pending=request;complete(request,signal)
                }
            }){Text("Save revised surface")}
        }
        retained?.let{row->
            NexusSpatialAction("Open completed surface revision","GLB",idle){
                run{signal->
                    val item=withContext(Dispatchers.IO){
                        val actual=file(row);val sha=row.getString("sha256")
                        NexusGeometryMaterialEdit.verify(actual,sha,signal)
                        NexusGeometryLibrary.publishRevision(app,actual,sha,actual.length(),"surface",row.getString("requestDigest"),signal)
                    }
                    check(NexusFileOpen.openNative(activity,NexusLibraryProvider.uriForItem(app,item),item.mime,item.displayName,-1L))
                }
            }
            OutlinedButton(enabled=idle,onClick={
                export.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                    .setType(NexusGeometryRetained.MIME).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                    .putExtra(Intent.EXTRA_TITLE,"surface-"+row.getString("sha256").take(8)+".glb"))
            }){Text("Export and inspect latest revision")}
        }
        if(busy!=null)TextButton(onClick={busy?.cancel()}){Text("Stop")}
        if(status.isNotBlank())Text(status,style=MaterialTheme.typography.bodySmall)
    }
    if(choose)AlertDialog(onDismissRequest={choose=false},title={Text("Choose a model surface")},text={
        Column{
            OutlinedTextField(search,{search=it},label={Text("Find mesh or material")},singleLine=true)
            androidx.compose.foundation.lazy.LazyColumn(Modifier.heightIn(max=360.dp)){
                val found=surfaces.filter{it.name.contains(search,ignoreCase=true)}
                items(found.size){i->
                    val item=found[i]
                    TextButton(onClick={surface=item;color=item.rgba.joinToString(",");metal=item.metallic.toString();rough=item.roughness.toString();choose=false}){
                        Text(item.name)
                    }
                }
            }
        }
    },confirmButton={TextButton(onClick={choose=false}){Text("Close")}})
}
