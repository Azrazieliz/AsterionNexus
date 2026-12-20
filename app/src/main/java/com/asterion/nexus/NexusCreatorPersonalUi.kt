package com.asterion.nexus

import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.asterion.nexus.NexusCreatorLessonSet.Problem
import com.asterion.nexus.NexusCreatorPersonalLesson.Basis
import com.asterion.nexus.NexusCreatorPersonalLesson.Note
import com.asterion.nexus.NexusCreatorPersonalLesson.Point
import com.asterion.nexus.NexusCreatorPersonalLesson.Recipe
import com.asterion.nexus.NexusCreatorPersonalSource.Details
import com.asterion.nexus.NexusCreatorPersonalSource.Overview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.text.DateFormat
import java.util.Date
import kotlin.math.abs
import kotlin.math.roundToLong

/** Draft only. Configuration changes do not change frame order or targets.
 * Approval, native actions and picker grants are never restored from here. */
internal class NexusCreatorPersonalDraft:ViewModel() {
    enum class Page { PICK, MARK, DESCRIBE, REVIEW }
    enum class Slot { FRAMES, SOUND, RESERVE, RESTORE }
    var repair by mutableStateOf<NexusCreatorResume.Recovery?>(null)
    var page by mutableStateOf(Page.PICK)
    var picker by mutableStateOf<Slot?>(null)
    var frames by mutableStateOf<List<Uri>>(emptyList())
    var sound by mutableStateOf<Uri?>(null)
    var reserved by mutableStateOf<String?>(null)
    var overview by mutableStateOf<Overview?>(null)
    var index by mutableIntStateOf(0)
    var positions by mutableStateOf(List<Point?>(4){null})
    var basis by mutableStateOf<Basis?>(null)
    var fps by mutableStateOf("")
    var ms by mutableStateOf("0")
    var timeEdited by mutableStateOf(false)
    var marker by mutableStateOf("")
    var request by mutableStateOf("")
    var picture by mutableStateOf("")
    var audio by mutableStateOf("")
    var movement by mutableStateOf("")
    var allowance by mutableStateOf("")
    var recipe by mutableStateOf<Recipe?>(null)
    var details by mutableStateOf<Details?>(null)
    var message by mutableStateOf("")

    fun resetMarks() {
        index=0
        positions=List(4){null}
        overview=null
        details=null
        recipe=null
    }
    fun clear() {
        resetMarks()
        frames=emptyList();sound=null;reserved=null;picker=null;repair=null
        fps="";ms="0";timeEdited=false;marker="";request="";picture="";audio="";movement=""
        basis=null;allowance="";message="";page=Page.PICK
    }

    fun recipe(origin:String):Recipe {
        val source=checkNotNull(overview)
        val rate=fps.toIntOrNull()?.takeIf { it in 1..240 }
            ?:throw Problem("Enter the original frame rate from 1 to 240.")
        val at=ms.toLongOrNull()?.takeIf { it in 0..source.recording.lastMs }
            ?:throw Problem("Choose a sound start from 0 to ${source.recording.lastMs} ms.")
        val maximum=NexusCreatorSpans.fromMiB(allowance) ?:throw Problem("Choose a storage limit of at least 4 MiB.")
        val comparison=basis ?:throw Problem("Choose how to measure this motion.")
        return Recipe(source.documents.map { NexusCorpusProtocol.digest(it.toString()) },source.roots,source.held,
            source.frames.first().width,source.frames.first().height,positions.map{requireNotNull(it)},
            rate,at,source.recording.rate,comparison,marker.trim(),request.trim(),picture.trim(),
            audio.trim(),movement.trim(),System.currentTimeMillis(),maximum,origin)
    }
}

