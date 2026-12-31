package com.asterion.nexus

import android.content.Intent
import android.os.Bundle
import android.os.CancellationSignal
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.asterion.nexus.NexusAnimationTakes.State as TakeState
import kotlinx.coroutines.*

/** In-process editor state only. It can contain an incomplete shot. It
 * cannot confer approval, restore a render, or replace a missing plan. */
internal class NexusDirectorEditMemory:ViewModel(){
    data class Edit(val take:E04Take,val base:String?,val retained:Boolean,val selected:Int,
                    val target:String?,val repair:E04Repair?,val lens:Boolean,val nameEdited:Boolean=false){
        fun applies(open:E04Take,original:String?,ready:Boolean):Boolean{
            if(base!=original||retained!=ready||take.project!=open.project||selected !in take.shots.indices)return false
            if(base==null)return !ready&&take.parent==null&&take.brief==null&&target==null&&repair==null
            return (ready||target==open.reviseOnly)&&open.sequence==take.sequence&&NexusCorpusProtocol.digest(open.json())==base&&
                (target==null||take.shots.any{it.id==target})
        }
    }
    var pending:Edit?=null
}

/** An optional display title, never a project grant, production route, or
 * substitute for an authored shot. Bind the exact existing local record. */
internal object NexusDirectorTaskTitle {
    data class Source(val project:String,val name:String)

    fun find(project:String,records:List<Pair<String,String>>):Source? =
        if(project.isBlank())null
        else records.singleOrNull{(id,_)->id==project}
            ?.takeIf{(_,name)->name.isNotBlank()}?.let{(id,name)->Source(id,name)}

    fun forDraft(take:E04Take,source:Source?,ordinary:Boolean,original:String?,nameEdited:Boolean):Source? =
        source?.takeIf{ordinary&&original==null&&!nameEdited&&take.name.isEmpty()&&
            take.parent==null&&take.brief==null&&take.reviseOnly==null&&
            take.project.isNotBlank()&&it.project==take.project&&it.name.isNotBlank()}
}

/** An editing mode of the opener's exact E04 edition. No new runtime or
 * producer selection. Entering this screen never authorizes learning. */
