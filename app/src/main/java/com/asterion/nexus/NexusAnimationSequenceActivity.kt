package com.asterion.nexus

import android.os.Bundle
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONObject

/** An editing mode of the opener's exact E04 edition. No new runtime or
 * producer selection. Entering this screen never authorizes learning. */
class NexusAnimationSequenceActivity:ComponentActivity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val pin=runCatching{NexusPrivateReviewSource.parse(this,requireNotNull(intent.data))}
            .getOrNull()?.takeIf{it.kind=="integrated"&&it.profile=="E04"}?:run{finish();return}
        val project=intent.getStringExtra("project").orEmpty()
        setContent{NexusSkin{Director(pin,project)}}
    }
    @Composable private fun Director(pin:NexusPrivateReviewSource.Binding,project:String){
        val scope=rememberCoroutineScope()
        val account=applicationContext
        val store=NexusAnimationTakes
        val permit=intent.getStringExtra(NexusMeasuredProduction.EXTRA)
        val scroll=rememberScrollState()
        // Only restore an immutable private locator. The timeline, retained
        // pictures, approvals and in-progress jobs never enter saved state.
        var restorePlan by rememberSaveable(pin.sha,project){mutableStateOf(intent.getStringExtra("plan").orEmpty())}
        var restoreShot by rememberSaveable(pin.sha,project){mutableStateOf(intent.getStringExtra("reviewShot").orEmpty())}
        fun fresh()=if(permit==null)E04Take(project)else E04Take(project,seed="0")
        var take by remember{mutableStateOf(fresh())}
        var original by remember{mutableStateOf<String?>(null)}
        var selected by remember{mutableIntStateOf(0)}
        var after by remember{mutableStateOf<NexusAnimationTakes.Cursor?>(null)}
        var more by remember{mutableStateOf(false)}
        var damaged by remember{mutableIntStateOf(0)}
        var ready by remember{mutableStateOf(false)}
        var launched by remember{mutableStateOf(false)}
        var history by remember{mutableStateOf(emptyList<NexusAnimationTakes.Saved>())}
        var knowledge by remember{mutableStateOf(emptyList<JSONObject>())}
        var knowledgePending by remember{mutableStateOf(permit==null)}
        var knowledgeUnavailable by remember{mutableStateOf(false)}
        var shelf by remember{mutableIntStateOf(0)}
        var job by remember{mutableStateOf<CancellationSignal?>(null)}
        var status by remember{mutableStateOf("")}
        var version by remember{mutableIntStateOf(0)}
        var target by remember{mutableStateOf<String?>(null)}
        var lens by remember{mutableStateOf(false)}
        var busy by remember{mutableStateOf(true)}
        var drawingRoute by remember(permit,pin){mutableStateOf(false)}
        val idle=job==null&&!busy
        val initialRepair=if(!ready&&target!=null)take.repair else null
        var repair by remember(original,target){mutableStateOf(initialRepair)}
        val shot=take.shots[selected]
        val takeDigest=remember(take){NexusCorpusProtocol.digest(take.json())}
        val canChange=idle&&(target==null||target==shot.id)
        val global=idle&&target==null
        fun update(next:E04Shot){take=take.copy(shots=take.shots.map{if(it.id==next.id)next else it})}
        suspend fun load(key:String,focus:String?=null){
            val (saved,retained)=withContext(Dispatchers.IO){
                val base=store.base(account,pin)
                val plan=store.read(base,key)
                require(plan.project==project){"This plan belongs to another project."}
                plan to store.published(base,key)
            }
            val lock=if(retained)null else saved.reviseOnly
            // A diagnostic may suggest a cut, never release a protected edit.
            val index=saved.shots.indexOfFirst{it.id==(lock?:focus)}.coerceAtLeast(0)
            take=saved;selected=index;target=lock;original=key;ready=retained
            restorePlan=key;restoreShot=saved.shots[index].id
            status=if(retained)"Opened a retained sequence. Edits keep the original."
                else "Opened an unfinished plan. Resume to reuse its completed windows."
        }
        fun open(key:String){
            busy=true
            scope.launch{
                try{load(key)}catch(e:CancellationException){throw e}
                catch(e:Exception){status=e.message?:"The saved plan could not be opened"}
                finally{busy=false}
            }
        }
        DisposableEffect(Unit){onDispose{job?.cancel()}}
        LaunchedEffect(shelf,permit){
            if(permit==null){
                knowledgePending=true
                try{
                    knowledge=withContext(Dispatchers.IO){NexusVisualKnowledge.list(account,"E04")}
                    knowledgeUnavailable=false
                }catch(e:CancellationException){throw e}
                catch(_:Exception){knowledgeUnavailable=true}
                finally{knowledgePending=false}
            }
        }
        LaunchedEffect(version,after){
            busy=true
            try{
                if(permit!=null)drawingRoute=withContext(Dispatchers.IO){
                    NexusMeasuredProduction.current(account,pin,permit)?.drawnInterval==true
                }
                if(!launched){
                    launched=true
                    if(restorePlan.isNotBlank())try{load(restorePlan,restoreShot)}
                    catch(e:CancellationException){throw e}
                    catch(e:Exception){
                        status=e.message?:"The previous revision could not be opened. Choose a saved plan."
                        restorePlan="";restoreShot=""
                    }
                }
                val cursor=after
                val page=withContext(Dispatchers.IO){store.history(store.base(account,pin),project,cursor){ensureActive()}}
                history=page.rows;more=page.more;damaged=page.damaged
            }catch(e:CancellationException){throw e}
            catch(e:Exception){status=e.message?:"Saved animations unavailable"}
            finally{busy=false}
        }
        Surface(Modifier.fillMaxSize()){
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(scroll).padding(18.dp),
                verticalArrangement=Arrangement.spacedBy(12.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    TextButton(onClick={finish()}){Text("‹  Animation")}
                    Spacer(Modifier.weight(1f))
                    TextButton(enabled=idle,onClick={
                        selected=0;take=fresh();original=null;ready=false;target=null;status=""
                        restorePlan="";restoreShot=""
                    }){Text("New sequence")}
                }
                Text("Direct a sequence",style=MaterialTheme.typography.headlineSmall)
                if(permit==null)NexusAssetBriefPanel(this@NexusAnimationSequenceActivity,pin,idle,
                    usePrevious={prior->open(prior.output.detail.getString("plan"))})
                if(permit!=null)Text(if(drawingRoute)
                    "Reviewed route · silent at seed 0. Move the camera in each shot, or use two drawings in a single shot with a fixed neutral camera. Only the reviewed Knowledge and 25% recall are used."
                    else "Reviewed route · silent cuts at seed 0. Move the camera in each shot. Only the opening frame, 25% recall and pinned Knowledge are used. Open the general Director for keys, staging, protected edits or sound.")
                Text("Animation · ${pin.revision.take(10)}   /   "+if(project.isBlank())"Independent" else "Selected project",
                    color=MaterialTheme.colorScheme.onSurfaceVariant)
                if(history.isNotEmpty()){
                    Text("Resume or revise",style=MaterialTheme.typography.titleSmall)
                    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        for(saved in history)FilterChip(selected=saved.key==original,enabled=idle,onClick={open(saved.key)},
                            label={Text(saved.name.take(36)+" · "+saved.key.take(7)+if(saved.ready)" · retained" else " · unfinished")})
                    }
                }
                if(after!=null||more)Row{
                    TextButton(enabled=idle&&after!=null,onClick={after=null}){Text("Latest revisions")}
                    if(more)TextButton(enabled=idle,onClick={after=history.last().cursor}){Text("Older revisions")}
                }
                if(damaged>0)Text("Some saved revisions need recovery. The original files were not removed.",color=MaterialTheme.colorScheme.error)
                take.brief?.let{
                    Text("Control brief "+it.take(12)+" · Opening it grants no read access. Local edits become a private alternative; only the exact signed plan can be returned.")
                }
                if(ready&&original==takeDigest){
                    key(pin.sha,takeDigest){
                        AnimationPlayback(pin,takeDigest,selected,idle)
                        AnimationExport(pin,checkNotNull(original),take.cues.isNotEmpty(),idle)
                        if(permit==null&&take.brief==null&&shot.frames>=3)key(pin,original,shot.id){
                            AnimationLoopEditor(pin,checkNotNull(original),shot,selected,take.fps,idle)
                        }
                        shot.surface?.skin?.let{rig->
                            if(shot.frames>1)AnimationRigExport(pin,checkNotNull(original),shot.id,idle,rig.morph!=null)
                        }
                    }
                    if(target==null&&permit==null){
                        OutlinedButton(enabled=idle,onClick={target=shot.id}){
                            Text("Revise only shot ${selected+1} · lock all other frames")
                        }
                    }
                }
                if(target!=null){
                    Text("Only shot ${take.shots.indexOfFirst{it.id==target}+1} can change. Timing, identity and every other frame are protected.")
                    val protectedParent=if(ready)original else take.parent
                    if(permit==null&&protectedParent!=null&&shot.id==target)key(protectedParent,shot.id){
                        AnimationRepairEditor(pin,protectedParent,shot,repair,idle){repair=it}
                    }
                    TextButton(enabled=idle,onClick={target=null}){Text("Allow unrestricted edits")}
                }
                OutlinedTextField(take.name,{take=take.copy(name=it)},Modifier.fillMaxWidth(),enabled=global,singleLine=true,label={Text("Sequence name")})
                Text("Shot list",style=MaterialTheme.typography.titleMedium)
                Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    take.shots.forEachIndexed{i,row->
                        FilterChip(selected==i,{selected=i;if(original==takeDigest)restoreShot=row.id},
                            label={Text("${i+1}    ${row.frames} fr")},enabled=idle)
                    }
                    TextButton(enabled=global&&(!drawingRoute||shot.keyIn==null),onClick={take=take.copy(shots=take.shots+E04Shot());selected=take.shots.lastIndex}){Text("+ Cut")}
                }
                OutlinedTextField(shot.instruction,{update(shot.copy(instruction=it))},Modifier.fillMaxWidth(),enabled=canChange,
                    minLines=2,label={Text("Shot ${selected+1} · subject and movement")})
                val frames=take.shots.sumOf{it.frames.toLong()}
                Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    OutlinedTextField(shot.frames.takeIf{it>0}?.toString().orEmpty(),{update(shot.copy(frames=it.toIntOrNull()?.coerceAtLeast(0)?:0))},
                        Modifier.weight(1f),enabled=global,singleLine=true,label={Text("Frames")})
                    OutlinedTextField(take.fps.takeIf{it>0}?.toString().orEmpty(),{take=take.copy(fps=it.toIntOrNull()?.coerceAtLeast(0)?:0)},
                        Modifier.weight(1f),enabled=global,singleLine=true,label={Text("FPS · all shots")})
                }
                if(take.fps>0)Text("$frames frames  ·  "+String.format("%.2f seconds",frames.toDouble()/take.fps))
                Row(Modifier.horizontalScroll(rememberScrollState())){
                    fun move(to:Int){val items=take.shots.toMutableList();items.add(to,items.removeAt(selected));take=take.copy(shots=items);selected=to}
                    TextButton(enabled=global&&selected>0,onClick={move(selected-1)}){Text("Earlier")}
                    TextButton(enabled=global&&selected<take.shots.lastIndex,onClick={move(selected+1)}){Text("Later")}
                    TextButton(enabled=global&&take.shots.size>1,onClick={
                        val next=take.shots.filterNot{it.id==shot.id};selected=minOf(selected,next.lastIndex);take=take.copy(shots=next)
                    }){Text("Remove shot")}
                    TextButton(enabled=canChange&&(!drawingRoute||shot.keyIn==null),onClick={lens=!lens}){Text(if(lens)"Hide camera" else "Camera path")}
                }
                if(permit==null||drawingRoute&&take.shots.size==1)key(shot.id,original){
                    var keyframes by remember{mutableStateOf(false)}
                    TextButton(onClick={keyframes=!keyframes},enabled=canChange){
                        Text(if(keyframes)"Hide artwork" else if(shot.keyIn==null)"Set keyframes" else "Edit keyframes")
                    }
                    if(keyframes){
                        Text(if(drawingRoute)
                            "Choose two visibly different project drawings to pin the opening and ending. The interval must exceed one learned window. No added cuts, camera motion, extra keys, sound or training."
                            else "Fit drawings from this project to the learned grid, keeping their proportions. E04 uses its acquired motion model between them, without training. The camera moves after these frames are pinned.")
                        val neutral=shot.from==E04Shot.neutral&&shot.to==E04Shot.neutral&&shot.ease
                        if(drawingRoute&&!neutral)TextButton(enabled=canChange,onClick={
                            update(shot.copy(from=E04Shot.neutral,to=E04Shot.neutral,ease=true));lens=false
                        }){Text("Reset this camera to neutral")}
                        for(end in listOf(false,true))key(end){
                            if(!end||shot.keyIn!=null){
                                val image=if(end)shot.keyOut else shot.keyIn
                                Text((if(end)"Closing · " else "Opening · ")+(image?.label()?:"Unpinned"))
                                AnimationArtPicker(canChange&&(!end||shot.frames>1)&&(!drawingRoute||neutral),project.takeIf{it.isNotBlank()}){art->
                                    update(if(end)shot.copy(keyOut=art) else shot.copy(keyIn=art))
                                }
                                if(image!=null) TextButton(enabled=canChange,onClick={
                                    update(if(end)shot.copy(keyOut=null,transport=null)
                                        else shot.copy(keyIn=null,keyOut=null,drawings=emptyList(),transport=null))
                                }){Text(if(end)"Remove closing drawing" else "Remove all shot drawings")}
                            }
                        }
                        if(permit==null){
                            AnimationTransportEditor(shot,canChange,::update)
                            AnimationDrawingEditor(shot,project,canChange,::update)
                        }
                    }
                }
                if(permit==null)key(shot.id,original){
                    AnimationWritingEditor(take,selected,canChange,::update)
                    AnimationStageEditor(take,selected,canChange,::update)
                }
                if(lens&&(!drawingRoute||shot.keyIn==null))key(shot.id,original){AnimationCameraEditor(shot,canChange,permit==null,::update)}
                HorizontalDivider()
                if(permit==null){
                Text("Continuity",style=MaterialTheme.typography.titleMedium)
                Text("Choose a shared appearance reference, or let the opening frame anchor later cuts. During each shot the last two frames guide motion. Camera edits keep the original learned frames.")
                Text("Shared appearance · "+(take.reference?.label()?:"Opening frame"))
                AnimationArtPicker(global,project.takeIf{it.isNotBlank()}){take=take.copy(reference=it)}
                if(take.reference!=null)TextButton(enabled=global,onClick={take=take.copy(reference=null)}){Text("Use opening frame")}
                Text("Appearance recall  ${(take.recall*100).toInt()}%",style=MaterialTheme.typography.labelLarge)
                Slider(take.recall.toFloat(),{take=take.copy(recall=it.toDouble())},enabled=global)
                if(knowledgePending)Text("Checking optional Knowledge…")
                else if(knowledgeUnavailable){
                    Text("Couldn’t open optional Knowledge. A sequence without selected Knowledge can still render.")
                    TextButton(enabled=idle,onClick={shelf++}){Text("Reload Knowledge")}
                }
                if(knowledge.isNotEmpty())Text("Optional Knowledge · custom combination, not independently qualified")
                val studies=remember(knowledge){knowledge.filter{it.getString("profile")=="K06"}.mapTo(hashSetOf()){it.getString("sha256")}}
                val chosenStudies=remember(take.knowledge,knowledge){
                    knowledge.filter{it.getString("sha256") in studies&&it.getString("sha256") in take.knowledge}
                }
                val activeStudies=chosenStudies.size
                if(studies.size>1)Text("Several Motion studies can share a clock. Choose matching frame rates, lengths and loop policies. Movement on overlapping regions must agree.")
                if(activeStudies>1){
                    val warning=remember(chosenStudies){E04MotionChoice.advice(chosenStudies)}
                    Text(warning,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.primary)
                }
                if(activeStudies>0){
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Checkbox(take.shotMotion,{take=take.copy(shotMotion=it)},enabled=global&&activeStudies==1)
                        Text("Use Motion across the full shot")
                    }
                    Text(if(take.shotMotion)"Finite action follows the shot. Exact observed cycles keep their source clock. Drawing keys remain pinned."
                        else "Original timing mode: apply the study to each learned window separately.")
                }
                for(item in knowledge){
                    val sha=item.getString("sha256")
                    Row(verticalAlignment=Alignment.CenterVertically){
                        Checkbox(sha in take.knowledge,{on->
                            val next=if(on)take.knowledge+sha else take.knowledge-sha
                            take=take.copy(knowledge=next,shotMotion=when{
                                sha !in studies->take.shotMotion
                                on->true
                                else->take.shotMotion&&next.any{it in studies}
                            })
                        },enabled=global)
                        Column{
                            Text(NexusVisualKnowledge.label(item))
                            if(sha in studies)Text(remember(item){E04MotionChoice.read(item).label()},
                                style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
                if(!knowledgePending&&take.knowledge.any{sha->knowledge.none{it.getString("sha256")==sha}}){
                    Text("A pinned Knowledge revision is unavailable. Restore it or explicitly clear the selection.")
                    TextButton(enabled=global,onClick={take=take.copy(knowledge=emptyList(),shotMotion=false)}){Text("Clear Knowledge")}
                }
                key(original){AnimationSoundEditor(take,selected,global){take=it}}
                }
                if(take.cues.isEmpty())Text("Output: silent APNG at the learned grid.")
                else Text("Output: silent APNG and a timed QuickTime movie with lossless PNG pictures and stereo 16-bit PCM. The mix is anchored to the picture clock. Engine support needs checking.")
                Text("Camera and timing checks do not qualify staging, identity, contact, artistic coherence, cue accuracy or lip sync. This draft is not training evidence.")
                val prior=original
                val saved=ready
                val edit=if(prior!=null&&(takeDigest!=prior||
                    repair!=initialRepair||!saved&&take.reviseOnly!=target)){
                    take.copy(parent=if(!saved&&target!=null)take.parent else prior,reviseOnly=target,brief=null,
                        repair=if(target==null)null else repair)
                }else take
                val bracket=remember(edit,pin,drawingRoute){drawingRoute&&NexusDirectorReview.bracket(pin,edit)}
                val gate=remember(edit,pin,bracket){if(bracket)null else NexusDirectorReview.gate(pin,edit)}
                val plan=remember(edit){if(edit===take)takeDigest else NexusCorpusProtocol.digest(edit.json())}
                val retained=ready&&original==plan
                var consent by remember(gate){mutableStateOf<String?>(null)}
                if(!retained&&permit!=null&&gate!=null)Text(if(drawingRoute&&shot.keyIn!=null&&shot.keyOut==null)
                    "Select the closing drawing, or remove the opening drawing to return to moving cameras."
                    else "For this custom take use the general Director.")
                if(!retained&&permit==null&&gate!=null)Row(verticalAlignment=Alignment.CenterVertically){
                    Checkbox(consent==gate,{consent=if(it)gate else null},enabled=idle)
                    Text("Use Animation ${pin.revision.take(10)} for this unqualified draft only. Writing sections, drawing guidance, camera keys, tracking, staged layers, 3D surfaces, references, Knowledge, cue responses, protected edits and audio aren't covered by basic camera review.")
                }
                val issue=remember(edit,permit,bracket){
                    val missing=edit.shots.indexOfFirst{it.instruction.isBlank()||it.frames<1}
                    val still=edit.shots.indexOfFirst{it.from==it.to}
                    when{
                        edit.name.isBlank()->"Enter a sequence name."
                        missing>=0->"Add a direction and a positive frame count to shot "+(missing+1)+"."
                        edit.fps !in 1..65535->"Enter a frame rate from 1 to 65535."
                        permit!=null&&!bracket&&still>=0->"Open Camera path on shot "+(still+1)+" and change the ending position for this reviewed route."
                        permit!=null&&!bracket&&(edit.seed!="0"||edit.shots.any{'/' in it.instruction})->
                            "Use a reviewed sequence at seed 0 without slashes in the directions, or open the general Director."
                        else->try{edit.check();null}
                            catch(_:ArithmeticException){"This timeline is too long. Reduce its frame count."}
                            catch(e:Exception){e.message?:"Check the timeline and references."}
                    }
                }
                val complete=issue==null
                val mayDraft=permit==null&&edit.reviseOnly==null&&target==null&&(!ready||plan!=original)
                var retainedPrefix by remember(plan,selected,version){mutableStateOf<NexusAnimationDraft.Saved?>(null)}
                var previewLength by remember(shot.id,shot.frames,take.fps){
                    mutableStateOf(minOf(shot.frames,take.fps).coerceAtLeast(1).toString())
                }
                LaunchedEffect(plan,selected,original,version,mayDraft){
                    if(mayDraft&&original==plan)try{
                        retainedPrefix=withContext(Dispatchers.IO){
                            NexusAnimationDraft.latest(store.base(account,pin),plan,shot,edit.fps){ensureActive()}
                        }
                    }catch(e:CancellationException){throw e}
                    catch(_:Exception){status="This cut has a damaged picture draft. The source was preserved. Save an edited revision before rendering."}
                }
                if(!retained&&issue!=null)Text(issue,color=MaterialTheme.colorScheme.onSurfaceVariant)
                if(!retained)TextButton(enabled=idle&&complete,onClick={
                    busy=true
                    scope.launch{
                        try{
                            val (key,retained)=withContext(Dispatchers.IO){
                                val base=store.base(account,pin)
                                val key=store.save(base,edit)
                                key to store.published(base,key)
                            }
                            original=key;ready=retained;take=edit
                            restorePlan=key;restoreShot=shot.id
                            status=if(retained)"This exact take is already retained." else "Saved the editable plan. No generation or learning started."
                        }catch(e:CancellationException){throw e}
                        catch(e:Exception){status=e.message?:"The draft could not be retained"}
                        finally{busy=false;after=null;version++}
                    }
                }){Text("Save draft without generating")}
                fun render(preview:NexusAnimationDraft.Selection?){
                    if(job!=null||!idle)return
                    val signal=CancellationSignal()
                    val decision=consent
                    job=signal;status="Opening the acquired Animation edition"
                    scope.launch{
                        try{
                            var gaps=""
                            val key=withContext(Dispatchers.IO){
                                NexusAnimationSequence.run(account,pin,edit,signal,decision,permit,preview,
                                    onSaved={stored->scope.launch{
                                        if(job===signal){restorePlan=stored;restoreShot=shot.id}
                                    }}){step->
                                    if(step.contains("outside the scene"))gaps=" $step"
                                    scope.launch{if(job===signal)status=step}
                                }
                            }
                            take=edit;target=null;ready=preview==null;original=key
                            restorePlan=key;restoreShot=shot.id
                            status=if(preview!=null)"Picture draft retained privately. No audio, final result or delivery was made."
                                else if(edit.cues.isEmpty())"Sequence retained. Frame bytes and timing checked.$gaps"
                                else "Timed movie retained. Picture and PCM bytes checked. Review the intended synchronization.$gaps"
                        }catch(e:CancellationException){throw e}
                        catch(e:Exception){status=if(signal.isCanceled)"Stopped. Reopen the plan to reuse completed windows." else e.message?:"Incomplete Animation take"}
                        catch(_:OutOfMemoryError){status="Not enough free memory. Close other apps and resume the saved plan."}
                        catch(_:LinkageError){status="This Animation workspace requires the matching native runtime."}
                        finally{job=null;after=null;version++}
                    }
                }
                if(mayDraft){
                    val previous=retainedPrefix
                    HorizontalDivider()
                    Text("Picture draft · shot "+(selected+1),style=MaterialTheme.typography.titleMedium)
                    Text("Render just the start of this shot at the learned grid, without sound. A later shot can also need the opening appearance. Finishing this exact plan must match all retained draft frames.")
                    if(previous!=null)key(previous.receipt){
                        Text("Retained "+previous.codec.count+" of "+shot.frames+" frames")
                        AnimationPlayback(pin,plan,selected,idle,previous)
                    }
                    if((previous?.codec?.count?:0)<shot.frames){
                        val length=previewLength.toIntOrNull()
                        OutlinedTextField(previewLength,{previewLength=it},Modifier.fillMaxWidth(),enabled=idle,singleLine=true,
                            label={Text("Frames from opening · up to "+shot.frames)})
                        val minimum=(previous?.codec?.count?:0)+1
                        OutlinedButton(enabled=idle&&complete&&gate==consent&&length!=null&&length in minimum..shot.frames,
                            onClick={render(NexusAnimationDraft.Selection(selected,checkNotNull(length)))}){
                            Text(if(previous==null)"Render picture draft" else "Extend draft · at least "+minimum+" frames")
                        }
                    }
                }
                if(status.isNotBlank())Text(status,color=MaterialTheme.colorScheme.primary)
                if(idle&&restorePlan.isNotBlank()&&restorePlan!=original&&restorePlan==plan)
                    OutlinedButton(onClick={open(restorePlan)}){Text("Reopen saved progress")}
                if(job!=null)TextButton(onClick={job?.cancel()}){Text("Stop and keep progress")}
                else if(retained&&target!=null)Text("Change the selected shot before saving a protected revision.")
                else if(retained)Button(enabled=idle,onClick={scope.launch{scroll.animateScrollTo(0)}}){
                    Text("Play or export this take")
                }
                else Button(enabled=idle&&gate==consent&&complete,onClick={render(null)}){
                    Text(if(retainedPrefix!=null)"Finish full sequence against draft" else "Generate or resume")
                }
                TextButton(enabled=idle,onClick={startActivity(NexusExecutableResultsActivity.intent(this@NexusAnimationSequenceActivity,"E04",project))}){Text("Results and export")}
            }
        }
    }
}