@Composable
internal fun NexusCreatorPersonalUi(
    host:NexusExecutableLearningActivity,protect:(Uri)->Unit,close:()->Unit,
    signed:(NexusCreatorForeground.Review)->Unit
) {
    val d=remember(host){ ViewModelProvider(host)[NexusCreatorPersonalDraft::class.java] }
    val app=host.applicationContext
    val scope=rememberCoroutineScope()
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    val sources=NexusCreatorPersonalSource
    val permit=NexusCreatorPersonalPermit
    var active by remember { mutableStateOf<CancellationSignal?>(null) }
    var prompting by remember { mutableStateOf(false) }
    var progress by remember { mutableStateOf("") }
    var recent by remember { mutableStateOf<NexusCreatorPersonalVault.Record?>(null) }
    var canPrepareFresh by remember { mutableStateOf(false) }
    var checked by remember { mutableStateOf(false) }
    var unavailable by remember { mutableStateOf(false) }
    var accepted by remember(d.recipe) { mutableStateOf(false) }
    var generation by remember { mutableIntStateOf(0) }
    val idle=active==null && d.picker==null
    val ready=checked && idle
    fun foreground()=lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) && !host.isFinishing && !host.isDestroyed
    fun problem(e:Throwable):String=when(e){
        is Problem, is NexusCreatorSpans.StorageUnavailable ->e.message ?: "These originals could not be opened."
        is NexusVisualLesson.Problem ->"A selected original conflicts with earlier visual learning or review. Choose separate work."
        is NexusLessonCustody.Busy ->"Another private lesson is being saved. Check again shortly."
        is SecurityException ->"Restore read access to the exact local originals."
        is LinkageError ->"The native Creator runtime is unavailable."
        else->"Could not verify this selection. Check the local originals and retry."
    }

    LaunchedEffect(generation) {
        val signal=CancellationSignal()
        checked=false
        unavailable=false
        recent=null
        canPrepareFresh=false
        try {
            val info=withContext(Dispatchers.IO) {
                val origin=permit.origin(app)
                val pending=if(NexusCreatorResume.available(app)==null)
                    NexusCreatorPersonalVault.latest(app,origin,signal) else null
                pending to permit.freshAllowanceMiB(NexusPhoneBudget.spendable(app.noBackupFilesDir))
            }
            recent=info.first
            canPrepareFresh=info.second!=null
            if(d.allowance.isEmpty())info.second?.let{d.allowance=it.toString()}
            d.frames.forEach(protect);d.sound?.let(protect)
            d.repair?.chosen?.forEach { protect(Uri.parse(it)) }
            checked=true
        }catch(cancel:CancellationException){throw cancel}
        catch(e:Exception){unavailable=true;d.message=problem(e)}
        catch(e:LinkageError){unavailable=true;d.message=problem(e)}
        finally{signal.cancel()}
    }
    DisposableEffect(lifecycle) {
        val observer=LifecycleEventObserver { _, event->
            if(event==Lifecycle.Event.ON_STOP){
                accepted=false
                if(!prompting)active?.cancel()
            }
        }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); active?.cancel() }
    }
    fun work(label:String,action:suspend (CancellationSignal)->Unit) {
        if(active!=null)return
        val signal=CancellationSignal()
        active=signal
        d.message=""
        progress=label
        scope.launch {
            try { action(signal) }
            catch(cancel:CancellationException){ throw cancel }
            catch(e:Exception) { d.message=if(signal.isCanceled)"Stopped. No learning was started." else problem(e) }
            catch(e:LinkageError) { d.message=problem(e) }
            finally {
                signal.cancel()
                prompting=false
                if(active===signal)active=null
            }
        }
    }
    fun leave() { d.clear();close() }
    fun back(){
        if(active!=null) { active?.cancel();return }
        if(d.picker!=null)return
        if(!checked){leave();return}
        d.message=""
        if(d.repair!=null){d.repair=null;return}
        when(d.page) {
            NexusCreatorPersonalDraft.Page.PICK->leave()
            NexusCreatorPersonalDraft.Page.MARK->{
                if(d.index>0)d.index-- else { d.resetMarks();d.page=NexusCreatorPersonalDraft.Page.PICK }
            }
            NexusCreatorPersonalDraft.Page.DESCRIBE->d.page=NexusCreatorPersonalDraft.Page.MARK
            NexusCreatorPersonalDraft.Page.REVIEW->{
                d.details=null;d.recipe=null;accepted=false;d.page=NexusCreatorPersonalDraft.Page.DESCRIBE
            }
        }
    }
    BackHandler { back() }

    val frames=rememberLauncherForActivityResult(NexusCreatorDocuments()) { picked->
        val expected=d.picker
        val request=d.repair
        d.picker=null
        if(expected==NexusCreatorPersonalDraft.Slot.RESTORE && request!=null && picked.isNotEmpty() &&
            active==null && d.page==NexusCreatorPersonalDraft.Page.PICK) {
            try { d.repair=request.select(picked,protect);d.message="" }
            catch(failure:Problem){d.message=problem(failure)}
        }
        if(expected==NexusCreatorPersonalDraft.Slot.FRAMES && picked.isNotEmpty() && active==null && d.page==NexusCreatorPersonalDraft.Page.PICK){
            if(picked.size!=4 || picked.distinct()!=picked || d.sound?.let { it in picked }==true)
                d.message="Choose four different consecutive frames."
            else{
                d.resetMarks()
                d.frames=picked.toList()
                picked.forEach(protect)
                d.message=""
            }
        }
    }
    val single=rememberLauncherForActivityResult(NexusGenesisDocument()) { uri->
        val expected=d.picker
        d.picker=null
        if(uri!=null && expected!=null && active==null && d.page==NexusCreatorPersonalDraft.Page.PICK){
            if(uri in d.frames || expected==NexusCreatorPersonalDraft.Slot.RESERVE && uri==d.sound)
                d.message="Choose a different original."
            else if(expected==NexusCreatorPersonalDraft.Slot.SOUND){
                d.sound=uri;d.ms="0";d.timeEdited=false;d.audio="";protect(uri);d.message=""
            } else if(expected==NexusCreatorPersonalDraft.Slot.RESERVE){
                work("Checking the reserved original…") { signal->
                    val hash=withContext(Dispatchers.IO){sources.reserve(app,uri,signal)}
                    signal.throwIfCanceled()
                    d.reserved=hash;d.message=""
                }
            }
        }
    }
    fun choose(slot:NexusCreatorPersonalDraft.Slot) {
        if(!ready || !foreground() || !canPrepareFresh && slot!=NexusCreatorPersonalDraft.Slot.RESTORE)return
        d.picker=slot
        d.message=""
        try {
            when(slot){
                NexusCreatorPersonalDraft.Slot.RESTORE->frames.launch(arrayOf("*/*"))
                NexusCreatorPersonalDraft.Slot.FRAMES->frames.launch(arrayOf("image/png","image/jpeg"))
                NexusCreatorPersonalDraft.Slot.SOUND->single.launch(arrayOf("audio/*","application/octet-stream"))
                NexusCreatorPersonalDraft.Slot.RESERVE->single.launch(arrayOf("*/*"))
            }
        }catch(_:Exception){ d.picker=null;d.message="The local document picker is unavailable." }
    }
    fun finish(approved:NexusCreatorForeground.Review) {
        if(!foreground()) {
            d.clear()
            d.message="Your approval was saved. Review it again before learning."
            generation++
            return
        }
        approved.documents.forEach(protect)
        d.clear()
        signed(approved)
    }
    fun reopen(row:NexusCreatorPersonalVault.Record,restore:NexusCreatorResume.Recovery?=null) {
        if(!ready || !foreground() || row!=recent || (restore!=null &&
            (restore!=d.repair || restore.job!=row.job || !restore.ready || restore.witness!=null)))return
        work("Rechecking your saved approval…") { signal->
            try {
                val approved=withContext(Dispatchers.IO) {
                    val origin=permit.origin(app)
                    if(NexusCreatorResume.available(app)!=null || NexusCreatorPersonalVault.latest(app,origin,signal)!=row)
                        throw Problem("Your current lesson changed. Return to Creator lessons to refresh.")
                    val source=NexusCreatorResume.Source(row.owner,row.sheet,row.binding,row.recipe.addresses)
                    val documents=NexusCreatorResume.documents(app,row.job,source,signal,recovery=restore)
                    permit.restore(app,row.job,source,documents,signal,recovery=restore)
                }
                signal.throwIfCanceled()
                finish(approved)
            } catch(missing:NexusCreatorResume.MissingAccess) {
                signal.throwIfCanceled()
                d.repair=missing.recovery
                d.message=""
            }
        }
    }
    fun inspect() {
        val recording=d.sound ?:return
        val held=d.reserved ?:return
        val docs=d.frames+recording
        if(docs.size!=5 || !ready || !foreground())return
        work("Checking your frames and recording…") { signal->
            val source=withContext(Dispatchers.IO){sources.preview(app,docs,held,signal)}
            signal.throwIfCanceled()
            d.resetMarks()
            d.overview=source
            if(!d.timeEdited)d.ms=(source.recording.guide?.suggestedMs?:0L).toString()
            d.page=NexusCreatorPersonalDraft.Page.MARK
            d.message=""
        }
    }
    fun review() {
        val source=d.overview ?:return
        if(!ready || !foreground())return
        work("Checking the marked pixels and audio…") { signal->
            val origin=withContext(Dispatchers.IO){permit.origin(app)}
            val recipe=d.recipe(origin)
            val measured=withContext(Dispatchers.IO) {
                val data=sources.observe(app,source.documents,recipe,false,signal)
                val room=NexusPhoneBudget.spendable(app.noBackupFilesDir)
                if(recipe.maximum>room)throw NexusCreatorSpans.StorageUnavailable()
                data
            }
            signal.throwIfCanceled()
            d.recipe=recipe;d.details=measured;accepted=false
            d.page=NexusCreatorPersonalDraft.Page.REVIEW
            d.message=""
        }
    }
    fun confirm() {
        val source=d.overview ?:return
        val recipe=d.recipe ?:return
        val details=d.details ?:return
        if(!ready || !accepted || !foreground())return
        work("Rechecking your lesson before approval…") { signal->
            val approved=permit.approve(host,recipe,source.documents,details,signal) {
                if(!foreground() || !accepted || d.recipe!==recipe || d.details!==details)throw Problem("Return to the review and confirm your lesson.")
                prompting=true
            }
            signal.throwIfCanceled()
            finish(approved)
        }
    }
    TextButton(onClick={back()},enabled=idle) {
        Text(if(d.page==NexusCreatorPersonalDraft.Page.PICK)"‹  Creator lessons" else "‹  Back")
    }
    if(active!=null)Text(progress) else if(d.message.isNotBlank())Text(d.message)
    if(!checked) {
        if(unavailable)OutlinedButton(onClick={d.message="";generation++}){Text("Check again")}
        else LinearProgressIndicator(Modifier.fillMaxWidth())
        return
    }
    if(active!=null){
        LinearProgressIndicator(Modifier.fillMaxWidth())
        OutlinedButton(onClick={active?.cancel()}){Text("Cancel")}
        return
    }
    when(d.page){
        NexusCreatorPersonalDraft.Page.PICK->{
            recent?.let { row->
                val request=d.repair
                if(request!=null && request.job==row.job && request.witness==null) {
                    NexusCreatorRestoreUi(request,ready,pick={choose(NexusCreatorPersonalDraft.Slot.RESTORE)},
                        restore={reopen(row,request)},cancel={d.repair=null;d.message=""})
                    return
                }
                OutlinedButton(onClick={reopen(row)},enabled=ready,modifier=Modifier.fillMaxWidth()){
                    Text("Review saved approval · "+row.recipe.marker)
                }
            }
            if(!canPrepareFresh) {
                Text("Free some private storage to prepare a new Creator lesson. Saved approvals can still be checked.")
                OutlinedButton(enabled=ready,onClick={generation++}){Text("Check storage again")}
                return
            }
            Text("Teach a moving detail",style=MaterialTheme.typography.titleLarge)
            Text("Pick four consecutive PNG or JPEG frames at the same size. The first frame also teaches the still image.")
            OutlinedButton(enabled=ready,onClick={choose(NexusCreatorPersonalDraft.Slot.FRAMES)},modifier=Modifier.fillMaxWidth()){
                Text(if(d.frames.size==4)"Four frames selected · Change" else "Choose four frames")
            }
            Text("Add a stereo 16-bit PCM WAV. Your phone will check short excerpts and suggest a starting point for review.")
            OutlinedButton(enabled=ready,onClick={choose(NexusCreatorPersonalDraft.Slot.SOUND)},modifier=Modifier.fillMaxWidth()){
                Text(if(d.sound!=null)"Recording selected · Change" else "Choose sound")
            }
            Text("Set aside one unrelated work. Only its fingerprint is kept. It won’t teach Creator or count as independent proof.")
            OutlinedButton(enabled=ready,onClick={choose(NexusCreatorPersonalDraft.Slot.RESERVE)},modifier=Modifier.fillMaxWidth()){
                Text(if(d.reserved!=null)"Reserve selected · Change" else "Choose a separate original")
            }
            Button(enabled=ready&&d.frames.size==4&&d.sound!=null&&d.reserved!=null,onClick={inspect()},modifier=Modifier.fillMaxWidth()){
                Text("Check order and mark frames")
            }
        }
        NexusCreatorPersonalDraft.Page.MARK->CreatorMarkers(d,ready)
        NexusCreatorPersonalDraft.Page.DESCRIBE->CreatorNotes(d,ready,::review)
        NexusCreatorPersonalDraft.Page.REVIEW->CreatorPersonalReview(d,ready,accepted,{accepted=it},::confirm)
    }
}

