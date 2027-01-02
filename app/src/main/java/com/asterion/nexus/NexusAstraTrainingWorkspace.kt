package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import android.os.CancellationSignal
import android.os.PowerManager
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.*
import org.json.JSONObject
import java.text.DateFormat
import java.util.Date

/** Presentation of the existing learning journals, never a second training
 * scheduler, fabricated progress stream, or source authority. */
internal object NexusAstraTrainingState {
    val profiles=NexusTrainingPresentationPolicy.profiles
    fun hasLocal(profile:String)=NexusTrainingPresentationPolicy.hasLocal(profile)
    fun hasLibrary(profile:String)=NexusTrainingPresentationPolicy.hasLibrary(profile)
    fun localDefault(profile:String)=NexusTrainingPresentationPolicy.localDefault(profile)
    fun account(c:Context,requested:String):String =
        NexusLibraryNativeTraining.exactSource(requested,NexusCorpusConsent.scopes(c,NexusPartnerBridge.embeddedOwner(c)))?.account.orEmpty()
    fun label(profile:String)=when(profile){
        "E01"->"Illustration";"E02"->"Realistic image";"E03"->"3D creation";"E04"->"Animation"
        "E05"->"Music";"E06"->"Voice";"E07"->"Writing";else->"File creator"
    }
    fun source(profile:String)=when(profile){
        "E01"->"Illustrations";"E02"->"Photographs";"E03"->"Models";"E04"->"Videos and animation"
        "E05"->"Audio recordings";"E06"->"Voice recordings";"E07"->"Written works";else->"Independent local studies"
    }
    data class StudyPreview(val pin:NexusTrainingPresentationPolicy.StudyPin,val sha:String,val name:String,val pixels:Bitmap)
    fun studyPin(receipt:JSONObject?)=NexusTrainingPresentationPolicy.studyPin(receipt)
    fun coverage(receipt:JSONObject?)=NexusTrainingPresentationPolicy.coverage(receipt)
    fun preparedStudy(c:Context,pin:NexusTrainingPresentationPolicy.StudyPin):StudyPreview?{
        val registry=NexusRegistry(c)
        registry.retainedResultIndex().use{h->
            for(sha in pin.roots){
                if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Study inspection cancelled")
                h.readableDatabase.rawQuery("""SELECT r.account,r.fs_id,r.bytes,r.remote_md5,o.mime
                   FROM remote_locations r JOIN remote_content_proofs p ON p.account=r.account AND p.fs_id=r.fs_id
                   AND p.sha256=r.sha256 AND p.bytes=r.bytes AND p.md5=r.remote_md5
                   JOIN originals o ON o.sha256=r.sha256 WHERE r.sha256=? AND r.remote_md5<>''
                   AND (o.mime LIKE 'image/%' OR o.mime LIKE 'video/%') ORDER BY r.account,r.fs_id""",arrayOf(sha)).use{r->
                    while(r.moveToNext()){
                        val account=r.getString(0)
                        val current=FgTeraboxSearchIndex.currentExactObjectLocation(c,account,r.getLong(1),r.getLong(2),r.getString(3))?:continue
                        val uri=FgTeraboxDocumentsProvider.uriForAccountSelection(account,current)
                        // No missing-preview queue or original fetch, even if
                        // the training source has become unavailable.
                        val bitmap=NexusMediaPreviews.cachedCloudDisk(c,uri,false,queueMissing=false)?:continue
                        if(!bitmap.isRecycled)return StudyPreview(pin,sha,current.path.substringAfterLast('/'),bitmap)
                    }
                }
            }
        }
        return null
    }
    data class State(
        val account:String="",val folder:String="",val summary:String?=null,
        val automatic:Boolean=false,val message:String="No current training",val job:JSONObject?=null,
        val local:JSONObject?=null,val preparing:Boolean=false,val revision:String?=null,
        val receipt:JSONObject?=null,val coverage:List<NexusTrainingPresentationPolicy.Coverage> = emptyList(),val telemetry:JSONObject?=null
    ){
        val jobState get()=job?.optString("state").orEmpty()
        val localPhase get()=local?.optString("phase").orEmpty()
        val active get()=preparing||jobState in setOf("queued","running","waiting")||localPhase in setOf("queued","preparing","learning","testing")
        val paused get()=jobState in setOf("paused","blocked")||localPhase in setOf("paused","blocked")||message.startsWith("Paused")
        val checkpoint get()=job?.optLong("updated",0L)?.takeIf{it>0}
    }
    fun automatic(c:Context,profile:String,account:String,local:Boolean):Boolean=when{
        local->NexusSelfTraining.future(c,profile)
        profile in setOf("E01","E02")->NexusArtworkLearning.automaticEnabled(c,profile)
        profile in setOf("E03","E06")->NexusScheduledSourceTraining.enabled(c,profile,account)
        profile=="E04"->NexusAnimationTraining.automatic(c,account)
        profile=="E05"->NexusSoundTraining.automatic(c,account)
        profile=="E07"->NexusWritingTraining.automatic(c,account)
        else->false
    }
    fun supportsAutomatic(profile:String,local:Boolean)=local||profile in setOf("E01","E02","E03","E04","E05","E06","E07")
    fun read(c:Context,profile:String,requested:String,local:Boolean):State{
        val account=account(c,requested)
        val lab=if(local)NexusSelfTraining.status(c,profile)else null
        val rows=NexusNativeAcquisitionJobs.records(c).filter{it.optString("targetDerivative")==profile&&
            it.optString("state") !in setOf("cancelled","withdrawn")}
        // The local study may have a native child. Do not mistake unrelated
        // Library training for that selected independent course.
        val job=if(local)lab?.optString("nativeJob")?.takeIf{it.isNotBlank()}?.let{NexusNativeAcquisitionJobs.read(c,it)}
            else rows.filterNot{it.has("localLab")}.let{ordinary->ordinary.firstOrNull{it.optString("state") in setOf("running","queued","waiting","paused","blocked")}
                ?:ordinary.firstOrNull()}
        val receipt=job?.optJSONObject("receipt")
        val sourceStatus=when{
            local->lab?.optString("message") to (lab?.optString("phase") in setOf("queued","preparing","learning","testing"))
            profile in setOf("E01","E02")->NexusArtworkLearning.status(c,profile) to NexusArtworkLearning.explicitTrain(c,profile)
            profile=="E03"->NexusGeometryTrainingContinuation.status(c,account)?.let{it.message to it.pending}
            profile=="E04"->NexusAnimationTraining.status(c,account)?.let{it.message to it.pending}
            profile=="E05"->NexusSoundTraining.status(c,account)?.let{it.message to it.pending}
            profile=="E06"->NexusVoiceTraining.status(c,account)?.let{it.message to it.pending}
            profile=="E07"->NexusWritingTraining.status(c,account)?.let{it.message to it.pending}
            else->null
        }
        val error=job?.optString("error")?.takeIf{it.isNotBlank()}
        val progress=NexusNativeAdvancePolicy.initializationText(receipt)
        val message=error?:progress?:sourceStatus?.first?.takeIf{it.isNotBlank()}
            ?:receipt?.optString("phase")?.takeIf{it.isNotBlank()}?:"No current training"
        val folder=if(local)"Independent local study" else if(profile in setOf("E01","E02"))NexusArtworkTrainingFolder.title(c,profile) else source(profile)
        val summary=if(!local&&profile in setOf("E01","E02"))runCatching{NexusArtworkLearning.populationSummary(c,profile)}.getOrNull() else null
        val revision=runCatching{NexusIntegratedExecutables.editions(c,profile).firstOrNull()?.revision}.getOrNull()
        return State(account,folder,summary,automatic(c,profile,account,local),message,job,lab,sourceStatus?.second==true,
            revision,receipt,coverage(receipt),
            (receipt?.optString("job")?.takeIf{it.isNotBlank()}?:lab?.optString("id")?.takeIf{it.isNotBlank()})?.let{NexusTrainingTelemetry.retained(c,profile,it)})
    }
    fun setAutomatic(c:Context,profile:String,account:String,local:Boolean,on:Boolean){
        when{
            local->NexusSelfTraining.setFuture(c,profile,on)
            profile in setOf("E01","E02")->NexusArtworkLearning.automaticOnly(c,on,account.takeIf{it.isNotBlank()},profile)
            profile in setOf("E03","E06")->NexusScheduledSourceTraining.set(c,profile,account,on)
            profile=="E04"->if(on)checkNotNull(NexusAnimationTraining.begin(c,account,manual=false,automatic=true)){"Connect the training Library"}else NexusAnimationTraining.stopFuture(c,account)
            profile=="E05"->if(on)checkNotNull(NexusSoundTraining.begin(c,account,manual=false,automatic=true)){"Connect the training Library"}else NexusSoundTraining.stopFuture(c,account)
            profile=="E07"->if(on)checkNotNull(NexusWritingTraining.begin(c,account,manual=false,automatic=true)){"Connect the training Library"}else NexusWritingTraining.stopFuture(c,account)
            else->error("Automatic source training is not currently supported for this profile")
        }
    }
    fun start(c:Context,profile:String,account:String,local:Boolean){
        val scheduled=automatic(c,profile,account,local)
        if(local){
            val existing=NexusSelfTraining.status(c,profile)
            if(existing!=null&&existing.optString("phase") in setOf("paused","blocked"))
                check(NexusSelfTraining.resumeCourse(c,profile,NexusSelfTraining.courseRoot(existing),manual=true))
            else NexusSelfTraining.begin(c,profile,future=scheduled)
            return
        }
        require(account.isNotBlank()){"Connect the original Library first"}
        when(profile){
            "E01","E02"->NexusArtworkLearning.startNow(c,account,profile)
            "E03"->checkNotNull(NexusGeometryTrainingContinuation.begin(c,account))
            "E04"->checkNotNull(NexusAnimationTraining.begin(c,account,automatic=scheduled))
            "E05"->checkNotNull(NexusSoundTraining.begin(c,account,automatic=scheduled))
            "E06"->checkNotNull(NexusVoiceTraining.begin(c,account))
            "E07"->checkNotNull(NexusWritingTraining.begin(c,account,automatic=scheduled))
        }
    }
    fun pause(c:Context,profile:String,state:State,local:Boolean){
        if(local){
            state.local?.let{NexusSelfTraining.pauseCourse(c,profile,NexusSelfTraining.courseRoot(it))}
            return
        }
        // Stop the actual preparation owner before pausing its exact native
        // child, otherwise a source continuation could immediately requeue it.
        when(profile){
            "E01","E02"->NexusArtworkLearning.set(c,false,profile=profile)
            "E03"->{NexusScheduledSourceTraining.set(c,profile,state.account,false);NexusGeometryTrainingContinuation.pauseCurrent(c,state.account)}
            "E06"->{NexusScheduledSourceTraining.set(c,profile,state.account,false);NexusVoiceTraining.pauseCurrent(c,state.account)}
            "E04"->{NexusAnimationTraining.stopFuture(c,state.account);NexusAnimationTraining.pauseCurrent(c,state.account)}
            "E05"->{NexusSoundTraining.stopFuture(c,state.account);NexusSoundTraining.pauseCurrent(c,state.account)}
            "E07"->{NexusWritingTraining.stopFuture(c,state.account);NexusWritingTraining.pauseCurrent(c,state.account)}
        }
        val id=state.job?.optString("id")?.takeIf{state.jobState in setOf("running","queued","waiting")&&it.isNotBlank()}
        if(id!=null)NexusNativeAcquisitionJobs.pause(c,id)
    }
    data class Validation(val active:NexusIntegratedExecutables.Revision?,val report:JSONObject?,val qualification:JSONObject?,val trial:Boolean,
                          val readiness:NexusExecutableInitialReadiness.Ready?)
    fun validation(c:Context,profile:String):Validation{
        val signal=CancellationSignal()
        val current=NexusIntegratedExecutables.current(c,profile,signal)
        val candidate=NexusIntegratedExecutables.candidates(c,profile).firstOrNull()
        val pin=candidate?.binding?:current?.binding
        return Validation(current,pin?.let{NexusIntegratedExecutables.comparison(c,it)},
            pin?.let{NexusIntegratedExecutables.qualification(c,it)},candidate!=null,
            runCatching{NexusExecutableInitialReadiness.read(c,profile,signal)}.getOrNull())
    }
}

