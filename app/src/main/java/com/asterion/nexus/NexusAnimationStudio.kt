package com.asterion.nexus

import android.app.Activity
import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

/** Ordinary E04 owns one actual durable take. The mode is inferred from
 * selected creative material rather than asking for an authored prompt. */
@Composable internal fun NexusAnimationStudio(activity:Activity,project:String?,hostIdle:Boolean){
    val app=activity.applicationContext
    val scope=rememberCoroutineScope()
    val draft=remember(app,project){NexusSpatialDraft(app,"E04",project)}
    val labels=linkedMapOf("K06" to "Motion","K01" to "Characters","K03" to "Theme","K04" to "Art Style")
    var all by remember(project){mutableStateOf<List<JSONObject>?>(null)}
    var selected by remember(project){mutableStateOf<List<JSONObject>>(emptyList())}
    var selectionUnavailable by remember(project){mutableStateOf(draft.choices().isNotEmpty()||draft.text("retainedModel").isNotBlank())}
    var missingSelections by remember(project){mutableStateOf<List<Pair<JSONObject,String>>>(emptyList())}
    var references by remember(project){mutableStateOf(draft.array("originals").let{a->List(a.length()){E04Original.read(a.getJSONObject(it))}})}
    var sounds by remember(project){mutableStateOf(draft.array("sounds").let{a->List(a.length()){E04Sound.read(a.getJSONObject(it))}})}
    fun saveAudio(value:List<E04Sound>){
        sounds=value
        if(draft.bool("editingOutput"))draft.put("outputAudioDraft",JSONArray(value.map{it.json()}))
        else draft.put("sounds",JSONArray(value.map{it.json()}))
    }
    fun beginOutput(){
        draft.putAll("editingOutput" to true,"outputAudioDraft" to JSONArray(sounds.map{it.json()}))
    }
    fun cancelOutput(){
        sounds=draft.array("sounds").let{a->List(a.length()){E04Sound.read(a.getJSONObject(it))}}
        draft.putAll("editingOutput" to null,"outputAudioDraft" to null)
    }
    var rigModel by remember(project){mutableStateOf<NexusIntegratedResults.Saved?>(null)}
    var originalModel by remember(project){mutableStateOf(draft.objectValue("model")?.let(E04OriginalModel::read))}
    var motionSource by remember(project){mutableStateOf(draft.objectValue("donor")?.let(E04OriginalModel::read))}
    var motionClips by remember(project){mutableStateOf(draft.array("clips").let{a->List(a.length()){i->a.getJSONObject(i).let{it.getInt("ordinal") to it.getString("name")}}})}
    var motionClip by remember(project){mutableStateOf(draft.text("clip").toIntOrNull())}
    var picker by rememberSaveable(project){mutableStateOf<String?>(null)}
    var detail by rememberSaveable(project){mutableStateOf("")}
    var audioFromOutput by rememberSaveable(project){mutableStateOf(false)}
    LaunchedEffect(Unit){
        if(draft.bool("editingOutput")){
            if(detail=="output"||detail=="audio"&&audioFromOutput)
                sounds=draft.array("outputAudioDraft").let{a->List(a.length()){E04Sound.read(a.getJSONObject(it))}}
            else cancelOutput()
        }
    }
    val adjustmentState=rememberSaveableStateHolder()
    fun closeDetail(){
        detail=if(detail=="audio"&&audioFromOutput)"output" else ""
        audioFromOutput=false
    }
    var status by remember{mutableStateOf("")}
    var busy by remember{mutableStateOf<CancellationSignal?>(null)}
    var job by rememberSaveable(project){mutableStateOf(draft.text("job").ifBlank{null})}
    var state by remember(project){mutableStateOf("restoring")}
    var refresh by remember{mutableIntStateOf(0)}
    var published by remember(project){mutableStateOf<NexusRegistry.Item?>(null)}
    var nativeSize by remember(project){mutableStateOf<Pair<Int,Int>?>(null)}
    var editionIssue by remember(project){mutableStateOf(false)}
    val format=NexusAnimationStudioPlan.Format.valueOf(draft.text("format","VIDEO"))
    val seconds=draft.text("seconds","8")
    val fps=draft.text("fps","24")
    val steps=draft.text("steps")
    val loop=draft.bool("loop")
    val width=draft.text("width")
    val height=draft.text("height")
    val mode=when{
        rigModel!=null||originalModel!=null||draft.text("retainedModel").isNotBlank()->NexusAnimationStudioPlan.Mode.RIG
        references.isNotEmpty()->NexusAnimationStudioPlan.Mode.REFERENCE
        else->NexusAnimationStudioPlan.Mode.PLANNED
    }
    val actualDefault=if(mode==NexusAnimationStudioPlan.Mode.REFERENCE&&references.size==1&&selected.isNotEmpty()&&selected.all(NexusResponsiveMotion::accepts))
        references.single().let{it.width to it.height} else nativeSize
    val shownSize=runCatching{NexusSpatialOutput.dimensions(width,height)}.getOrNull()?:actualDefault
    val read=remember(project){CancellationSignal()}
    val running=state in setOf("queued","running")
    val idle=hostIdle&&!running&&state!="restoring"&&busy==null
    DisposableEffect(read){onDispose{read.cancel();busy?.cancel()}}
    suspend fun reload(){
        try{
            val retained=withContext(Dispatchers.IO){draft.restoreKnowledge(app,read)}
            selected=retained.available;missingSelections=retained.missing
            rigModel=draft.text("retainedModel").takeIf{it.isNotBlank()}?.let{uri->withContext(Dispatchers.IO){
                NexusGeneratedCloudResult.metadata(app,Uri.parse(uri)).also{require(it.profile=="E03"&&it.project.orEmpty()==project.orEmpty())}
            }}
            selectionUnavailable=missingSelections.isNotEmpty()
            all=withContext(Dispatchers.IO){NexusVisualKnowledge.list(app,"E04",read,responsiveRig=true,typedConstruction=true)
                .filter{it.optString("profile") in labels&&it.optString("project").let{p->p.isBlank()||p==project.orEmpty()}}}
        }catch(e:CancellationException){throw e}
        catch(e:Exception){status=e.message?:"Exact selected source unavailable"}
        try{
            nativeSize=withContext(Dispatchers.IO){
                val pin=NexusOrdinaryVisualEdition.open(app,"E04",read)
                NexusVisualKnowledge.read(app,pin,read){native->
                    val info=JSONObject(native.request(JSONObject().put("method","nativeAnimationSequence").put("mode","inspect")
                        .put("studioControls",true).put("expected",pin.revision).toString()))
                    require(info.getString("revision")==pin.revision)
                    info.getInt("width") to info.getInt("height")
                }
            };editionIssue=false
        }catch(e:CancellationException){throw e}
        catch(_:Exception){editionIssue=true}
    }
    LaunchedEffect(read){reload()}
    LaunchedEffect(project,job,refresh){
        if(job==null)job=withContext(Dispatchers.IO){NexusAnimationStudioJobs.latest(app,project)?.getString("id")}
        val id=job
        if(id==null){state="";return@LaunchedEffect}
        while(true){
            val row=withContext(Dispatchers.IO){NexusAnimationStudioJobs.read(app,id)}
            if(row==null){state="";status="Retained animation request unavailable";break}
            state=row.getString("state");status=row.optString("message")
            if(state in setOf("complete","paused","blocked")){
                if(state=="complete")published=withContext(Dispatchers.IO){runCatching{
                    val exact=checkNotNull(NexusAnimationStudioJobs.result(app,row,read))
                    val saved=exact.selection.saved
                    val key="animation/1/"+saved.locator+"/"+saved.sha+"/"+row.getJSONObject("request").getString("format")
                    NexusRegistry(app).findSourceIdentity("nexus-animation","device",key)?.takeIf{NexusRegistry(app).retainedOutput(it)}
                }.getOrNull()}
                if(state=="complete"&&published==null)status="Completed output cannot be reopened from Gallery"
                break
            }
            delay(750)
        }
    }
    fun capture(work:suspend (CancellationSignal)->Unit){
        if(!idle)return
        val signal=CancellationSignal();busy=signal
        scope.launch{try{work(signal)}
            catch(e:CancellationException){signal.cancel();throw e}
            catch(e:Exception){status=e.message?:"Selected source unavailable"}finally{if(busy===signal)busy=null}}
    }
    val images=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){uris->
        if(uris.isNotEmpty())capture{signal->
            val actual=withContext(Dispatchers.IO){uris.map{E04Original.capture(app,it,signal)}}
            references=(references+actual).distinctBy{it.sha};draft.put("originals",JSONArray(references.map{it.json()}))
            status="${references.size} selected illustrations retained"
        }
    }
    val modelFile=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)capture{signal->
            val model=withContext(Dispatchers.IO){E04OriginalModel.capture(app,uri,signal)}
            originalModel=model;rigModel=null;draft.putAll("model" to model.json(),"retainedModel" to null)
            selectionUnavailable=missingSelections.isNotEmpty()
            status="Original model retained"
        }
    }
    val motionFile=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)capture{signal->
            val (donor,clips)=withContext(Dispatchers.IO){
                val source=E04OriginalModel.capture(app,uri,signal)
                val pin=NexusOrdinaryVisualEdition.open(app,"E04",signal)
                val inspection=NexusAnimationGeneralRig.inspectOriginal(app,pin,source,signal)
                val rows=inspection.optJSONArray("originalSceneClips")?:inspection.getJSONArray("authoredClips")
                source to List(rows.length()){i->rows.getJSONObject(i).let{it.getInt("ordinal") to it.optString("name").ifBlank{"Clip ${i+1}"}}}
            }
            require(clips.isNotEmpty()){"The selected GLB contains no authored animation"}
            motionSource=donor;motionClips=clips;motionClip=clips.singleOrNull()?.first
            draft.put("donor",donor.json());draft.put("clips",JSONArray(clips.map{(id,name)->JSONObject().put("ordinal",id).put("name",name)}))
            draft.put("clip",motionClip?.toString())
        }
    }
    val soundFiles=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){uris->
        if(uris.isNotEmpty())capture{signal->
            val actual=withContext(Dispatchers.IO){uris.map{NexusAnimationOriginalAudio.capture(app,it,signal)}}
            saveAudio((sounds+actual).distinctBy{it.sha})
            status="Selected audio retained"
        }
    }
    fun create(){
        if(!idle||selectionUnavailable)return
        try{
            val clock=NexusSpatialOutput.timing(seconds,fps)
            val chosenResolution=NexusSpatialOutput.dimensions(width,height)
            require(motionSource==null||(mode==NexusAnimationStudioPlan.Mode.RIG&&motionClip!=null)){"Select the original motion clip and its model"}
            require(mode==NexusAnimationStudioPlan.Mode.RIG||selected.none(NexusSignedRigMotion::accepts)){"Selected joint motion requires a compatible model; the motion remains selected"}
            // Silent APNG never deletes or changes the retained audio draft.
            val audio=if(format==NexusAnimationStudioPlan.Format.APNG)emptyList()else sounds
            val exact=selected;val refs=references;val chosenModel=rigModel;val chosenOriginal=originalModel
            val donor=motionSource;val clip=motionClip
            val signal=CancellationSignal();busy=signal;published=null;status="Preparing E04"
            scope.launch{try{
                val id=withContext(Dispatchers.IO){NexusAnimationStudioJobs.enqueue(app,project,mode,"",exact,refs,clock.secondsCeiling,clock.fps,loop,format,
                    audio,signal,chosenModel,NexusSpatialOutput.steps(steps),chosenResolution,chosenOriginal,donor,clip,ordinaryFrames=clock.frames,themeSelections=draft.themeSelections(exact))}
                job=id;draft.put("job",id);state="queued";status="Animation queued";refresh++
            }catch(e:CancellationException){signal.cancel();throw e}
            catch(e:Exception){status=e.message?:"Animation unavailable"}
            catch(_:LinkageError){status="The matching native Animation runtime is unavailable"}
            finally{if(busy===signal)busy=null}}
        }catch(e:Exception){status=e.message?:"Check the output values"}
    }
    val contextual=LocalNexusContextualChrome.current
    LaunchedEffect(picker,detail){contextual(picker!=null||detail.isNotEmpty())}
    DisposableEffect(Unit){onDispose{contextual(false)}}
    picker?.let{role->
        NexusSpatialKnowledgePicker(activity,role,labels.getValue(role),all,selected,{row->
            run{
                val id=row.getString("namespace")
                selected=if(selected.any{it.getString("sha256")==row.getString("sha256")})selected.filterNot{it.getString("namespace")==id}
                    else selected.filterNot{it.getString("namespace")==id||(role !in setOf("K01","K03","K06")&&it.getString("profile")==role)}+row
                missingSelections=missingSelections.filterNot{it.first.optString("namespace")==id}
                draft.choose(selected+missingSelections.map{it.first})
                selectionUnavailable=missingSelections.isNotEmpty()||draft.text("retainedModel").isNotBlank()&&rigModel==null
            }
        },{picker=null});return
    }
    BackHandler(enabled=detail.isNotEmpty()){
        if(detail=="output"){cancelOutput();adjustmentState.removeState("animation-output")}
        closeDetail()
    }
    if(detail=="output"){
        adjustmentState.SaveableStateProvider("animation-output"){
            NexusAnimationOutputEditor(format,shownSize,actualDefault,width.isNotBlank(),seconds,fps,loop,sounds.size,
                draft.text("linked","true").toBoolean(),steps,
                onClose={cancelOutput();adjustmentState.removeState("animation-output");detail=""},
                onAudio={audioFromOutput=true;detail="audio"},apply={newFormat,w,h,n,rate,repeat,linked,workSteps->
                    draft.putAll("format" to newFormat.name,"width" to w,"height" to h,"seconds" to n,"fps" to rate,
                        "loop" to repeat,"linked" to linked.toString(),"steps" to workSteps,"sounds" to JSONArray(sounds.map{it.json()}),
                        "editingOutput" to null,"outputAudioDraft" to null)
                    adjustmentState.removeState("animation-output");detail=""
                })
        }
        return
    }
    Column(Modifier.fillMaxSize().padding(horizontal=24.dp).verticalScroll(rememberScrollState()).padding(bottom=100.dp),verticalArrangement=Arrangement.spacedBy(12.dp)){
        if(detail.isNotEmpty()){
            Row(verticalAlignment=Alignment.CenterVertically){Text(if(detail=="audio")"Audio" else "Model and motion",Modifier.weight(1f),fontSize=24.sp,color=NexusVisual.text)
                NexusFloatingAction("Close","Return to animation",::closeDetail)}
            if(detail=="audio"){
                NexusSpatialAction("Existing audio","Choose",idle){soundFiles.launch(arrayOf("audio/*"))}
                CreativeResultPicker(listOf("E05","E06"),"audio/wav",idle,project,personalRelevance=true){saved->
                    capture{signal->val cue=withContext(Dispatchers.IO){E04Sound.forAssembly(app,saved,signal,project)}
                        saveAudio((sounds+cue).distinctBy{it.sha})}
                }
                sounds.forEach{sound->NexusSpatialAction(sound.label?:sound.profile,"${"%.1f".format(java.util.Locale.ROOT,sound.samples.toDouble()/sound.rate)} s · Remove",idle){
                    saveAudio(sounds.filterNot{it.sha==sound.sha})
                }}
                if(format==NexusAnimationStudioPlan.Format.APNG)Text("APNG is silent. Return to Video to include these audio sources.",color=NexusVisual.muted)
            }else{
                CreativeResultPicker(listOf("E03"),NexusGeometryRetained.MIME,idle,project,personalRelevance=true){saved->
                    rigModel=saved;originalModel=null;draft.putAll("retainedModel" to NexusIntegratedResults.uri(app,saved).toString(),"model" to null)
                    selectionUnavailable=missingSelections.isNotEmpty()
                }
                NexusSpatialAction("Existing GLB","Choose",idle){modelFile.launch(arrayOf(NexusGeometryRetained.MIME,"application/octet-stream"))}
                rigModel?.let{saved->NexusSpatialAction("Inspect selected model","GLB",idle){
                    runCatching{check(NexusFileOpen.openForReview(activity,NexusIntegratedResults.uri(app,saved),saved.mime,saved.name+".glb",-1L))}
                        .onFailure{status=it.message?:"Retained model unavailable"}
                }}
                originalModel?.let{model->NexusSpatialAction("Inspect selected model","GLB",idle){capture{signal->
                    val file=withContext(Dispatchers.IO){model.open(app,signal)}
                    check(NexusFileOpen.openForReview(activity,Uri.fromFile(file),NexusGeometryRetained.MIME,"Selected model.glb",-1L))
                }}}
                (rigModel?.name?:originalModel?.let{"Selected GLB"})?.let{label->NexusSpatialAction(label,"Remove",idle){
                    rigModel=null;originalModel=null;draft.putAll("model" to null,"retainedModel" to null);selectionUnavailable=missingSelections.isNotEmpty()
                }}
                NexusSpatialAction("Original motion clip","Choose GLB",idle){motionFile.launch(arrayOf(NexusGeometryRetained.MIME,"application/octet-stream"))}
                if(motionSource!=null){
                    motionClips.forEach{(ordinal,name)->NexusSpatialAction(name,if(motionClip==ordinal)"Selected" else "Choose",idle){
                        motionClip=ordinal;draft.put("clip",ordinal.toString())
                    }}
                    NexusSpatialAction("Original motion","Remove",idle){
                        motionSource=null;motionClip=null;motionClips=emptyList()
                        for(key in listOf("donor","clip","clips"))draft.put(key,null)
                    }
                }
            }
            NexusSpatialPrimary("Done",action=::closeDetail)
            return@Column
        }
        Text("E04",fontSize=11.sp,letterSpacing=1.sp,color=NexusVisual.muted)
        Text("Animation",fontSize=27.sp,color=NexusVisual.text)
        references.firstOrNull()?.let{NexusSpatialOriginalPreview(app,it,Modifier.fillMaxWidth().heightIn(max=300.dp))}
        NexusSpatialAction("Illustration",if(references.isEmpty())"Choose" else "${references.size} selected",idle){images.launch(arrayOf("image/*"))}
        references.forEach{ref->NexusSpatialAction("${ref.width} × ${ref.height}","Remove",idle){
            references=references.filterNot{it.sha==ref.sha};draft.put("originals",JSONArray(references.map{it.json()}))
        }}
        for((role,title) in labels){
            val chosen=selected.filter{it.optString("profile")==role}
            NexusSpatialAction(title,chosen.joinToString(" · "){it.optString("title")}.ifBlank{if(role=="K06")"Automatic" else "Choose"},idle){picker=role}
            if(role=="K03")chosen.forEach{theme->NexusSpatialThemeControls(app,draft,theme,idle)}
        }
        NexusSpatialAction("Audio",if(sounds.isEmpty())"Choose" else "${sounds.size} selected",idle){detail="audio"}
        NexusSpatialAction("Model",rigModel?.name?:if(originalModel!=null)"GLB selected" else "Optional",idle){detail="model"}
        if(selectionUnavailable){
            Text(status,color=NexusVisual.error)
            NexusSpatialAction("Retry exact selection",enabled=idle){scope.launch{reload()}}
            missingSelections.forEach{(choice,reason)->
                Text(reason,color=NexusVisual.muted,fontSize=12.sp)
                NexusSpatialAction(choice.optString("title").ifBlank{"Unavailable Knowledge"},"Remove",idle){
                    missingSelections=missingSelections.filterNot{it.first.optString("sha256")==choice.optString("sha256")}
                    draft.choose(selected+missingSelections.map{it.first})
                    selectionUnavailable=missingSelections.isNotEmpty()||draft.text("retainedModel").isNotBlank()&&rigModel==null
                }
            }
            if(draft.text("retainedModel").isNotBlank()&&rigModel==null)NexusSpatialAction("Unavailable model","Remove",idle){
                draft.put("retainedModel",null);selectionUnavailable=missingSelections.isNotEmpty()
            }
        }
        Spacer(Modifier.height(20.dp))
        Text("OUTPUT",color=NexusVisual.muted,fontSize=11.sp,letterSpacing=1.sp)
        NexusSpatialAction("${format.label} · ${shownSize?.let{"${it.first} × ${it.second}"}?:"Automatic"} · $fps fps · $seconds s${if(steps.isBlank())"" else " · $steps steps"}",
            "",idle){beginOutput();detail="output"}
        if(editionIssue&&shownSize==null)Text("Native edition dimensions unavailable until the retained edition can be opened.",color=NexusVisual.muted,fontSize=13.sp)
        if(format==NexusAnimationStudioPlan.Format.APNG&&sounds.isNotEmpty())Text("Silent APNG · audio retained for Video",color=NexusVisual.muted,fontSize=13.sp)
        if(running)NexusSpatialPrimary("Pause"){job?.let{id->scope.launch{withContext(Dispatchers.IO){NexusAnimationStudioJobs.pause(app,id)};refresh++}}}
        else if(busy!=null)NexusSpatialPrimary("Stop"){busy?.cancel()}
        else NexusSpatialPrimary("Animate",idle&&!selectionUnavailable){create()}
        if(state in setOf("paused","blocked")&&job!=null)NexusSpatialAction("Resume same animation",enabled=idle){
            val id=checkNotNull(job);scope.launch{withContext(Dispatchers.IO){NexusAnimationStudioJobs.resume(app,id)};state="queued";refresh++}
        }
        if(status.isNotBlank())Text(status,color=NexusVisual.muted,fontSize=13.sp)
        published?.let{item->NexusSpatialAction("Open completed animation",enabled=idle){
            runCatching{check(NexusFileOpen.openNative(activity,NexusLibraryProvider.uriForItem(app,item),item.mime,item.displayName,-1L))}
                .onFailure{status=it.message?:"Published animation unavailable"}
        }}
    }
}

