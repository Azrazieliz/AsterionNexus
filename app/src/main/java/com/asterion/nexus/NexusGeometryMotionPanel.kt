package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject

/** E03 owns direct editable model animation, not a rendered E04 movie.
 * Exact original motion or compatible K06 can drive the existing native
 * solver without loading the signed E04 executable or its learned heads. */
@Composable
internal fun NexusGeometryMotionPanel(activity:Activity,project:String?,hostIdle:Boolean,initial:NexusIntegratedResults.Saved?=null){
    val app=activity.applicationContext
    val scope=rememberCoroutineScope()
    val prefs=remember(app){app.getSharedPreferences("nexus-geometry-motion",Context.MODE_PRIVATE)}
    val projectKey=project.orEmpty()
    val slot="latest:"+NexusCorpusProtocol.digest(projectKey)
    val pendingSlot="pending:"+NexusCorpusProtocol.digest(projectKey)
    val draft=remember(app,project){NexusSpatialDraft(app,"E03-motion",project)}
    var source by remember(project,initial?.sha){mutableStateOf<E04ModelSource?>(initial?.let{E04ModelSource.Retained(it)}
        ?:draft.objectValue("modelOriginal")?.let{E04ModelSource.Original(E04OriginalModel.read(it))})}
    var authoredMode by remember(project){mutableStateOf(draft.bool("authoredMode"))}
    var rigInspection by remember(project){mutableStateOf<JSONObject?>(null)}
    fun retainedKeys(sha:String?):Map<Pair<Int,Int>,List<Double>>{
        if(sha==null||draft.text("keysSource")!=sha)return emptyMap()
        val rows=draft.array("keys")
        return (0 until rows.length()).associate{i->rows.getJSONObject(i).let{row->
            val value=row.getJSONArray("rotation")
            (row.getInt("node") to row.getInt("frame")) to List(value.length()){value.getDouble(it)}
        }}
    }
    var authoredKeys by remember(project){mutableStateOf(retainedKeys(source?.sha))}
    fun persistKeys(){
        draft.putAll("keysSource" to source?.sha,"keys" to org.json.JSONArray(authoredKeys.map{(key,value)->
            JSONObject().put("node",key.first).put("frame",key.second).put("rotation",org.json.JSONArray(value))
        }))
    }
    var selectedJoint by remember(project){mutableStateOf<Int?>(null)}
    var jointFilter by remember(project){mutableStateOf("")}
    var keyFrame by remember(project){mutableStateOf("0")}
    var xAngle by remember(project){mutableStateOf("0")}
    var yAngle by remember(project){mutableStateOf("0")}
    var zAngle by remember(project){mutableStateOf("0")}
    fun selectModel(model:E04ModelSource?){
        if(source?.sha!=model?.sha){
            rigInspection=null;authoredKeys=emptyMap();selectedJoint=null;jointFilter=""
            draft.putAll("keysSource" to null,"keys" to null)
        }
        source?.close();source=model
        when(model){
            is E04ModelSource.Original->draft.putAll("modelOriginal" to model.item.json(),"modelUri" to null)
            is E04ModelSource.Retained->draft.putAll("modelOriginal" to null,"modelUri" to NexusIntegratedResults.uri(app,model.item).toString())
            null->draft.putAll("modelOriginal" to null,"modelUri" to null)
        }
    }
    var donor by remember(project){mutableStateOf(draft.objectValue("donor")?.let(E04OriginalModel::read))}
    var donorClips by remember(project){mutableStateOf(draft.array("clips").let{a->List(a.length()){i->
        a.getJSONObject(i).let{it.getInt("ordinal") to it.getString("name")}
    }})}
    var donorClip by remember(project){mutableStateOf(draft.text("clip").toIntOrNull())}
    var donorOrdinalKind by remember(project){mutableStateOf(draft.text("clipOrdinalKind"))}
    var motions by remember(project){mutableStateOf<List<JSONObject>>(emptyList())}
    var selected by remember(project){mutableStateOf<Map<String,JSONObject>>(emptyMap())}
    var missingMotions by remember(project){mutableStateOf<List<Pair<JSONObject,String>>>(emptyList())}
    var selectionRestoring by remember(project){mutableStateOf(draft.choices().isNotEmpty())}
    var seconds by remember(project){mutableStateOf(draft.text("seconds","4"))}
    var fps by remember(project){mutableStateOf(draft.text("fps","24"))}
    var loop by remember(project){mutableStateOf(draft.bool("loop"))}
    var status by remember(project){mutableStateOf("")}
    var busy by remember(project){mutableStateOf<CancellationSignal?>(null)}
    var latest by remember(project){mutableStateOf<JSONObject?>(null)}
    var pending by remember(project){mutableStateOf(prefs.getString(pendingSlot,null)?.let(::JSONObject))}
    val idle=hostIdle&&busy==null
    DisposableEffect(project){onDispose{busy?.cancel();source?.close()}}
    fun run(block:suspend (CancellationSignal)->Unit){
        if(!idle)return
        val signal=CancellationSignal();busy=signal
        scope.launch{
            try{block(signal)}
            catch(cancel:CancellationException){signal.cancel();throw cancel}
            catch(e:Exception){status=if(signal.isCanceled)"Stopped. Retained originals and completed clips are unchanged." else e.message?:"Model motion unavailable"}
            catch(_:LinkageError){status="The matching native E03 runtime is unavailable"}
            finally{if(busy===signal)busy=null}
        }
    }
    fun open(row:JSONObject,signal:CancellationSignal):NexusAnimationGeneralRig.Clip{
        require(row.optString("project")==projectKey)
        val pin=checkNotNull(NexusPrivateReviewSource.parse(app,Uri.parse(row.getString("producer"))))
        require(pin.profile=="E03")
        val original=row.optJSONObject("original")?.let(E04OriginalModel::read)
        return NexusAnimationGeneralRig.open(app,pin,row.getString("key"),row.getString("source"),signal,original).also{
            require(it.sha==row.getString("sha256")&&it.bytes==row.getLong("bytes"))
        }
    }
    fun execute(request:JSONObject,signal:CancellationSignal):JSONObject{
        require(request.getString("project")==projectKey)
        val pin=checkNotNull(NexusPrivateReviewSource.parse(app,Uri.parse(request.getString("producer"))))
        require(pin.profile=="E03")
        val original=request.optJSONObject("originalModel")?.let(E04OriginalModel::read)
        val target=if(original!=null)E04ModelSource.Original(original) else{
            val (item,_)=NexusIntegratedResults.resolve(app,Uri.parse(request.getString("modelUri")))
            require(item.profile=="E03"&&item.project.orEmpty()==projectKey)
            E04ModelSource.Retained(item)
        }
        require(target.sha==request.getString("modelSha"))
        val chosen=request.getJSONArray("knowledge")
        val rules=List(chosen.length()){index->
            val row=chosen.getJSONObject(index)
            val actual=NexusKnowledgeFiles.metadata(app,NexusKnowledgeFiles.requireStudySelection(app,row))
            require(actual.getString("sha256")==row.getString("sha256")&&actual.getString("profile")=="K06")
            actual
        }
        val originalMotion=request.optJSONObject("motionSource")?.let(E04OriginalModel::read)
        val retainedOrdinal=request.optInt("motionClip",-1).takeIf{it>=0}
        // Pre-existing E03 drafts stored filtered core ordinals. Resolve them
        // against the same immutable donor instead of treating them as a raw
        // file index, which could select an unrelated animation after a
        // pointer-only clip. Newly selected originals store raw ordinals.
        val ordinal=if(originalMotion!=null&&retainedOrdinal!=null&&request.optString("motionClipOrdinalKind")!="raw"){
            val exact=NexusAnimationGeneralRig.inspectOriginal(app,pin,originalMotion,signal).getJSONArray("originalCoreClipOrdinals")
            val matches=List(exact.length()){exact.getJSONObject(it)}.filter{it.getInt("coreOrdinal")==retainedOrdinal}
            require(matches.size==1){"The retained authored clip cannot be mapped to its exact original animation"}
            matches.single().getInt("ordinal")
        }else retainedOrdinal
        target.use{
            val result=NexusAnimationGeneralRig.prepare(app,pin,target,projectKey,rules,null,request.getInt("frames"),
                request.getInt("fps"),request.getBoolean("loop"),signal,donor=originalMotion,donorClip=ordinal,
                authored=request.optJSONObject("authoredGeometryMotion"))
            val key=checkNotNull(result.generalRigClip)
            val clip=NexusAnimationGeneralRig.open(app,pin,key,target.sha,signal,original)
            NexusGeometryLibrary.publishRevision(app,clip.file,clip.sha,clip.bytes,"motion",key,signal)
            return JSONObject().put("project",projectKey).put("producer",request.getString("producer"))
                .put("key",key).put("source",target.sha).put("sha256",clip.sha).put("bytes",clip.bytes)
                .apply{original?.let{put("original",it.json())}}
        }
    }
    suspend fun complete(request:JSONObject,signal:CancellationSignal){
        val row=withContext(Dispatchers.IO){execute(request,signal)}
        // Commit the completed exact clip and clear only this request.
        require(prefs.getString(pendingSlot,null)==request.toString())
        check(prefs.edit().putString(slot,row.toString()).remove(pendingSlot).commit())
        latest=row;pending=null;status="Editable motion saved to Gallery"
    }
    LaunchedEffect(project){
        val signal=CancellationSignal()
        try{
            // Recover the explicit exact source and Motion choices before
            // admitting a fresh request. A retained current model is an
            // intentional contextual selection, not an arbitrary previous file.
            if(initial!=null)draft.putAll("modelOriginal" to null,"modelUri" to NexusIntegratedResults.uri(app,initial).toString())
            if(initial==null&&source==null)draft.text("modelUri").takeIf{it.isNotBlank()}?.let{uri->
                try{
                    source=withContext(Dispatchers.IO){
                        val item=NexusGeneratedCloudResult.metadata(app,Uri.parse(uri))
                        require(item.profile=="E03"&&item.project.orEmpty()==projectKey)
                        E04ModelSource.Retained(item)
                    }
                }catch(e:Exception){status=e.message?:"Exact model unavailable"}
            }
            authoredKeys=retainedKeys(source?.sha)
            val restored=withContext(Dispatchers.IO){draft.restoreKnowledge(app,signal)}
            selected=restored.available.associateBy{it.getString("namespace")};missingMotions=restored.missing
            selectionRestoring=false
            // A temporarily unavailable Knowledge catalogue cannot prevent
            // reopening an independently retained editable clip.
            motions=try{withContext(Dispatchers.IO){
                NexusKnowledgeFiles.entries(app,signal).filter{it.optString("profile")=="K06"&&
                    it.optString("project").let{p->p.isBlank()||p==projectKey}&&NexusMotionPhaseCooperation.hasTrajectory(it)}
            }}catch(cancel:CancellationException){throw cancel}catch(_:Exception){emptyList()}
            val row=prefs.getString(slot,null)?.let(::JSONObject)
            if(row!=null){
                val clip=withContext(Dispatchers.IO){open(row,signal)}
                latest=row;status="Retained editable motion · "+clip.sha.take(12)
            }
        }catch(cancel:CancellationException){signal.cancel();throw cancel}
        catch(e:Exception){status=e.message?:"Retained motion could not be opened"}
    }
    val modelFile=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)run{signal->
            val actual=withContext(Dispatchers.IO){E04OriginalModel.capture(app,uri,signal)}
            selectModel(E04ModelSource.Original(actual))
            status="Original model retained"
        }
    }
    val motionFile=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)run{signal->
            val (actual,clips)=withContext(Dispatchers.IO){
                val original=E04OriginalModel.capture(app,uri,signal)
                val pin=NexusOrdinaryVisualEdition.open(app,"E03",signal)
                val rows=NexusAnimationGeneralRig.inspectOriginal(app,pin,original,signal).getJSONArray("originalSceneClips")
                original to List(rows.length()){i->val row=rows.getJSONObject(i);row.getInt("ordinal") to
                    row.optString("name").ifBlank{"Clip "+(i+1)}}
            }
            require(clips.isNotEmpty()){"The supplied GLB contains no authored motion"}
            donor=actual;donorClips=clips;donorClip=clips.singleOrNull()?.first;donorOrdinalKind="raw"
            draft.putAll("donor" to actual.json(),"clipOrdinalKind" to "raw","clips" to org.json.JSONArray(clips.map{(id,name)->JSONObject().put("ordinal",id).put("name",name)}),
                "clip" to donorClip?.toString())
            status="Choose an authored clip"
        }
    }
    val export=rememberLauncherForActivityResult(ActivityResultContracts.StartActivityForResult()){reply->
        val uri=reply.data?.data
        val choice=latest
        if(uri!=null&&choice!=null&&reply.resultCode==Activity.RESULT_OK)run{signal->
            val clip=withContext(Dispatchers.IO){
                val flags=Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION
                val grant=NexusNativeOutputGrant
                require(grant.admitted(reply.data?.flags?:0,flags,grant.identity(app,uri),emptyList())&&
                    app.contentResolver.getType(uri)==NexusGeometryRetained.MIME){"Choose a readable, writable GLB document"}
                val exact=open(choice,signal)
                grant.export(app,exact.file,exact.bytes,exact.sha,uri,signal){/* exact byte checks performed by export */}
                exact
            }
            status="Exported and rechecked editable GLB · "+clip.sha.take(12)
            activity.startActivity(Intent(activity,NexusGltfActivity::class.java).setData(uri)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION).putExtra("title","Editable model motion.glb"))
        }
    }
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(8.dp)){
        Text("Editable model motion",style=MaterialTheme.typography.titleLarge)
        Text("Choose an actual rig, then use an authored GLB clip or compatible Motion Knowledge. The native E03 receiver retains editable joint animation.")
        CreativeResultPicker(listOf("E03"),NexusGeometryRetained.MIME,idle,project,personalRelevance=true){saved->
            selectModel(E04ModelSource.Retained(saved))
        }
        OutlinedButton(enabled=idle,onClick={modelFile.launch(arrayOf(NexusGeometryRetained.MIME,"application/octet-stream"))}){Text("Choose existing model")}
        source?.let{Text("Model · "+it.sha.take(12));TextButton(enabled=idle,onClick={selectModel(null)}){Text("Remove model")}}
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            FilterChip(!authoredMode,{authoredMode=false;draft.put("authoredMode",false)},enabled=idle,label={Text("Motion source")})
            FilterChip(authoredMode,{authoredMode=true;draft.put("authoredMode",true)},enabled=idle,label={Text("Edit keyframes")})
        }
        if(authoredMode){
            OutlinedButton(enabled=idle&&source!=null,onClick={
                val actual=checkNotNull(source)
                run{signal->
                    val observed=withContext(Dispatchers.IO){
                        val pin=NexusOrdinaryVisualEdition.open(app,"E03",signal)
                        when(actual){
                            is E04ModelSource.Original->NexusAnimationGeneralRig.inspectOriginal(app,pin,actual.item,signal)
                            is E04ModelSource.Retained->NexusAnimationGeneralRig.inspectRetained(app,pin,actual.item,signal)
                        }
                    }
                    require(observed.getString("sourceSha256")==actual.sha)
                    require(observed.getJSONArray("joints").length()>0){"The actual model has no editable skeletal joints"}
                    rigInspection=observed;selectedJoint=null;status="Actual model joints ready"
                }
            }){Text("Inspect model joints")}
            rigInspection?.let{rig->
                val names=rig.optJSONArray("directJointContexts")
                val labels=(0 until (names?.length()?:0)).mapNotNull{index->names?.optJSONObject(index)}.associate{
                    it.getInt("node") to it.optJSONObject("joint")?.optString("joint").orEmpty()
                }
                val all=rig.getJSONArray("joints")
                val rows=(0 until all.length()).map(all::getJSONObject).map{row->
                    val node=row.getInt("node");node to labels[node].orEmpty().ifBlank{"Joint "+node}
                }
                OutlinedTextField(jointFilter,{jointFilter=it},enabled=idle,singleLine=true,label={Text("Find a model joint")})
                LazyColumn(Modifier.heightIn(max=180.dp)){
                    items(rows.filter{it.second.contains(jointFilter,true)},key={it.first}){(node,name)->
                        FilterChip(selectedJoint==node,{selectedJoint=node},enabled=idle,label={Text(name)})
                    }
                }
                selectedJoint?.let{node->
                    OutlinedTextField(keyFrame,{keyFrame=it},enabled=idle,singleLine=true,label={Text("Frame number")})
                    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        OutlinedTextField(xAngle,{xAngle=it},enabled=idle,singleLine=true,label={Text("X°")},modifier=Modifier.weight(1f))
                        OutlinedTextField(yAngle,{yAngle=it},enabled=idle,singleLine=true,label={Text("Y°")},modifier=Modifier.weight(1f))
                        OutlinedTextField(zAngle,{zAngle=it},enabled=idle,singleLine=true,label={Text("Z°")},modifier=Modifier.weight(1f))
                    }
                    OutlinedButton(enabled=idle,onClick={
                        try{
                            val frame=checkNotNull(keyFrame.toIntOrNull())
                            require(frame>=0)
                            val rotation=NexusGeometryAuthoredKeys.rotation(checkNotNull(xAngle.toDoubleOrNull()),
                                checkNotNull(yAngle.toDoubleOrNull()),checkNotNull(zAngle.toDoubleOrNull()))
                            authoredKeys=authoredKeys+((node to frame) to rotation);persistKeys()
                            status="Saved local rotation at frame "+frame
                        }catch(e:Exception){status="Enter a nonnegative frame and finite local rotation angles"}
                    }){Text("Set local rotation key")}
                }
                for((id,_) in authoredKeys.entries.sortedWith(compareBy({it.key.first},{it.key.second}))){
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                        Text((labels[id.first].orEmpty().ifBlank{"Joint "+id.first})+" · frame "+id.second)
                        TextButton(enabled=idle,onClick={authoredKeys=authoredKeys-id;persistKeys()}){Text("Remove")}
                    }
                }
            }
        }else{
        OutlinedButton(enabled=idle,onClick={motionFile.launch(arrayOf(NexusGeometryRetained.MIME,"application/octet-stream"))}){Text("Choose authored GLB motion")}
        donor?.let{
            for((ordinal,name) in donorClips)FilterChip(donorClip==ordinal,{donorClip=ordinal;draft.put("clip",ordinal.toString())},enabled=idle,label={Text(name)})
            TextButton(enabled=idle,onClick={donor=null;donorClips=emptyList();donorClip=null;donorOrdinalKind="";draft.putAll("donor" to null,"clips" to null,"clip" to null,"clipOrdinalKind" to null)}){Text("Remove authored motion")}
        }
        for(row in (motions+selected.values).distinctBy{it.getString("sha256")}){
            val id=row.getString("namespace")
            val exact=selected[id]?.optString("sha256")==row.optString("sha256")
            FilterChip(exact,{
                selected=if(exact)selected-id else selected+(id to row)
                missingMotions=missingMotions.filterNot{it.first.optString("namespace")==id}
                draft.choose(selected.values.toList()+missingMotions.map{it.first})
            },enabled=idle&&!selectionRestoring,label={Text(row.optString("title").ifBlank{"Motion"})})
        }
        missingMotions.forEach{(pin,reason)->NexusSpatialAction(pin.optString("title").ifBlank{"Unavailable Motion"},"Remove",idle){
            missingMotions=missingMotions.filterNot{it.first.optString("sha256")==pin.optString("sha256")}
            draft.choose(selected.values.toList()+missingMotions.map{it.first})
            status=reason
        }}
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
            OutlinedTextField(seconds,{seconds=it;draft.put("seconds",it)},enabled=idle,singleLine=true,label={Text("Seconds")},modifier=Modifier.weight(1f))
            OutlinedTextField(fps,{fps=it;draft.put("fps",it)},enabled=idle,singleLine=true,label={Text("FPS")},modifier=Modifier.weight(1f))
        }
        Row{Checkbox(loop,{loop=it;draft.put("loop",it)},enabled=idle);Text("Loop")}
        Button(enabled=idle&&!selectionRestoring&&missingMotions.isEmpty()&&pending==null&&source!=null&&(if(authoredMode)rigInspection!=null&&authoredKeys.isNotEmpty() else (selected.isNotEmpty()||donor!=null)&& (donor==null||donorClip!=null)),onClick={
            val clock=try{NexusSpatialOutput.timing(seconds,fps)}catch(e:Exception){status=e.message?:"Check duration";return@Button}
            val rate=clock.fps
            val target=checkNotNull(source)
            val rules=if(authoredMode)emptyList()else selected.values.toList()
            val original=donor.takeUnless{authoredMode};val ordinal=donorClip.takeUnless{authoredMode};val ordinalKind=donorOrdinalKind;val repeat=loop
            val authored=if(authoredMode)try{
                val rig=checkNotNull(rigInspection)
                NexusGeometryAuthoredKeys.plan(target.sha,rig.getString("directRigDigest"),clock.frames,rate,authoredKeys)
            }catch(e:Exception){status=e.message?:"Authored keys could not be admitted";return@Button}else null
            run{signal->
                status="Constructing editable local motion"
                val request=withContext(Dispatchers.IO){
                    val frames=clock.frames
                    val pin=NexusOrdinaryVisualEdition.open(app,"E03",signal)
                    require(prefs.getString(pendingSlot,null)==null){"Continue the retained model motion first"}
                    val row=JSONObject().put("project",projectKey).put("producer",NexusPrivateReviewSource.uri(app,pin).toString())
                        .put("modelSha",target.sha).put("frames",frames).put("fps",rate).put("loop",repeat)
                        .put("knowledge",org.json.JSONArray(rules))
                        .apply{
                            when(target){
                                is E04ModelSource.Original->put("originalModel",target.item.json())
                                is E04ModelSource.Retained->put("modelUri",NexusIntegratedResults.uri(app,target.item).toString())
                            }
                            original?.let{put("motionSource",it.json()).put("motionClip",checkNotNull(ordinal)).put("motionClipOrdinalKind",ordinalKind)}
                            authored?.let{put("authoredGeometryMotion",it)}
                        }
                    check(prefs.edit().putString(pendingSlot,row.toString()).commit())
                    row
                }
                pending=request
                complete(request,signal)
            }
        }){Text("Create editable motion")}
        pending?.let{request->
            Text("An interrupted or pending editable motion is retained.",style=MaterialTheme.typography.bodySmall)
            OutlinedButton(enabled=idle,onClick={run{signal->complete(request,signal)}}){Text("Continue same editable motion")}
            TextButton(enabled=idle,onClick={
                // Deliberately discard the pending request, never completed clips or source originals.
                if(prefs.getString(pendingSlot,null)==request.toString()&&prefs.edit().remove(pendingSlot).commit()){
                    pending=null;status="Pending request discarded. Models and completed clips retained."
                }
            }){Text("Discard pending request")}
        }
        latest?.let{row->
            NexusSpatialAction("Open completed motion","GLB",idle){
                run{signal->
                    val item=withContext(Dispatchers.IO){
                        val clip=open(row,signal)
                        NexusGeometryLibrary.publishRevision(app,clip.file,clip.sha,clip.bytes,"motion",clip.key,signal)
                    }
                    check(NexusFileOpen.openNative(activity,NexusLibraryProvider.uriForItem(app,item),item.mime,item.displayName,-1L))
                }
            }
            OutlinedButton(enabled=idle,onClick={
            export.launch(Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                .setType(NexusGeometryRetained.MIME).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_GRANT_WRITE_URI_PERMISSION)
                .putExtra(Intent.EXTRA_TITLE,"model-motion-"+row.getString("sha256").take(8)+".glb"))
        }){Text("Export and inspect retained GLB")}}
        if(busy!=null)TextButton(onClick={busy?.cancel()}){Text("Stop")}
        if(status.isNotBlank())Text(status,style=MaterialTheme.typography.bodySmall)
    }
}