@Composable private fun TrainingLink(text:String,enabled:Boolean=true,primary:Boolean=false,onClick:()->Unit){
    Text(text,Modifier.clickable(enabled=enabled,onClick=onClick).padding(vertical=13.dp),
        color=if(!enabled)NexusVisual.muted.copy(alpha=.45f) else if(primary)NexusVisual.accent else NexusVisual.muted,
        style=MaterialTheme.typography.titleMedium,fontWeight=if(primary)FontWeight.SemiBold else FontWeight.Normal)
}
@Composable private fun TrainingLabel(text:String){
    Text(text.uppercase(java.util.Locale.ENGLISH),color=NexusVisual.muted,fontSize=11.sp,letterSpacing=1.6.sp)
}
@Composable internal fun NexusAstraTrainingWorkspace(host:Activity,initial:String,requested:String,onClose:()->Unit){
    val app=host.applicationContext
    val scope=rememberCoroutineScope()
    var profile by rememberSaveable{mutableStateOf(initial.takeIf{it in NexusAstraTrainingState.profiles}?:"E01")}
    var sourceOverrides by rememberSaveable{mutableStateOf(arrayListOf<String>())}
    val local=NexusAstraTrainingState.localDefault(profile)!=(profile in sourceOverrides)
    var tabHistory by rememberSaveable{mutableStateOf(arrayListOf<String>())}
    val tab=tabHistory.firstOrNull{it.startsWith("$profile:")}?.substringAfter(':')?:"Source"
    fun chooseTab(value:String){tabHistory=ArrayList(tabHistory.filterNot{it.startsWith("$profile:")}+("$profile:"+value))}
    fun toggleSource(){sourceOverrides=ArrayList(if(profile in sourceOverrides)sourceOverrides.filterNot{it==profile} else sourceOverrides+profile)}

    var selecting by rememberSaveable{mutableStateOf(false)}
    var library by rememberSaveable{mutableStateOf(false)}
    var details by rememberSaveable{mutableStateOf(false)}
    var actionBusy by remember{mutableStateOf(false)}
    var error by remember{mutableStateOf("")}
    var refresh by remember{mutableIntStateOf(0)}
    var rollback by remember{mutableStateOf<Triple<String,String,String>?>(null)}
    fun back(){
        when{rollback!=null->rollback=null;library->library=false;selecting->selecting=false;details->details=false;else->onClose()}
    }
    BackHandler{back()}
    val state by key(profile,local){produceState<NexusAstraTrainingState.State?>(null,profile,local,requested,refresh){
        while(true){
            try{
                value=withContext(Dispatchers.IO){NexusAstraTrainingState.read(app,profile,requested,local)}
            }catch(cancel:CancellationException){throw cancel}
            catch(problem:Exception){error=problem.message?:"Saved training state unavailable"}
            delay(1800)
        }
    }}
    val studyPin=remember(state?.receipt){NexusAstraTrainingState.studyPin(state?.receipt)}
    val study by produceState<NexusAstraTrainingState.StudyPreview?>(null,profile,tab,studyPin){
        value=null
        if(tab=="Progress"&&studyPin!=null){
            try{value=runInterruptible(Dispatchers.IO){NexusAstraTrainingState.preparedStudy(app,studyPin)}}
            catch(cancel:CancellationException){throw cancel}
            catch(_:Exception){/* no current locally prepared source, never substitute pixels */}
        }
    }
    var validation by remember(profile){mutableStateOf<NexusAstraTrainingState.Validation?>(null)}
    LaunchedEffect(profile,tab,refresh,state?.revision){
        if(tab=="Validation")try{
            validation=withContext(Dispatchers.IO){NexusAstraTrainingState.validation(app,profile)}
        }catch(cancel:CancellationException){throw cancel}
        catch(problem:Exception){error=problem.message?:"Validation unavailable"}
    }
    fun run(action:()->Unit){
        if(actionBusy)return
        actionBusy=true;error=""
        scope.launch{
            try{withContext(Dispatchers.IO){action()};refresh++}
            catch(cancel:CancellationException){throw cancel}
            catch(problem:Exception){error=problem.message?:"Training operation unavailable"}
            finally{actionBusy=false}
        }
    }
    fun openJournal(value:NexusAstraTrainingState.State){
        val id=value.job?.optString("id")?.takeIf{it.isNotBlank()}
        if(id!=null)host.startActivity(Intent(host,NexusNativeAcquisitionActivity::class.java)
            .putExtra(NexusNativeAcquisitionActivity.EXTRA_FOCUS_JOB,id)
            .putExtra(NexusNativeAcquisitionActivity.EXTRA_LIBRARY_TRAINING_PROGRESS,true))
        else if(!local)library=true
    }
    if(library)NexusLibraryNativeTrainingChoice(host,state?.account?:requested,profile){library=false;refresh++}
    val scrollStates=rememberSaveableStateHolder()
    scrollStates.SaveableStateProvider("$profile:$tab"){
    val scroll=rememberScrollState()
    Column(Modifier.fillMaxSize().background(NexusVisual.canvas).safeDrawingPadding().imePadding()
        .verticalScroll(scroll).padding(horizontal=22.dp,vertical=12.dp)){
        Row(verticalAlignment=Alignment.CenterVertically){
            Text("‹",Modifier.clickable{back()}.padding(end=20.dp,top=10.dp,bottom=10.dp),fontSize=32.sp,color=NexusVisual.text)
            Text("Training",style=MaterialTheme.typography.headlineSmall,color=NexusVisual.text,fontWeight=FontWeight.Bold)
        }
        Spacer(Modifier.height(32.dp))
        Text("$profile / "+NexusAstraTrainingState.label(profile)+"  ⌄",Modifier.clickable(enabled=!actionBusy){selecting=!selecting}.padding(vertical=10.dp),
            color=NexusVisual.text,style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.SemiBold)
        if(selecting){
            for(item in NexusAstraTrainingState.profiles)TrainingLink("$item / "+NexusAstraTrainingState.label(item),!actionBusy,item==profile){
                profile=item;selecting=false;details=false;error=""
            }
        }
        Spacer(Modifier.height(26.dp))
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            for(name in listOf("Source","Progress","Validation")){
                Column(Modifier.clickable{chooseTab(name);details=false;error=""}.padding(vertical=8.dp)){
                    Text(name,color=if(tab==name)NexusVisual.accent else NexusVisual.muted,fontSize=16.sp,
                        fontWeight=if(tab==name)FontWeight.SemiBold else FontWeight.Normal)
                    if(tab==name)Box(Modifier.padding(top=6.dp).size(4.dp).background(NexusVisual.accent,androidx.compose.foundation.shape.CircleShape))
                }
            }
        }
        Spacer(Modifier.height(42.dp))
        if(error.isNotBlank())Text(error,color=Color(0xFFDAB5AB),modifier=Modifier.padding(bottom=18.dp),fontSize=14.sp)
        val value=state
        if(value==null)Text("Opening retained learning state…",color=NexusVisual.muted)
        else when(tab){
            "Source"->{
                TrainingLabel(if(local)"Training source" else "Training folder")
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                    Text(value.folder,Modifier.weight(1f),style=MaterialTheme.typography.headlineMedium,color=NexusVisual.text,fontWeight=FontWeight.SemiBold)
                    if(!local&&profile in setOf("E01","E02"))TrainingLink("Change",!actionBusy&&!value.active,true){
                        NexusArtworkTrainingFolder.choose(host,profile){refresh++}
                    }
                }
                if(!local)Text(if(value.account.isBlank())"Original TeraBox Library not connected" else "TeraBox / "+value.folder,color=NexusVisual.muted)
                if(NexusAstraTrainingState.hasLocal(profile)&&NexusAstraTrainingState.hasLibrary(profile)){
                    TrainingLink(if(local)"Use Library source" else "Use independent local study",!actionBusy,true){toggleSource();details=false}
                }
                Spacer(Modifier.height(40.dp))
                val counts=value.receipt?.optJSONObject("hostPartitionAudit")?.optJSONObject("locationCounts")
                if(counts!=null){
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                        Column{Text(counts.optLong("construction").toString(),fontSize=30.sp,color=NexusVisual.text);Text("Training locations",color=NexusVisual.muted)}
                        Column{Text(counts.optLong("sealed").toString(),fontSize=30.sp,color=NexusVisual.text);Text("Held-out locations",color=NexusVisual.muted)}
                    }
                }else Text(value.summary?:if(local)"Source and independent checks are prepared by the retained local course." else "Original and held-out totals are available after source preparation.",color=NexusVisual.muted)
                Spacer(Modifier.height(42.dp))
                if(NexusAstraTrainingState.supportsAutomatic(profile,local)){
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                        Text("Automatic training",style=MaterialTheme.typography.titleLarge,color=NexusVisual.text)
                        TrainingLink(if(value.automatic)"On" else "Off",!actionBusy,true){
                            val p=profile;val l=local;run{NexusAstraTrainingState.setAutomatic(app,p,value.account,l,!value.automatic)}
                        }
                    }
                    Text("While charging and idle",color=NexusVisual.muted)
                }else Text("This source supports manual training; local studies can be scheduled independently.",color=NexusVisual.muted)
                Spacer(Modifier.height(32.dp))
                TrainingLink("Saved progress  ›",true,true){chooseTab("Progress")}
                Spacer(Modifier.height(38.dp))
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    TrainingLink(if(local)"Inspect saved study" else "Review files",!actionBusy){if(local)chooseTab("Progress") else library=true}
                    TrainingLink("Start training",!actionBusy&&!value.active&&(local||value.account.isNotBlank()),true){
                        val p=profile;val l=local;chooseTab("Progress");run{NexusAstraTrainingState.start(app,p,value.account,l)}
                    }
                }
            }
            "Progress"->{
                study?.takeIf{it.pin==studyPin}?.let{actual->
                    Image(actual.pixels.asImageBitmap(),actual.name,Modifier.fillMaxWidth().heightIn(max=300.dp),contentScale=ContentScale.Fit)
                    Text(actual.name,color=NexusVisual.text,style=MaterialTheme.typography.titleMedium,modifier=Modifier.padding(top=10.dp))
                    Text("Source from last committed study · step "+actual.pin.step,color=NexusVisual.muted,fontSize=12.sp,
                        modifier=Modifier.padding(bottom=18.dp))
                }
                TrainingLabel(if(value.automatic)"Automatic training" else "Current study")
                val title=when{value.paused->"Waiting to resume";value.active->"Training";else->"Saved progress"}
                Text(title,color=NexusVisual.text,style=MaterialTheme.typography.headlineMedium,fontWeight=FontWeight.SemiBold,modifier=Modifier.padding(top=13.dp,bottom=12.dp))
                Text(value.message,color=NexusVisual.muted,style=MaterialTheme.typography.bodyLarge)
                Spacer(Modifier.height(36.dp))
                for(coverage in value.coverage){
                    Text(coverage.label,color=NexusVisual.muted)
                    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                        Text("${coverage.processed} / ${coverage.total}",fontSize=28.sp,color=NexusVisual.text)
                        coverage.percent?.let{Text(String.format(java.util.Locale.US,"%.1f%%",it*100),color=NexusVisual.accent)}
                    }
                    coverage.percent?.let{fraction->
                        Box(Modifier.fillMaxWidth().padding(vertical=16.dp).height(2.dp).background(NexusVisual.muted.copy(alpha=.28f))){
                            Box(Modifier.fillMaxWidth(fraction).fillMaxHeight().background(NexusVisual.accent))
                        }
                    }
                    Text("Authenticated corpus occurrences studied",fontSize=12.sp,color=NexusVisual.muted)
                    Spacer(Modifier.height(24.dp))
                }
                if(value.coverage.isEmpty()){
                    val step=value.receipt?.optJSONObject("progress")?.optLong("step",-1L)
                    if(step!=null&&step>=0)Text("$step committed numerical updates",color=NexusVisual.text,fontSize=26.sp)
                    else Text("No verified processed count has been recorded for this study yet.",color=NexusVisual.muted)
                }
                Spacer(Modifier.height(24.dp))
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    Text("Last checkpoint",color=NexusVisual.text,style=MaterialTheme.typography.titleMedium)
                    Text(value.checkpoint?.let{DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(Date(it))}?:"Not recorded",color=NexusVisual.accent)
                }
                TrainingLink("Execution details  ›",true,true){details=!details}
                if(details){
                    val thermal=if(android.os.Build.VERSION.SDK_INT>=29)app.getSystemService(PowerManager::class.java)?.currentThermalStatus else null
                    Text("Current thermal status: "+when(thermal){0->"None";1->"Light";2->"Moderate";3->"Severe";4->"Critical";5->"Emergency";6->"Shutdown";else->"Unavailable"},color=NexusVisual.muted)
                    value.telemetry?.let{telemetry->
                        val seconds=telemetry.optLong("wallNanoseconds",0L)/1e9
                        val steps=telemetry.optLong("steps")
                        if(seconds>0){
                            Text(String.format(java.util.Locale.US,"Measured optimizer time %.1f s · %.2f updates/s",seconds,steps/seconds),color=NexusVisual.text)
                            Text("Process CPU: "+telemetry.optLong("processCpuMilliseconds")+" ms",color=NexusVisual.muted)
                        }
                        NexusNativeReceiptDetails(telemetry,"Device measurements")
                    }
                    val progress=value.receipt?.optJSONObject("progress")
                    progress?.optJSONObject("resourceObservation")?.let{NexusNativeReceiptDetails(it,"Measured native resource counters")}
                    progress?.optJSONObject("dispatch")?.let{NexusNativeReceiptDetails(it,"Recorded execution backends")}
                    value.receipt?.let{NexusNativeReceiptDetails(it,"Inspect retained native receipt")}
                    value.local?.let{NexusNativeReceiptDetails(it,"Inspect independent local study")}
                    if(value.job!=null)TrainingLink("Open exact training journal",true,true){openJournal(value)}
                }
                Spacer(Modifier.height(32.dp))
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                    if(value.active)TrainingLink("Pause",!actionBusy){
                        val p=profile;val l=local;run{NexusAstraTrainingState.pause(app,p,value,l)}
                    }else TrainingLink("Resume now",!actionBusy&&(local||value.account.isNotBlank()),true){
                        if(value.jobState in setOf("paused","blocked")&&!local)openJournal(value)
                        else {val p=profile;val l=local;run{NexusAstraTrainingState.start(app,p,value.account,l)}}
                    }
                    TrainingLink("Run in background",true,true){onClose()}
                }
            }
            else->{
                TrainingLabel("Independent validation")
                val checked=validation
                if(checked==null)Text("Opening retained comparisons…",color=NexusVisual.muted)
                else{
                    Text(if(checked.trial)"Learned revision awaiting comparison" else if(checked.report!=null||checked.qualification!=null)"Recorded comparison" else "No equivalent held-out comparison recorded",
                        style=MaterialTheme.typography.headlineMedium,color=NexusVisual.text,fontWeight=FontWeight.SemiBold,modifier=Modifier.padding(top=14.dp))
                    checked.readiness?.let{ready->
                        Spacer(Modifier.height(20.dp))
                        TrainingLabel("Operational readiness")
                        Text(ready.phase,color=NexusVisual.text,style=MaterialTheme.typography.titleLarge)
                        Text(ready.detail,color=NexusVisual.muted)
                        val acquired=ready.acquiredValues
                        Text(if(acquired==null)"Actual acquired value inventory is unavailable."
                            else if(ready.revision==null)"No active learned edition; $acquired acquired values"
                            else "$acquired acquired values in the active verified edition",color=NexusVisual.text)
                        ready.acquiredLogicalBytes?.let{bytes->Text(
                            android.text.format.Formatter.formatFileSize(host,bytes)+" logical learned data",
                            color=NexusVisual.muted)}
                        ready.signedFileBytes?.let{bytes->Text(
                            android.text.format.Formatter.formatFileSize(host,bytes)+" retained signed executable file",
                            color=NexusVisual.muted)}
                        ready.inspectedOperations?.let{operations->Text(
                            operations.size.toString()+" verified signed operation records; output competence is evaluated separately.",
                            color=NexusVisual.muted)}
                        Text("Packaged base architecture: "+ready.template.valueSlots+" parameter positions; architecture is not learned evidence.",
                            color=NexusVisual.muted)
                    }
                    Spacer(Modifier.height(32.dp))
                    checked.report?.let{NexusNativeReceiptDetails(it,"Inspect comparisons")}
                    checked.qualification?.let{NexusNativeReceiptDetails(it,"Inspect independent competence evidence")}
                    value.local?.optJSONObject("comparison")?.let{NexusNativeReceiptDetails(it,"Inspect local held-out results")}
                    if(checked.trial)Text("The working revision remains active until the actual verification and activation decision.",color=NexusVisual.muted)
                    Spacer(Modifier.height(32.dp))
                    TrainingLabel("Active revision")
                    Text(checked.active?.binding?.revision?:"None verified",color=NexusVisual.text,fontSize=23.sp,modifier=Modifier.padding(top=8.dp))
                    TrainingLink("Inspect executable",checked.active!=null,true){
                        val pin=checkNotNull(checked.active).binding
                        host.startActivity(Intent(host,NexusNativeAsterionActivity::class.java).setData(NexusPrivateReviewSource.uri(host,pin)))
                    }
                    TrainingLink("Review learned change",checked.trial,true){
                        host.startActivity(NexusExecutableResultsActivity.learning(host,profile,null))
                    }
                    TrainingLink("Restore previous",!actionBusy&&!checked.trial&&checked.active!=null,true){
                        val p=profile;val baseline=checkNotNull(checked.active).binding.sha
                        actionBusy=true;error=""
                        scope.launch{
                            try{
                                val target=withContext(Dispatchers.IO){NexusIntegratedExecutables.rollbackCheckpoint(app,p,CancellationSignal()).first.binding}
                                rollback=Triple(baseline,target.sha,target.revision)
                                error=""
                            }catch(cancel:CancellationException){throw cancel}
                            catch(problem:Exception){error=problem.message?:"No verified recovery revision"}
                            finally{actionBusy=false}
                        }
                    }
                }
            }
        }
        rollback?.let{pin->
            Spacer(Modifier.height(24.dp))
            Text("Restore the verified recovery revision?",color=NexusVisual.text,style=MaterialTheme.typography.titleLarge)
            Text(pin.third+" · "+pin.second.take(12),color=NexusVisual.muted,fontSize=12.sp)
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                TrainingLink("Cancel"){rollback=null}
                TrainingLink("Restore",!actionBusy,true){
                    val p=profile;rollback=null
                    run{
                        val verified=NexusIntegratedExecutables.rollbackCheckpoint(app,p,CancellationSignal()).first.binding
                        require(verified.sha==pin.second){"Recovery revision changed; review again"}
                        NexusIntegratedExecutables.restore(app,p,pin.first,pin.second,CancellationSignal())
                    }
                }
            }
        }
        Spacer(Modifier.height(32.dp))
    }
    }
}
