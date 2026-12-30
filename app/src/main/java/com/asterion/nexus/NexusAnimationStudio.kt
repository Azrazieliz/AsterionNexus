package com.asterion.nexus

import android.app.Activity
import android.content.Intent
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

/** Everyday E04: choose actual Knowledge, optional originals, an authored
 * plan when useful, and duration. No external Control brief or manual Director
 * is necessary to submit the exact local native take. */
@OptIn(ExperimentalLayoutApi::class)
@Composable internal fun NexusAnimationStudio(activity:Activity,project:String?,hostIdle:Boolean){
    val app=activity.applicationContext;val scope=rememberCoroutineScope()
    val labels=linkedMapOf("K01" to "Character","K02" to "Methodology","K03" to "Theme","K04" to "Art Style","K06" to "Motion")
    var mode by remember(project){mutableStateOf(NexusAnimationStudioPlan.Mode.PLANNED)}
    var format by remember(project){mutableStateOf(NexusAnimationStudioPlan.Format.VIDEO)}
    var plan by remember(project){mutableStateOf("")};var seconds by remember(project){mutableStateOf("8")};var fps by remember(project){mutableStateOf("24")};var steps by remember(project){mutableStateOf("")}
    var resolution by remember(project){mutableStateOf("")};var loop by remember(project){mutableStateOf(false)};var selected by remember(project){mutableStateOf<Map<String,JSONObject>>(emptyMap())}
    var all by remember(project){mutableStateOf<List<JSONObject>?>(null)};var picker by remember{mutableStateOf<String?>(null)};var filter by remember{mutableStateOf("")}
    var references by remember(project){mutableStateOf<List<E04Original>>(emptyList())};var sounds by remember(project){mutableStateOf<List<E04Sound>>(emptyList())}
    var audioPicker by remember{mutableStateOf(false)};var signed by remember{mutableStateOf(false)};var training by remember{mutableStateOf(false)}
    var status by remember{mutableStateOf("")};var busy by remember{mutableStateOf<CancellationSignal?>(null)};var job by androidx.compose.runtime.saveable.rememberSaveable(project){mutableStateOf<String?>(null)}
    var state by remember(project){mutableStateOf("")};var refresh by remember{mutableIntStateOf(0)};var output by remember(project){mutableStateOf<NexusDirectorResultOpen.Target?>(null)}
    val running=state in setOf("queued","running");val idle=hostIdle&&!running&&busy==null
    val read=remember(project){CancellationSignal()};DisposableEffect(read){onDispose{read.cancel();busy?.cancel()}}
    LaunchedEffect(read){all=withContext(Dispatchers.IO){runCatching{NexusVisualKnowledge.list(app,"E04",read,responsiveRig=true,typedConstruction=true).filter{it.optString("project").let{p->p.isBlank()||p==project.orEmpty()}}}.getOrDefault(emptyList())}}
    LaunchedEffect(project,job,refresh){
        if(job==null)job=withContext(Dispatchers.IO){NexusAnimationStudioJobs.latest(app,project)?.getString("id")}
        val id=job?:return@LaunchedEffect
        while(true){val row=withContext(Dispatchers.IO){NexusAnimationStudioJobs.read(app,id)}?:break
            state=row.getString("state");status=row.optString("message");if(state in setOf("complete","paused","blocked")){
                output=withContext(Dispatchers.IO){runCatching{NexusAnimationStudioJobs.result(app,row,read)}.getOrNull()};break};delay(750)}
    }
    val images=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){uris->
        if(!idle||uris.isEmpty())return@rememberLauncherForActivityResult
        val signal=CancellationSignal();busy=signal;status="Retaining original illustrations"
        scope.launch{try{val actual=withContext(Dispatchers.IO){uris.map{NexusAnimationOriginalsCapture(app,it,signal)}}
            signal.throwIfCanceled();references=(references+actual).distinctBy{it.sha};status="${references.size} reference illustrations retained"
        }catch(e:Exception){status=e.message?:"Original unavailable"}finally{if(busy===signal)busy=null}}
    }
    fun label(row:JSONObject)=row.optString("title").ifBlank{labels[row.optString("profile")].orEmpty()}
    var rigModel by remember(project){mutableStateOf<NexusIntegratedResults.Saved?>(null)}
    var originalModel by remember(project){mutableStateOf<E04OriginalModel?>(null)}
    var motionSource by remember(project){mutableStateOf<E04OriginalModel?>(null)}
    var motionClips by remember(project){mutableStateOf<List<Pair<Int,String>>>(emptyList())}
    var motionClip by remember(project){mutableStateOf<Int?>(null)}
    val motionFile=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(!idle||uri==null)return@rememberLauncherForActivityResult
        val signal=CancellationSignal();busy=signal;status="Opening the authored motion clips"
        scope.launch{try{
            val (donor,clips)=withContext(Dispatchers.IO){
                val source=E04OriginalModel.capture(app,uri,signal)
                val pin=NexusOrdinaryVisualEdition.open(app,"E04",signal)
                val rows=NexusAnimationGeneralRig.inspectOriginal(app,pin,source,signal).getJSONArray("authoredClips")
                source to List(rows.length()){i->val row=rows.getJSONObject(i);val ordinal=row.getInt("ordinal");ordinal to row.optString("name").takeUnless{row.isNull("name")||it.isBlank()}.orEmpty().ifBlank{"Clip ${ordinal+1}"}}
            }
            require(clips.isNotEmpty()){"The selected GLB contains no authored skeletal animation"}
            signal.throwIfCanceled();motionSource=donor;motionClips=clips;motionClip=clips.singleOrNull()?.first
            status="Choose the original motion clip"
        }catch(e:Exception){status=e.message?:"Original motion unavailable"}finally{if(busy===signal)busy=null}}
    }
    val modelFile=rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(!idle||uri==null)return@rememberLauncherForActivityResult
        val signal=CancellationSignal();busy=signal;status="Retaining the original 3D model"
        scope.launch{try{val original=withContext(Dispatchers.IO){E04OriginalModel.capture(app,uri,signal)}
            signal.throwIfCanceled();originalModel=original;rigModel=null;status="Original model retained; rig verified during creation"
        }catch(e:Exception){status=e.message?:"Original model unavailable"}finally{if(busy===signal)busy=null}}
    }
    val soundFiles=rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()){uris->
        if(!idle||uris.isEmpty())return@rememberLauncherForActivityResult
        val signal=CancellationSignal();busy=signal;status="Retaining selected original audio"
        scope.launch{try{val actual=withContext(Dispatchers.IO){uris.map{NexusAnimationOriginalAudio.capture(app,it,signal)}}
            sounds=(sounds+actual).distinctBy{it.sha};format=NexusAnimationStudioPlan.Format.VIDEO;status="${sounds.size} synchronized sound sources retained"
        }catch(e:Exception){status=e.message?:"Original audio unavailable"}finally{if(busy===signal)busy=null}}
    }
    fun create(){if(!idle)return;val n=seconds.toIntOrNull();val rate=fps.toIntOrNull();if(n==null||rate==null||n<=0||rate<=0){status="Enter a positive duration and frame rate";return}
        val donor=motionSource.takeIf{mode==NexusAnimationStudioPlan.Mode.RIG}
        val donorClip=motionClip.takeIf{donor!=null}
        if(donor!=null&&(donorClip==null||references.isNotEmpty()||selected.values.any{it.optString("profile")=="K06"}||plan.isNotBlank())){status="Choose a clip and remove the separate action plan, illustrations and Motion Knowledge";return}
        val direct=donor!=null||mode==NexusAnimationStudioPlan.Mode.REFERENCE&&selected.values.any(NexusResponsiveMotion::accepts);val chosenSteps=steps.takeIf{!direct&&it.isNotBlank()}?.toIntOrNull();if(!direct&&steps.isNotBlank()&&(chosenSteps==null||chosenSteps<=0)){status="Enter a positive integration step count or leave Automatic";return}
        val chosenResolution=if(resolution.isBlank())null else {
            val parts=resolution.trim().split(Regex("[xX×]"));val w=parts.getOrNull(0)?.trim()?.toIntOrNull();val h=parts.getOrNull(1)?.trim()?.toIntOrNull()
            if(parts.size!=2||w==null||h==null||w<=0||h<=0){status="Enter a resolution such as 1280 × 720, or leave Automatic";return};w to h
        }
        val signal=CancellationSignal();busy=signal;output=null;val exact=selected.values.toList();val refs=references;val audio=sounds;val text=if(!direct)plan else "";val selectedMode=mode;val selectedFormat=format;val repeat=loop;val exactRig=rigModel;val exactOriginal=originalModel
        scope.launch{try{val id=withContext(Dispatchers.IO){NexusAnimationStudioJobs.enqueue(app,project,selectedMode,text,exact,refs,n,rate,repeat,selectedFormat,audio,signal,exactRig,chosenSteps,chosenResolution,exactOriginal,donor,donorClip)}
            job=id;state="queued";status="Animation queued";refresh++
        }catch(e:Exception){status=e.message?:"Animation unavailable"}catch(e:LinkageError){status="The matching native Animation runtime is unavailable"}finally{if(busy===signal)busy=null}}
    }
    Column(Modifier.fillMaxWidth(),verticalArrangement=Arrangement.spacedBy(10.dp)){
        Text("Animation Studio",style=MaterialTheme.typography.headlineSmall)
        FlowRow(horizontalArrangement=Arrangement.spacedBy(6.dp)){for(option in NexusAnimationStudioPlan.Mode.entries)FilterChip(mode==option,{mode=option;if(option!=NexusAnimationStudioPlan.Mode.RIG)selected=selected.filterValues{!NexusSignedRigMotion.accepts(it)&&(option!=NexusAnimationStudioPlan.Mode.PLANNED||!NexusResponsiveMotion.accepts(it))}},enabled=idle,label={Text(option.label)})}
        if(mode==NexusAnimationStudioPlan.Mode.PLANNED)OutlinedTextField(plan,{plan=it},enabled=idle,label={Text("Authored plan (optional with Knowledge)")},minLines=3,modifier=Modifier.fillMaxWidth())
        else if(mode==NexusAnimationStudioPlan.Mode.REFERENCE){
            val authored=selected.values.any(NexusResponsiveMotion::accepts)
            Text(if(authored)"Direct authored Motion animates one original illustration at its actual resolution by default. Select only Motion Knowledge for this source-preserving route." else "Choose an illustration. E04 constructs its motion using the selected references and Knowledge.")
            if(!authored)OutlinedTextField(plan,{plan=it},enabled=idle,label={Text("Action to animate (optional)")},minLines=2,modifier=Modifier.fillMaxWidth())
        }
        else{
            Text("Choose a 3D model. Use Motion Knowledge or a plan for rigged models, or select authored GLB motion to transfer its supported rig and skin to corresponding original surfaces, including proportion-changed or remodeled models.")
            OutlinedTextField(plan,{plan=it},enabled=idle,label={Text("Action or pose plan (optional with Knowledge)")},minLines=2,modifier=Modifier.fillMaxWidth())
            CreativeResultPicker(listOf("E03"),"model/gltf-binary",idle,project,personalRelevance=true){item->rigModel=item;originalModel=null}
            OutlinedButton(enabled=idle,onClick={modelFile.launch(arrayOf("model/gltf-binary","application/octet-stream"))},modifier=Modifier.fillMaxWidth()){Text("Choose existing GLB model")}
            originalModel?.let{Text("Original GLB · "+it.sha.take(8));TextButton(enabled=idle,onClick={originalModel=null}){Text("Remove model")}}
            rigModel?.let{Text(it.name);TextButton(enabled=idle,onClick={rigModel=null}){Text("Remove model")}}
            OutlinedButton(enabled=idle,onClick={motionFile.launch(arrayOf("model/gltf-binary","application/octet-stream"))},modifier=Modifier.fillMaxWidth()){Text("Use original GLB motion (optional)")}
            motionSource?.let{
                Text("Original motion · "+it.sha.take(8))
                for((ordinal,name) in motionClips)FilterChip(motionClip==ordinal,{motionClip=ordinal},enabled=idle,label={Text(name)})
                TextButton(enabled=idle,onClick={motionSource=null;motionClip=null;motionClips=emptyList()}){Text("Remove original motion")}
            }
        }
        OutlinedButton(enabled=idle,onClick={images.launch(arrayOf("image/*"))},modifier=Modifier.fillMaxWidth()){Text("Choose illustrations · ${references.size}")}
        if(references.isNotEmpty()){
            Text("References follow the selected order, first to last.",style=MaterialTheme.typography.bodySmall)
            references.forEachIndexed{i,source->Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("${i+1} · ${source.width} × ${source.height} · ${source.sha.take(8)}");TextButton(enabled=idle,onClick={references=references.filterIndexed{j,_->j!=i}}){Text("Remove")}}}
        }
        for((role,title) in labels){val chosen=selected.values.filter{it.optString("profile")==role}
            OutlinedButton(onClick={picker=role;filter=""},enabled=idle,modifier=Modifier.fillMaxWidth()){
                Column(Modifier.fillMaxWidth()){Text(title,style=MaterialTheme.typography.labelLarge);Text(chosen.joinToString(", ",transform=::label).ifBlank{"Choose"})}}
        }
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){OutlinedTextField(seconds,{seconds=it},enabled=idle,singleLine=true,label={Text("Seconds")},modifier=Modifier.weight(1f));OutlinedTextField(fps,{fps=it},enabled=idle,singleLine=true,label={Text("FPS")},modifier=Modifier.weight(1f))}
        OutlinedTextField(steps,{steps=it},enabled=idle&&!(mode==NexusAnimationStudioPlan.Mode.RIG&&motionSource!=null)&&!(mode==NexusAnimationStudioPlan.Mode.REFERENCE&&selected.values.any(NexusResponsiveMotion::accepts)),singleLine=true,label={Text("Integration steps (Automatic if empty)")},modifier=Modifier.fillMaxWidth())
        OutlinedTextField(resolution,{resolution=it},enabled=idle,label={Text("Resolution (Automatic if empty)")},singleLine=true,modifier=Modifier.fillMaxWidth())
        Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){for(option in NexusAnimationStudioPlan.Format.entries)FilterChip(format==option,{format=option},enabled=idle&&(option!=NexusAnimationStudioPlan.Format.APNG||sounds.isEmpty()),label={Text(option.label)})}
        Row{Checkbox(loop,{loop=it},enabled=idle);Text("Loop")}
        TextButton(enabled=idle,onClick={audioPicker=!audioPicker}){Text(if(audioPicker)"Hide retained sound" else "Sound and dialogue · ${sounds.size}")}
        if(audioPicker){OutlinedButton(enabled=idle,onClick={soundFiles.launch(arrayOf("audio/*"))},modifier=Modifier.fillMaxWidth()){Text("Choose existing audio")};CreativeResultPicker(listOf("E05","E06"),"audio/wav",idle,project,personalRelevance=true){saved->
            val signal=CancellationSignal();busy=signal;scope.launch{try{val cue=withContext(Dispatchers.IO){E04Sound.forAssembly(app,saved,signal,project)};sounds=(sounds+cue).distinctBy{it.sha};format=NexusAnimationStudioPlan.Format.VIDEO}catch(e:Exception){status=e.message?:"Sound unavailable"}finally{if(busy===signal)busy=null}}
        };sounds.forEach{sound->Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){Text("${sound.label?:sound.profile} · ${"%.1f".format(java.util.Locale.ROOT,sound.samples.toDouble()/sound.rate)} s");TextButton(enabled=idle,onClick={sounds=sounds.filterNot{it.sha==sound.sha}}){Text("Remove")}}}}
        if(running)OutlinedButton(onClick={val id=job?:return@OutlinedButton;scope.launch{withContext(Dispatchers.IO){NexusAnimationStudioJobs.pause(app,id)};refresh++}},modifier=Modifier.fillMaxWidth()){Text("Pause")}
        else if(busy!=null)OutlinedButton(onClick={busy?.cancel()},modifier=Modifier.fillMaxWidth()){Text("Stop")}
        else Button(onClick=::create,enabled=idle&&(when(mode){NexusAnimationStudioPlan.Mode.REFERENCE->references.isNotEmpty();NexusAnimationStudioPlan.Mode.RIG->(rigModel!=null||originalModel!=null)&&(motionSource!=null&&motionClip!=null||selected.isNotEmpty()||references.isNotEmpty()||plan.isNotBlank());else->selected.isNotEmpty()||references.isNotEmpty()||plan.isNotBlank()}),modifier=Modifier.fillMaxWidth()){Text("Create animation")}
        if(state in setOf("paused","blocked")&&job!=null)TextButton(enabled=idle,onClick={val id=job?:return@TextButton;scope.launch{withContext(Dispatchers.IO){NexusAnimationStudioJobs.resume(app,id)};refresh++}}){Text("Continue same animation")}
        if(status.isNotBlank())Text(status,style=MaterialTheme.typography.bodyMedium)
        output?.let{result->Button(enabled=idle,onClick={activity.startActivity(result.intent(activity))},modifier=Modifier.fillMaxWidth()){Text("Play and inspect animation")}}
        TextButton(enabled=idle,onClick={training=true}){Text("Train from videos and GIFs")}
        NexusAnimationHeldoutPanel(idle)
        TextButton(enabled=idle,onClick={activity.startActivity(NexusExecutableResultsActivity.intent(activity,"E04",project))}){Text("Saved animations")}
        TextButton(enabled=idle,onClick={signed=!signed}){Text(if(signed)"Hide signed plans" else "Previously approved signed plans")}
        if(signed)NexusSignedE04FileView(null,project.orEmpty(),{result->activity.startActivity(result.intent(activity))},ordinaryInline=true,hostIdle=idle)
        TextButton(enabled=idle,onClick={val signal=CancellationSignal();busy=signal;scope.launch{try{val pin=withContext(Dispatchers.IO){NexusOrdinaryVisualEdition.open(app,"E04",signal)};activity.startActivity(Intent(activity,NexusAnimationSequenceActivity::class.java).setData(NexusPrivateReviewSource.uri(app,pin)).putExtra("project",project.orEmpty()))}catch(e:Exception){status=e.message?:"Director unavailable"}finally{if(busy===signal)busy=null}}}){Text("Advanced Director · 2D and 3D")}
    }
    if(training)NexusExecutableTrainingChoice(activity,"E04",project=project.orEmpty()){training=false}
    picker?.let{role->AlertDialog(onDismissRequest={picker=null},title={Text(labels.getValue(role))},text={Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
        OutlinedTextField(filter,{filter=it},label={Text("Find Knowledge")},singleLine=true);val rows=all.orEmpty().filter{it.optString("profile")==role&&label(it).contains(filter,true)&&
            (mode!=NexusAnimationStudioPlan.Mode.PLANNED||!NexusResponsiveMotion.accepts(it))&&
            (mode==NexusAnimationStudioPlan.Mode.RIG||!NexusSignedRigMotion.accepts(it))}
        if(rows.isEmpty())Text(if(all==null)"Loading Knowledge…" else "No matching saved Knowledge")
        LazyColumn(Modifier.heightIn(max=360.dp)){items(rows,key={it.getString("namespace")}){row->val id=row.getString("namespace");TextButton(onClick={selected=if(id in selected)selected-id else if(role in setOf("K01","K06"))selected+(id to row) else selected.filterValues{it.optString("profile")!=role}+(id to row);if(role !in setOf("K01","K06"))picker=null}){Text((if(id in selected)"✓ " else "")+label(row))}}}
    }},confirmButton={TextButton(onClick={picker=null}){Text("Done")}})}
}
private fun NexusAnimationOriginalsCapture(c:android.content.Context,uri:android.net.Uri,signal:CancellationSignal)=E04Original.capture(c,uri,signal)