class NexusAnimationSequenceActivity:ComponentActivity(){
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        val pin=runCatching{NexusPrivateReviewSource.parse(this,requireNotNull(intent.data))}
            .getOrNull()?.takeIf{it.kind=="integrated"&&it.profile=="E04"}?:run{finish();return}
        val project=intent.getStringExtra("project").orEmpty()
        val entry=NexusAnimationEntry.from(intent.getBooleanExtra(NexusFirstUse.SIMPLE_TASK,false),
            intent.getStringExtra(NexusMeasuredProduction.EXTRA)!=null)
        setContent{NexusSkin{
            when(entry){
                NexusAnimationEntry.SIGNED_TASK->SignedTask(pin,project)
                NexusAnimationEntry.ADVANCED,NexusAnimationEntry.REVIEWED->Director(pin,project)
            }
        }}
    }

    private fun openSignedResult(target:NexusDirectorResultOpen.Target){
        startActivity(target.intent(this))
    }

    /** This surface can run the exact previously approved plan; it cannot
     * author a shot or promote a reference or a brief into an approval. */
    @Composable private fun SignedTask(pin:NexusPrivateReviewSource.Binding,project:String){
        val scope=rememberCoroutineScope()
        val lifecycle=LocalLifecycleOwner.current.lifecycle
        var opening by remember(pin,project){mutableStateOf(false)}
        var problem by remember(pin,project){mutableStateOf("")}
        var retainedPlans by rememberSaveable(pin.sha,project){mutableStateOf(false)}
        val fileState=rememberSaveableStateHolder()
        Surface{Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),
            verticalArrangement=Arrangement.spacedBy(12.dp)){
            TextButton(onClick={finish()}){Text("‹  Animation")}
            Text("Animation from signed Knowledge",style=MaterialTheme.typography.headlineSmall)
            TextButton(onClick={retainedPlans=!retainedPlans}){
                Text(if(retainedPlans)"Choose a Knowledge file instead" else "Previously approved plans")
            }
            if(retainedPlans)NexusSignedAnimationTask(pin,project,::openSignedResult)
            else fileState.SaveableStateProvider("signed-knowledge"){
                NexusSignedE04FileView(pin,project,::openSignedResult)
            }
            TextButton(onClick={
                startActivity(NexusExecutableResultsActivity.intent(this@NexusAnimationSequenceActivity,"E04",project))
            }){Text("Saved animations")}
            OutlinedButton(enabled=!opening,onClick={
                if(opening||!lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))return@OutlinedButton
                opening=true;problem=""
                scope.launch{
                    try{
                        withContext(Dispatchers.IO){
                            val retained=NexusIntegratedExecutables.retained(applicationContext,pin)
                            require(!retained.candidate)
                            NexusMeasuredProduction.current(applicationContext,pin,null)
                        }
                        if(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)){
                            // A new explicit manual entry, not a bypass by
                            // copying ordinary intent, plan or review extras.
                            startActivity(Intent(this@NexusAnimationSequenceActivity,NexusAnimationSequenceActivity::class.java)
                                .setData(NexusPrivateReviewSource.uri(this@NexusAnimationSequenceActivity,pin))
                                .putExtra("project",project))
                        }
                    }catch(cancel:CancellationException){throw cancel}
                    catch(_:Exception){problem="This exact general Animation edition could not be reopened."}
                    catch(_:LinkageError){problem="The Advanced Director needs the matching native runtime."}
                    finally{opening=false}
                }
            }){Text(if(opening)"Checking the saved edition…" else "Open Advanced Director")}
            Text("The Advanced Director is for manually authored cuts.",style=MaterialTheme.typography.bodySmall)
            if(problem.isNotBlank())Text(problem,color=MaterialTheme.colorScheme.error)
        }}
    }

    @Composable private fun Director(pin:NexusPrivateReviewSource.Binding,project:String){
        val scope=rememberCoroutineScope()
        val account=applicationContext
        val store=NexusAnimationTakes
        val permit=intent.getStringExtra(NexusMeasuredProduction.EXTRA)
        val simpleTask=permit==null&&intent.getBooleanExtra(NexusFirstUse.SIMPLE_TASK,false)
        var details by rememberSaveable { mutableStateOf(false) }
        val showDetails=!simpleTask||details
        fun readTitle()=NexusDirectorTaskTitle.find(project,NexusControlAnimation.projects(account))
        val savedProjectTitle by produceState<NexusDirectorTaskTitle.Source?>(null,simpleTask,project){
            if(simpleTask&&project.isNotBlank())try{value=withContext(Dispatchers.IO){readTitle()}}
            catch(cancel:CancellationException){throw cancel}
            catch(_:Exception){value=null}
        }
        fun checkTitle(chosen:NexusDirectorTaskTitle.Source?,signal:CancellationSignal?=null){
            if(chosen==null)return
            signal?.throwIfCanceled()
            val current=try{readTitle()}catch(cancel:CancellationException){throw cancel}
                catch(_:Exception){error("Couldn’t recheck the project name. Enter a sequence name or reopen Animation.")}
            require(current==chosen){"The saved project name changed. Enter a sequence name or reopen Animation."}
            signal?.throwIfCanceled()
        }
        val memory=remember(pin,project,permit){
            ViewModelProvider(this@NexusAnimationSequenceActivity)["director:"+pin.sha+":"+project+":"+permit,
                NexusDirectorEditMemory::class.java]
        }
        val scroll=rememberScrollState()
        // Only restore an immutable private locator. The timeline, retained
        // pictures, approvals and in-progress jobs never enter saved state.
        var restorePlan by rememberSaveable(pin.sha,project){mutableStateOf(intent.getStringExtra("plan").orEmpty())}
        var restoreShot by rememberSaveable(pin.sha,project){mutableStateOf(intent.getStringExtra("reviewShot").orEmpty())}
        fun fresh()=if(permit==null)E04Take(project)else E04Take(project,seed="0")
        var take by remember{mutableStateOf(fresh())}
        var original by remember{mutableStateOf<String?>(null)}
        var nameEdited by remember{mutableStateOf(false)}
        val projectTitle=NexusDirectorTaskTitle.forDraft(take,savedProjectTitle,simpleTask,original,nameEdited)
        var selected by remember{mutableIntStateOf(0)}
        var after by remember{mutableStateOf<NexusAnimationTakes.Cursor?>(null)}
        var more by remember{mutableStateOf(false)}
        var damaged by remember{mutableIntStateOf(0)}
        var savedState by remember{mutableStateOf(TakeState.PLAN)}
        var openedSelection by remember(pin,project){mutableStateOf<NexusDirectorResultOpen.Selection?>(null)}
        val ready by remember{derivedStateOf{savedState.locked}}
        var launched by remember{mutableStateOf(false)}
        var history by remember{mutableStateOf(emptyList<NexusAnimationTakes.Saved>())}
        var scanning by remember{mutableStateOf(true)}
        var historyError by remember{mutableStateOf(false)}
        var job by remember{mutableStateOf<CancellationSignal?>(null)}
        var status by remember{mutableStateOf("")}
        var version by remember{mutableIntStateOf(0)}
        var target by remember{mutableStateOf<String?>(null)}
        var lens by remember{mutableStateOf(false)}
        var busy by remember{mutableStateOf(true)}
        var drawingRoute by remember(permit,pin){mutableStateOf(false)}
        val idle=job==null&&!busy
        val initialRepair=if(!ready&&target!=null)take.repair else null
        var repair by remember{mutableStateOf<E04Repair?>(null)}
        val shot=take.shots[selected]
        val takeDigest=remember(take){NexusCorpusProtocol.digest(take.json())}
        val canChange=idle&&(target==null||target==shot.id)
        val global=idle&&target==null
        fun update(next:E04Shot){take=take.copy(shots=take.shots.map{if(it.id==next.id)next else it})}
        suspend fun load(key:String,focus:String?=null){
            val (saved,state,selection)=withContext(Dispatchers.IO){
                val base=store.base(account,pin)
                val plan=store.read(base,key)
                require(plan.project==project){"This plan belongs to another project."}
                val exact=NexusDirectorResultOpen.restore(account,intent,pin,project,key)
                Triple(plan,store.state(account,pin,base,key),exact)
            }
            openedSelection=selection
            val lock=if(state.locked)null else saved.reviseOnly
            // A diagnostic may suggest a cut, never release a protected edit.
            val index=saved.shots.indexOfFirst{it.id==(lock?:focus)}.coerceAtLeast(0)
            take=saved;selected=index;target=lock;original=key;savedState=state;nameEdited=false
            repair=if(lock==null)null else saved.repair
            restorePlan=key;restoreShot=saved.shots[index].id
            status=if(state==TakeState.UNAVAILABLE)"Opened the plan only. The original result is unavailable."
                else if(state==TakeState.RETAINED)"Opened a retained sequence. Edits keep the original."
                else if(state==TakeState.FINISHING)"Publication was interrupted. Resume to verify the existing pictures before retaining them."
                else "Opened an unfinished plan. Resume to reuse its completed windows."
        }
        SideEffect{
            if(launched&&!busy&&job==null){
                memory.pending=if(restorePlan!=original.orEmpty())null
                    else NexusDirectorEditMemory.Edit(take,original,ready,selected,target,repair,lens,nameEdited)
            }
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
        LaunchedEffect(pin,permit){
            busy=true
            try{
                if(permit!=null)drawingRoute=withContext(Dispatchers.IO){
                    NexusMeasuredProduction.current(account,pin,permit)?.drawnInterval==true
                }
                if(!launched){
                    launched=true
                    val pending=memory.pending
                    val expected=restorePlan
                    if(restorePlan.isNotBlank())try{load(restorePlan,restoreShot)}
                    catch(e:CancellationException){throw e}
                    catch(e:Exception){
                        status=e.message?:"The previous revision could not be opened. Choose a saved plan."
                        restorePlan="";restoreShot=""
                    }
                    if(pending!=null&&expected==restorePlan&&pending.applies(take,original,ready)&&
                        (savedState!=TakeState.UNAVAILABLE||pending.target==null)){
                        val edited=pending.take!=take||pending.repair!=repair
                        take=pending.take;selected=pending.selected;target=pending.target
                        repair=pending.repair;lens=pending.lens;nameEdited=pending.nameEdited
                        if(edited)
                            status="Restored your edits on this screen. Save a draft to keep them after closing."
                    }
                }
            }catch(e:CancellationException){throw e}
            catch(e:Exception){status=e.message?:"Saved animations unavailable"}
            catch(_:LinkageError){status="This reviewed route needs the matching native runtime."}
            finally{busy=false}
        }
        // A large project shelf is not a prerequisite for creating a
        // first cut or reopening an exact locator from Results.
        LaunchedEffect(version,after){
            scanning=true;historyError=false
            try{
                val cursor=after
                val page=withContext(Dispatchers.IO){store.history(store.base(account,pin),project,cursor){ensureActive()}}
                history=page.rows;more=page.more;damaged=page.damaged
            }catch(e:CancellationException){throw e}
            catch(_:Exception){historyError=true}
            catch(_:OutOfMemoryError){historyError=true}
            finally{scanning=false}
        }
        Surface(Modifier.fillMaxSize()){
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(scroll).padding(18.dp),
                verticalArrangement=Arrangement.spacedBy(12.dp)){
                Row(verticalAlignment=Alignment.CenterVertically){
                    TextButton(onClick={finish()}){Text("‹  Animation")}
                    Spacer(Modifier.weight(1f))
                    TextButton(enabled=idle,onClick={
                        selected=0;take=fresh();original=null;savedState=TakeState.PLAN;target=null;repair=null;lens=false
                        nameEdited=false;status=""
                        restorePlan="";restoreShot=""
                    }){Text("New sequence")}
                }
                Text(if(simpleTask)"Create an animation" else "Direct a sequence",style=MaterialTheme.typography.headlineSmall)
                if(permit==null)NexusAssetBriefPanel(this@NexusAnimationSequenceActivity,pin,idle,
                    useDirection=if(canChange&&shot.instruction.isBlank()){
                        {direction:String->update(shot.copy(instruction=direction))}
                    }else null,
                    usePrevious={prior->open(prior.output.detail.getString("plan"))})
                if(permit!=null)Text(if(drawingRoute)
                    "Reviewed route · silent at seed 0. Move the camera in each shot, or use two drawings in a single shot with a fixed neutral camera. Only the reviewed Knowledge and 25% recall are used."
                    else "Reviewed route · silent cuts at seed 0. Move the camera in each shot. Only the opening frame, 25% recall and pinned Knowledge are used. Open the general Director for keys, staging, protected edits or sound.")
                Text("Animation · ${pin.revision.take(10)}   /   "+if(project.isBlank())"Independent" else "Selected project",
                    color=MaterialTheme.colorScheme.onSurfaceVariant)
                if(scanning)LinearProgressIndicator(Modifier.fillMaxWidth())
                if(historyError)TextButton(enabled=idle&&!scanning,onClick={after=null;version++}){
                    Text("Saved revisions unavailable · retry")
                }
                if(history.isNotEmpty()){
                    Text("Resume or revise",style=MaterialTheme.typography.titleSmall)
                    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        for(saved in history)FilterChip(selected=saved.key==original,enabled=idle,onClick={open(saved.key)},
                            label={Text(saved.name.take(36)+" · "+saved.key.take(7)+when{
                                saved.key==original&&savedState==TakeState.UNAVAILABLE->" · plan only"
                                saved.ready->" · published"
                                else->" · unfinished"
                            })})
                    }
                }
                if(after!=null||more)Row{
                    TextButton(enabled=idle&&!scanning&&after!=null,onClick={after=null}){Text("Latest revisions")}
                    if(more)TextButton(enabled=idle&&!scanning&&!historyError,onClick={after=history.last().cursor}){Text("Older revisions")}
                }
                if(damaged>0)Text("Some saved revisions need recovery. The original files were not removed.",color=MaterialTheme.colorScheme.error)
                take.brief?.let{
                    Text("Control brief "+it.take(12)+" · Opening it grants no read access. Local edits become a private alternative; only the exact signed plan can be returned.")
                }
                if(savedState==TakeState.UNAVAILABLE&&original==takeDigest){
                    Text("The saved pictures or their receipt could not be opened. You can retry, or make a new private revision. The original plan and files will stay untouched.",
                        color=MaterialTheme.colorScheme.error)
                    TextButton(enabled=idle,onClick={open(checkNotNull(original))}){Text("Retry original")}
                    OutlinedButton(enabled=global,onClick={
                        take=take.copy(parent=checkNotNull(original),reviseOnly=null,repair=null,brief=null,signedTask=null)
                        status="Private revision. Save the draft or generate it when ready."
                    }){Text("Edit a new revision")}
                }
                if(savedState==TakeState.RETAINED&&original==takeDigest){
                    key(pin.sha,takeDigest){
                        AnimationPlayback(pin,takeDigest,selected,idle,soundExpected=take.cues.isNotEmpty(),
                            expectedSelection=openedSelection.takeIf{intent.getStringExtra("plan")==takeDigest})
                        AnimationExport(pin,checkNotNull(original),take.cues.isNotEmpty(),idle,
                            openedSelection.takeIf{intent.getStringExtra("plan")==takeDigest})
                        if(permit==null&&take.brief==null&&shot.frames>=3)key(pin,original,shot.id){
                            AnimationLoopEditor(pin,checkNotNull(original),shot,selected,take.fps,idle)
                        }
                        shot.surface?.skin?.let{rig->
                            if(shot.frames>1)AnimationRigExport(pin,checkNotNull(original),shot.id,idle,rig.shapes.isNotEmpty())
                        }
                    }
                    if(target==null&&permit==null){
                        OutlinedButton(enabled=idle,onClick={repair=null;target=shot.id}){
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
                    TextButton(enabled=idle,onClick={target=null;repair=null}){Text("Allow unrestricted edits")}
                }
                OutlinedTextField(projectTitle?.name?:take.name,{nameEdited=true;take=take.copy(name=it)},
                    Modifier.fillMaxWidth(),enabled=global,singleLine=true,label={Text("Sequence name")})
                if(projectTitle!=null)Text("Using this project's saved name for the new sequence. You can change it.",
                    style=MaterialTheme.typography.bodySmall)
                Text("Shot list",style=MaterialTheme.typography.titleMedium)
                val shotStrip=rememberLazyListState()
                LaunchedEffect(selected,shot.id){
                    if(shotStrip.layoutInfo.visibleItemsInfo.none{it.index==selected})shotStrip.scrollToItem(selected)
                }
                LazyRow(state=shotStrip,horizontalArrangement=Arrangement.spacedBy(6.dp)){
                    itemsIndexed(take.shots,key={_,row->row.id}){i,row->
                        FilterChip(selected==i,{selected=i;if(original==takeDigest)restoreShot=row.id},
                            label={Text(if(showDetails)"${i+1}    ${row.frames} fr" else "Shot ${i+1}")},enabled=idle)
                    }
                    item{
                        TextButton(enabled=global&&(!drawingRoute||shot.keyIn==null),onClick={take=take.withEditedShotOrder(take.shots+E04Shot());selected=take.shots.lastIndex}){Text("+ Cut")}
                    }
                }
                OutlinedTextField(shot.instruction,{update(shot.copy(instruction=it))},Modifier.fillMaxWidth(),enabled=canChange,
                    minLines=2,label={Text("Shot ${selected+1} · subject and movement")})
                val frames=take.shots.sumOf{it.frames.toLong()}
                if(simpleTask)TextButton(onClick={details=!details},enabled=idle){
                    Text(if(details)"Hide animation options" else "Animation options")
                }
                if(showDetails)Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    OutlinedTextField(shot.frames.takeIf{it>0}?.toString().orEmpty(),{update(shot.copy(frames=it.toIntOrNull()?.coerceAtLeast(0)?:0))},
                        Modifier.weight(1f),enabled=global,singleLine=true,label={Text("Frames")})
                    OutlinedTextField(take.fps.takeIf{it>0}?.toString().orEmpty(),{take=take.copy(fps=it.toIntOrNull()?.coerceAtLeast(0)?:0)},
                        Modifier.weight(1f),enabled=global,singleLine=true,label={Text("FPS · all shots")})
                }
                if(take.fps>0)Text((if(showDetails)"$frames frames  ·  " else "")+
                    String.format("%.2f seconds",frames.toDouble()/take.fps))
                Row(Modifier.horizontalScroll(rememberScrollState())){
                    fun move(to:Int){val items=take.shots.toMutableList();items.add(to,items.removeAt(selected));take=take.withEditedShotOrder(items);selected=to}
                    TextButton(enabled=global&&selected>0,onClick={move(selected-1)}){Text("Earlier")}
                    TextButton(enabled=global&&selected<take.shots.lastIndex,onClick={move(selected+1)}){Text("Later")}
                    TextButton(enabled=global&&take.shots.size>1,onClick={
                        val next=take.shots.filterNot{it.id==shot.id};selected=minOf(selected,next.lastIndex);take=take.withEditedShotOrder(next)
                    }){Text("Remove shot")}
                    if(showDetails)TextButton(enabled=canChange&&(!drawingRoute||shot.keyIn==null),onClick={lens=!lens}){
                        Text(if(lens)"Hide camera" else "Camera path")
                    }
                }
                if(showDetails&&(permit==null||drawingRoute&&take.shots.size==1))key(shot.id,original){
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
                if(showDetails&&permit==null)key(shot.id,original){
                    AnimationWritingEditor(take,selected,canChange,::update)
                    AnimationStageEditor(take,selected,canChange,::update)
                }
                if(showDetails&&lens&&(!drawingRoute||shot.keyIn==null))key(shot.id,original){AnimationCameraEditor(shot,canChange,permit==null,::update)}
                HorizontalDivider()
                if(showDetails&&permit==null){
                    key(take.sequence,original){
                        AnimationContinuityEditor(take,global){take=it}
                        AnimationSoundEditor(take,selected,global){take=it}
                    }
                }
                if(showDetails) {
                    if(take.cues.isEmpty())Text("Output: silent APNG at the learned grid.")
                    else Text("Output: silent APNG and a timed QuickTime movie with lossless PNG pictures and stereo 16-bit PCM. The mix is anchored to the picture clock. Engine support needs checking.")
                    Text("Camera and timing checks do not qualify staging, identity, contact, artistic coherence, cue accuracy or lip sync. This draft is not training evidence.")
                } else Text(if(take.cues.isEmpty())"This animation is silent." else "This animation includes sound.")
                val prior=original
                val saved=ready
                val edit=if(prior!=null&&(takeDigest!=prior||
                    repair!=initialRepair||!saved&&take.reviseOnly!=target)){
                    take.copy(parent=if(!saved&&target!=null)take.parent else prior,reviseOnly=target,brief=null,signedTask=null,
                        repair=if(target==null)null else repair)
                }else if(projectTitle!=null)take.copy(name=projectTitle.name) else take
                val bracket=remember(edit,pin,drawingRoute){drawingRoute&&NexusDirectorReview.bracket(pin,edit)}
                val gate=remember(edit,pin,bracket){if(bracket)null else NexusDirectorReview.gate(pin,edit)}
                val plan=remember(edit){if(edit===take)takeDigest else NexusCorpusProtocol.digest(edit.json())}
                val retained=ready&&original==plan
                var consent by remember(gate){mutableStateOf<String?>(null)}
                if(!retained&&permit!=null&&gate!=null)Text(if(drawingRoute&&shot.keyIn!=null&&shot.keyOut==null)
                    "Select the closing drawing, or remove the opening drawing to return to moving cameras."
                    else "For this custom take use the general Director.")
                if(!retained&&edit.signedTask!=null)Text("Choose the exact signed Knowledge file in ordinary Animation to resume this task.")
                if(!retained&&edit.signedTask==null&&permit==null&&gate!=null)Row(verticalAlignment=Alignment.CenterVertically){
                    Checkbox(consent==gate,{consent=if(it)gate else null},enabled=idle)
                    Text(if(simpleTask&&!showDetails)"Use this exact draft. Its quality has not been independently reviewed."
                    else "Use Animation ${pin.revision.take(10)} for this unqualified draft only. Writing sections, drawing guidance, camera keys, tracking, staged layers, 3D surfaces, references, Knowledge, cue responses, protected edits and audio aren't covered by basic camera review.")
                }
                val issue=remember(edit,permit,bracket){
                    val missing=edit.shots.indexOfFirst{it.instruction.isBlank()||it.frames<1}
                    val still=edit.shots.indexOfFirst{it.from==it.to}
                    when{
                        edit.name.isBlank()->"Enter a sequence name."
                        missing>=0->if(simpleTask&&edit.shots[missing].frames>0)"Describe shot "+(missing+1)+"."
                            else "Add a direction and a positive frame count to shot "+(missing+1)+"."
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
                val interrupted=savedState==TakeState.FINISHING&&plan==original&&!retained
                val mayDraft=permit==null&&edit.signedTask==null&&edit.reviseOnly==null&&target==null&&!retained&&!interrupted
                var retainedPrefix by remember(plan,selected,version){mutableStateOf<NexusAnimationDraft.Saved?>(null)}
                var previewLength by remember(shot.id,shot.frames,take.fps,retainedPrefix?.receipt){
                    val next=(retainedPrefix?.codec?.count?:0).toLong()+take.fps
                    mutableStateOf(minOf(shot.frames.toLong(),next).coerceAtLeast(1L).toString())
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
                            val (key,state)=withContext(Dispatchers.IO){
                                checkTitle(projectTitle)
                                val base=store.base(account,pin)
                                val key=store.save(base,edit)
                                key to store.state(account,pin,base,key)
                            }
                            original=key;savedState=state;take=edit
                            if(state.locked)target=null
                            repair=if(state.locked)null else edit.repair
                            restorePlan=key;restoreShot=shot.id
                            status=when(state){
                                TakeState.RETAINED->"This exact take is already retained."
                                TakeState.UNAVAILABLE->"The exact plan is saved but the original result is unavailable."
                                TakeState.FINISHING->"The plan has a finished picture. Resume to verify it."
                                TakeState.PLAN->"Saved the editable plan. No generation or learning started."
                            }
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
                                checkTitle(projectTitle,signal)
                                NexusAnimationSequence.run(account,pin,edit,signal,decision,permit,preview,
                                    onSaved={stored->scope.launch{
                                        if(job===signal){restorePlan=stored;restoreShot=shot.id}
                                    }}){step->
                                    if(step.contains("outside the scene"))gaps=" $step"
                                    scope.launch{if(job===signal)status=step}
                                }
                            }
                            take=edit;target=null;repair=null;original=key
                            savedState=if(preview==null)TakeState.RETAINED else TakeState.PLAN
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
                if(mayDraft&&showDetails){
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
                    Text(if(savedState==TakeState.UNAVAILABLE)"Review recovery options" else "Play or export this take")
                }
                else Button(enabled=idle&&edit.signedTask==null&&gate==consent&&complete,onClick={render(null)}){
                    Text(if(interrupted)"Verify and finish publication" else if(retainedPrefix!=null)
                        "Finish full sequence against draft" else if(simpleTask)"Create animation" else "Generate or resume")
                }
                TextButton(enabled=idle,onClick={startActivity(NexusExecutableResultsActivity.intent(this@NexusAnimationSequenceActivity,"E04",project))}){Text("Results and export")}
            }
        }
    }
}