@Composable
private fun CreatorMarkers(d:NexusCreatorPersonalDraft,idle:Boolean) {
    val source=checkNotNull(d.overview)
    val index=d.index
    val frame=source.frames[index]
    val point=d.positions[index]
    Text("Frame ${index+1} of 4",style=MaterialTheme.typography.titleLarge)
    Text("Check the order. Tap the same moving detail in each image.")
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        source.frames.forEachIndexed { i,item->
            val selected=i==index
            Surface(onClick={d.index=i},enabled=idle,modifier=Modifier.weight(1f),
                color=if(selected)MaterialTheme.colorScheme.primaryContainer else MaterialTheme.colorScheme.surfaceVariant,
                shape=MaterialTheme.shapes.small) {
                Column(Modifier.padding(4.dp),horizontalAlignment=Alignment.CenterHorizontally) {
                    Image(item.preview.asImageBitmap(),"Frame ${i+1}",Modifier.fillMaxWidth().height(50.dp))
                    Text((i+1).toString()+if(d.positions[i]!=null)" ✓" else "",style=MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
    fun move(to:Int) {
        if(to !in source.frames.indices || !idle || index!=d.index)return
        fun <T> List<T>.moved()=toMutableList().apply { add(to,removeAt(index)) }.toList()
        d.frames=d.frames.moved()
        d.overview=Overview(source.documents.moved(),source.roots.moved(),source.held,source.frames.moved(),source.recording)
        d.positions=d.positions.moved()
        d.index=to
        d.message=""
    }
    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        TextButton(enabled=idle&&index>0,onClick={move(index-1)}){Text("Move earlier")}
        TextButton(enabled=idle&&index<3,onClick={move(index+1)}){Text("Move later")}
    }
    BoxWithConstraints(Modifier.fillMaxWidth(),contentAlignment=Alignment.Center) {
        val ratio=frame.width.toFloat()/frame.height
        val width=minOf(maxWidth,320.dp*ratio)
        val height=width/ratio
        Box(Modifier.size(width,height).pointerInput(frame,index,idle){
            if(idle)detectTapGestures { position->
                if(size.width>0 && size.height>0 && index==d.index) {
                    val x=(position.x.toDouble()*frame.width/size.width).toInt().coerceIn(0,frame.width-1)
                    val y=(position.y.toDouble()*frame.height/size.height).toInt().coerceIn(0,frame.height-1)
                    d.positions=d.positions.toMutableList().apply { set(index,Point(x,y)) }
                    d.message=""
                }
            }
        }) {
            Image(frame.preview.asImageBitmap(),"Mark frame ${index+1}",Modifier.fillMaxSize(),contentScale=ContentScale.FillBounds)
            if(point!=null)Canvas(Modifier.fillMaxSize()){
                val center=Offset((point.x+0.5f)*size.width/frame.width,(point.y+0.5f)*size.height/frame.height)
                drawCircle(Color.Black,10.dp.toPx(),center,style=Stroke(4.dp.toPx()))
                drawCircle(Color.White,10.dp.toPx(),center,style=Stroke(2.dp.toPx()))
                drawCircle(Color.White,2.dp.toPx(),center)
            }
        }
    }
    Text("Only the marked 8 × 8 area in each frame teaches this small lesson.",
        style=MaterialTheme.typography.bodySmall)
    Button(onClick={
        val missing=d.positions.indexOfFirst { it==null }
        when {
            missing>=0 ->d.index=missing
            d.positions.distinct().size<2 ->d.message="Mark a point that moves between frames."
            else->{d.message="";d.page=NexusCreatorPersonalDraft.Page.DESCRIBE}
        }
    },enabled=idle&&point!=null,modifier=Modifier.fillMaxWidth()){
        Text(if(d.positions.all { it!=null })"Describe the movement" else "Mark next frame")
    }
}

@Composable
private fun CreatorNotes(d:NexusCreatorPersonalDraft,idle:Boolean,review:()->Unit) {
    val source=checkNotNull(d.overview)
    Text("What should Creator learn?",style=MaterialTheme.typography.titleLarge)
    @Composable fun field(label:String,value:String,note:Note?=null,update:(String)->Unit) {
        val error=if(value.isEmpty())null else note?.problem(value.trim())
        OutlinedTextField(value=value,onValueChange={
            if(it.length>192)d.message=label+": use a shorter entry. This edit wasn’t applied."
            else {update(it);d.message=""}
        },label={Text(label)},singleLine=true,enabled=idle,isError=error!=null,modifier=Modifier.fillMaxWidth())
        if(error!=null)Text(error,style=MaterialTheme.typography.bodySmall,color=MaterialTheme.colorScheme.error)
    }
    field("Moving detail · short name",d.marker,Note.MARK){d.marker=it}
    field("Your request",d.request,Note.REQUEST){d.request=it}
    field("What’s in the first frame?",d.picture,Note.IMAGE){d.picture=it}
    field("How does it move?",d.movement,Note.MOTION){d.movement=it}
    val rates=listOf("12","24","25","30","60")
    var custom by remember {mutableStateOf(d.fps.isNotEmpty() && d.fps !in rates)}
    Text("Original frame rate",style=MaterialTheme.typography.titleMedium)
    Row(Modifier.horizontalScroll(rememberScrollState()),horizontalArrangement=Arrangement.spacedBy(6.dp)){
        for(rate in rates)FilterChip(selected=!custom && d.fps==rate,enabled=idle,
            onClick={custom=false;d.fps=rate;d.message=""},label={Text(rate+" fps")})
        FilterChip(selected=custom,enabled=idle,onClick={custom=true},label={Text("Other")})
    }
    if(custom)field("Frames per second · 1 to 240",d.fps){if(it.length<=3 && it.all(Char::isDigit))d.fps=it}
    Text("Measure the marked point",style=MaterialTheme.typography.titleMedium)
    for(basis in Basis.values()) {
        FilterChip(selected=d.basis==basis,enabled=idle,onClick={d.basis=basis;d.message=""},label={Text(basis.description)})
    }
    Text("Sound",style=MaterialTheme.typography.titleMedium)
    val last=source.recording.lastMs
    val at=d.ms.toLongOrNull()?.takeIf{it in 0..last}
    val guide=source.recording.guide
    val suggested=guide?.suggestedMs
    fun position(ms:Long)=(ms/1000).toString()+"."+(ms%1000).toString().padStart(3,'0')+" s"
    fun move(ms:Long){d.ms=ms.coerceIn(0L,last).toString();d.timeEdited=true;d.message=""}
    if(at!=null)Text("32 ms from "+position(at)+" · stereo at 8 kHz")
    if(last>0L){
        when{
            guide==null || suggested==null -> Text("The sampled points were silent. Pick a different start or another recording.")
            at==suggested -> Text("Suggested start · strongest of "+guide.positions+" checked excerpts.",
                style=MaterialTheme.typography.bodySmall)
            else -> TextButton(enabled=idle,onClick={move(suggested)}){Text("Use suggested start · "+position(suggested))}
        }
        Slider(value=(at?:0L).toFloat(),valueRange=0f..last.toFloat(),enabled=idle,onValueChange={move(it.roundToLong())})
        var exact by remember {mutableStateOf(at==null)}
        Row {
            TextButton(enabled=idle&&at!=null&&at>0,onClick={move((at?:0L)-32)}){Text("−32 ms")}
            TextButton(enabled=idle&&at!=null&&at<last,onClick={move((at?:0L)+32)}){Text("+32 ms")}
            TextButton(enabled=idle,onClick={exact=!exact}){Text(if(exact)"Hide time" else "Set time")}
        }
        if(exact || at==null)field("Start in milliseconds · 0 to "+last,d.ms){
            if(it.length<=12 && it.all(Char::isDigit)){d.ms=it;d.timeEdited=true}
        }
    }
    field("What can you hear there?",d.audio,Note.SOUND){d.audio=it}
    var options by remember { mutableStateOf(false) }
    TextButton(enabled=idle,onClick={options=!options}){Text(if(options)"Hide storage" else "Private storage · ${d.allowance} MiB")}
    if(options)field("Maximum storage in MiB",d.allowance){ if(it.length<=12 && it.all(Char::isDigit))d.allowance=it }
    Button(enabled=idle,onClick=review,modifier=Modifier.fillMaxWidth()){Text("Review my lesson")}
}

@Composable
private fun CreatorPersonalReview(d:NexusCreatorPersonalDraft,idle:Boolean,accepted:Boolean,
                                  change:(Boolean)->Unit,confirm:()->Unit) {
    val recipe=checkNotNull(d.recipe)
    val source=checkNotNull(d.overview)
    val exact=checkNotNull(d.details)
    Text(recipe.marker,style=MaterialTheme.typography.titleLarge)
    Text(recipe.instruction,style=MaterialTheme.typography.titleMedium)
    Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(6.dp)) {
        source.frames.forEachIndexed { i,item->
            val mark=recipe.points[i]
            val aspect=item.width.toFloat()/item.height
            Box(Modifier.weight(1f).height(76.dp)) {
                Image(item.preview.asImageBitmap(),"Frame ${i+1}",Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                Canvas(Modifier.fillMaxSize()) {
                    val w=minOf(size.width,size.height*aspect)
                    val h=w/aspect
                    val at=Offset((size.width-w)/2+(mark.x+0.5f)*w/item.width,(size.height-h)/2+(mark.y+0.5f)*h/item.height)
                    drawCircle(Color.Black,5.dp.toPx(),at,style=Stroke(3.dp.toPx()))
                    drawCircle(Color.White,5.dp.toPx(),at,style=Stroke(1.dp.toPx()))
                }
            }
        }
    }
    Text(recipe.image)
    Text(recipe.motion)
    Text("${recipe.fps} fps · "+recipe.basis.description,style=MaterialTheme.typography.bodySmall)
    val trace=MaterialTheme.colorScheme.primary
    val samples=remember(exact){ByteBuffer.wrap(exact.samples).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()}
    Canvas(Modifier.fillMaxWidth().height(52.dp)) {
        for(channel in 0..1)for(i in 0 until 256){
            val x=(i+0.5f)*size.width/256
            val middle=size.height*(if(channel==0)0.25f else 0.75f)
            val peak=maxOf(0.5f,abs(samples.get(channel*256+i))*size.height*0.24f)
            drawLine(trace,Offset(x,middle-peak),Offset(x,middle+peak),maxOf(1f,size.width/288))
        }
    }
    Text(recipe.sound+" · ${recipe.audioMs}–${recipe.audioMs+32} ms")
    var inspect by remember(recipe){mutableStateOf(false)}
    TextButton(onClick={inspect=!inspect},enabled=idle){ Text(if(inspect)"Hide marked areas" else "Inspect exact marked areas") }
    if(inspect){
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
            for(pixels in exact.frames)Canvas(Modifier.weight(1f).aspectRatio(1f)){
                val step=size.width/8f
                pixels.forEachIndexed { i,color->
                    drawRect(Color(color),Offset(i%8*step,i/8*step),androidx.compose.ui.geometry.Size(step,step))
                }
            }
        }
        Text("Only these pixels, the recorded points, the stereo detail and your words teach the eight stages. The timing rule subtracts the positions you selected. It does not measure physical motion.",
            style=MaterialTheme.typography.bodySmall)
    }
    Text("Private on this phone · up to "+NexusCreatorSpans.label(recipe.maximum)+
        ". Save read access to these five originals and allow 16 foreground steps. You can resume until "+
        DateFormat.getDateTimeInstance(DateFormat.SHORT,DateFormat.SHORT).format(Date(recipe.end))+".",
        style=MaterialTheme.typography.bodySmall)
    Text("The separate reserve stays out of learning. This is not an evaluation or an approved result.",
        style=MaterialTheme.typography.bodySmall)
    Row(verticalAlignment=Alignment.CenterVertically) {
        Checkbox(checked=accepted,onCheckedChange=change,enabled=idle)
        Text(NexusCreatorPersonalLesson.DECLARATION,style=MaterialTheme.typography.bodyMedium)
    }
    Button(onClick=confirm,enabled=idle && accepted,modifier=Modifier.fillMaxWidth()){Text("Confirm with phone lock")}
    Text("Learning starts only after your next tap.",style=MaterialTheme.typography.bodySmall)
}