/** Contextual output clone: no durable selection changes until Apply. A
 * Cancel or Back leaves dimensions, audio and timing exactly as before. */
@Composable private fun NexusAnimationOutputEditor(current:NexusAnimationStudioPlan.Format,size:Pair<Int,Int>?,nativeDefault:Pair<Int,Int>?,custom:Boolean,
    duration:String,frameRate:String,repeating:Boolean,audioCount:Int,initialLink:Boolean,initialSteps:String,onClose:()->Unit,onAudio:()->Unit,
    apply:(NexusAnimationStudioPlan.Format,String,String,String,String,Boolean,Boolean,String)->Unit){
    var format by rememberSaveable{mutableStateOf(current)}
    var w by rememberSaveable{mutableStateOf(size?.first?.toString().orEmpty())}
    var h by rememberSaveable{mutableStateOf(size?.second?.toString().orEmpty())}
    var automatic by rememberSaveable{mutableStateOf(!custom)}
    var seconds by rememberSaveable{mutableStateOf(duration)}
    var fps by rememberSaveable{mutableStateOf(frameRate)}
    var steps by rememberSaveable{mutableStateOf(initialSteps)}
    var loop by rememberSaveable{mutableStateOf(repeating)}
    var linked by rememberSaveable{mutableStateOf(initialLink)}
    var editingRatio by rememberSaveable{mutableStateOf(false)}
    var ratioInput by rememberSaveable{mutableStateOf("")}
    var error by rememberSaveable{mutableStateOf("")}
    fun dimension(value:String,isWidth:Boolean){
        val before=runCatching{NexusSpatialOutput.dimensions(w,h)}.getOrNull()?:size
        automatic=false
        if(isWidth)w=value else h=value
        if(linked&&before!=null){
            val entered=value.toLongOrNull()?.takeIf{it in 1..Int.MAX_VALUE}
            if(entered!=null){
                val target=if(isWidth)(entered*before.second+before.first/2)/before.first else (entered*before.first+before.second/2)/before.second
                if(target in 1..Int.MAX_VALUE){if(isWidth)h=target.toString()else w=target.toString()}
            }
        }
    }
    val actual=runCatching{NexusSpatialOutput.dimensions(w,h)}.getOrNull()
    Column(Modifier.fillMaxSize().padding(horizontal=24.dp).verticalScroll(rememberScrollState()).padding(bottom=72.dp),verticalArrangement=Arrangement.spacedBy(16.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){Text("Animation output",fontSize=25.sp,color=NexusVisual.text,modifier=Modifier.weight(1f))
            NexusFloatingAction("Close","Cancel output changes",onClose)}
        Row(horizontalArrangement=Arrangement.spacedBy(30.dp)){NexusAnimationStudioPlan.Format.entries.forEach{option->
            Text(if(option==NexusAnimationStudioPlan.Format.APNG)"APNG" else "Video",Modifier.clickable{format=option}.padding(vertical=10.dp),
                color=if(format==option)NexusVisual.accent else NexusVisual.muted,fontSize=17.sp)
        }}
        Row(verticalAlignment=Alignment.CenterVertically){
            NexusSpatialField("WIDTH · px",w,{dimension(it,true)},Modifier.weight(1f))
            Text(if(linked)"Linked" else "Unlinked",Modifier.clickable{linked=!linked}.padding(12.dp),color=if(linked)NexusVisual.accent else NexusVisual.muted)
            NexusSpatialField("HEIGHT · px",h,{dimension(it,false)},Modifier.weight(1f))
        }
        NexusSpatialAction("Aspect ratio",actual?.let{NexusSpatialOutput.ratio(it.first,it.second)}?:"Automatic"){
            ratioInput=actual?.let{NexusSpatialOutput.ratio(it.first,it.second)}.orEmpty();editingRatio=!editingRatio
        }
        if(editingRatio){
            NexusSpatialField("CUSTOM RATIO",ratioInput,{value->
                ratioInput=value
                val parts=value.split(':')
                val a=parts.getOrNull(0)?.trim()?.toLongOrNull()?.takeIf{it in 1..Int.MAX_VALUE}
                val b=parts.getOrNull(1)?.trim()?.toLongOrNull()?.takeIf{it in 1..Int.MAX_VALUE}
                val currentWidth=w.toLongOrNull()?.takeIf{it in 1..Int.MAX_VALUE}
                error="Enter a positive aspect ratio, such as 16:9, with an exact width"
                if(parts.size==2&&a!=null&&b!=null&&currentWidth!=null){
                    val candidate=(currentWidth*b+a/2)/a
                    if(candidate in 1..Int.MAX_VALUE){h=candidate.toString();automatic=false;linked=true;error=""}
                    else error="The ratio exceeds a representable pixel dimension"
                }
            })
            NexusSpatialAction("Done"){if(error.isBlank())editingRatio=false}
        }
        NexusSpatialAction("Swap orientation"){val first=w;w=h;h=first;automatic=false}
        NexusSpatialAction("Automatic dimensions",if(automatic)"Selected" else ""){
            w=nativeDefault?.first?.toString().orEmpty();h=nativeDefault?.second?.toString().orEmpty();automatic=true
        }
        Row(horizontalArrangement=Arrangement.spacedBy(16.dp)){
            NexusSpatialField("DURATION · s",seconds,{seconds=it},Modifier.weight(1f))
            NexusSpatialField("FRAME RATE · fps",fps,{fps=it},Modifier.weight(1f))
        }
        NexusSpatialField("LEARNED INTEGRATION STEPS · Automatic if blank",steps,{steps=it})
        NexusSpatialAction("Loop",if(loop)"On" else "Off"){loop=!loop}
        NexusSpatialAction("Audio",if(audioCount==0)"Choose" else "$audioCount selected",action=onAudio)
        if(format==NexusAnimationStudioPlan.Format.APNG)Text("APNG is silent. Your audio selection is retained when you return to Video.",color=NexusVisual.muted)
        if(error.isNotBlank())Text(error,color=NexusVisual.error)
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
            Text("Cancel",Modifier.clickable(onClick=onClose).padding(12.dp),color=NexusVisual.muted,fontSize=15.sp)
            Text("Apply",Modifier.clickable{
                try{
                    require(!editingRatio||error.isBlank()){"Apply a valid aspect ratio first"}
                    if(!automatic)require(NexusSpatialOutput.dimensions(w,h)!=null){"Enter the exact width and height, or choose Automatic dimensions"}
                    NexusSpatialOutput.timing(seconds,fps)
                    NexusSpatialOutput.steps(steps)
                    apply(format,if(automatic)"" else w,if(automatic)"" else h,seconds,fps,loop,linked,steps)}
                catch(e:Exception){error=e.message?:"Check output values"}
            }.padding(12.dp),color=NexusVisual.accent,fontSize=16.sp)
        }
    }
}
