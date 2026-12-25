package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.asterion.nexus.NexusRecognitionWideDrawing.Region
import com.asterion.nexus.NexusRecognitionDrawing.Tool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.sqrt

/** Activity-local only. Retaining a draft through rotation does not retain
 * a grant or an inspection, nor continue a save interrupted by leaving. */
internal class NexusRecognitionForm : androidx.lifecycle.ViewModel() {
    val image = mutableStateOf<Uri?>(null)
    val sheet = mutableStateOf<Uri?>(null)
    val expected = mutableStateOf<Pair<String, String>?>(null)
    val queued = mutableStateOf<List<Pair<Uri,Uri>>>(emptyList())
    val choosing = mutableStateOf<String?>(null)
    val limits = mutableStateOf("")
    val storageMiB = mutableStateOf((NexusCreatorSpans.LEGACY_BYTES / (1L shl 20)).toString())
    val drawing = mutableStateOf<Drawing?>(null)

    class Drawing(val original: Uri, val source: String, val preview: Bitmap) {
        val observations = mutableStateOf(NexusRecognitionWideDrawing.Draft())
        val page = mutableIntStateOf(0)
        val choosingOutput = mutableStateOf<String?>(null)
    }

    companion object {
        private fun original(c: Context, uri: Uri, signal: CancellationSignal, collect: ByteArrayOutputStream?): String {
            require(NexusCreatorWriting.local(c, uri))
            return NexusBaselineDocuments.reading(c, uri, signal) { input ->
                NexusBaselineDocuments.copy(input, collect, NexusRecognitionIntake.IMAGE_LIMIT.toLong(), signal::throwIfCanceled).first
            }
        }

        /** Preview only after an explicit local read. The native learner will
         * receive the full original, never the displayed bitmap or a crop. */
        fun open(c: Context, uri: Uri, signal: CancellationSignal): Drawing {
            val bytes = ByteArrayOutputStream()
            val sha = original(c, uri, signal, bytes)
            signal.throwIfCanceled()
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes.toByteArray()))) { decoder, info, _ ->
                require(!info.isAnimated && info.mimeType in setOf("image/png", "image/jpeg", "image/webp"))
                val w = info.size.width
                val h = info.size.height
                require(w > 0 && h > 0 && w.toLong() * h <= (1L shl 24))
                val side = minOf(c.resources.displayMetrics.widthPixels, sqrt(NexusDecodeBudget.region().perDecodePixels.toDouble()).toInt())
                require(side >= 8)
                val scale = minOf(1.0, side.toDouble() / maxOf(w, h))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
            }
            signal.throwIfCanceled()
            return Drawing(uri, sha, bitmap)
        }

        fun savePrivate(c:Context,drawing:Drawing,text:String,signal:CancellationSignal):Pair<Uri,String>{
            require(original(c,drawing.original,signal,null)==drawing.source)
            val saved=NexusPrivateRecognitionObservations.save(c,drawing.source,text,signal)
            require(original(c,drawing.original,signal,null)==drawing.source)
            return saved
        }

        fun save(c: Context, drawing: Drawing, text: String, uri: Uri, previous: Uri?, signal: CancellationSignal): String {
            require(NexusCreatorWriting.local(c, uri))
            require(original(c, drawing.original, signal, null) == drawing.source)
            NexusRecognitionIntake.observations(drawing.source, NexusCorpusProtocol.utf8(text))
            NexusBaselineDocuments.export(c, uri, listOfNotNull(drawing.original, previous), text, signal)
            require(original(c, drawing.original, signal, null) == drawing.source)
            return NexusCorpusProtocol.digest(text)
        }
    }
}

@Composable
private fun RegionGrid(bitmap:Bitmap,region:Region,update:(Region)->Unit){
    var tool by remember{mutableStateOf(Tool.REGION)}
    val latest by rememberUpdatedState(region)
    val commit by rememberUpdatedState(update)
    val side=NexusRecognitionWideDrawing.SIDE
    Text("Paint inside or outside the visible region. Unmarked cells remain unknown. Tap a visible point.")
    for(pair in Tool.entries.chunked(2))Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
        pair.forEach{action->FilterChip(selected=tool==action,onClick={tool=action},label={Text(action.title)})}
    }
    Box(Modifier.fillMaxWidth().aspectRatio(1f)){
        Image(bitmap.asImageBitmap(),"Selected original",Modifier.fillMaxSize(),contentScale=ContentScale.FillBounds)
        Canvas(Modifier.fillMaxSize().pointerInput(tool){
            fun cell(at:Offset)=((at.y/size.height*side).toInt().coerceIn(0,side-1))*side+
                (at.x/size.width*side).toInt().coerceIn(0,side-1)
            detectTapGestures{at->commit(latest.mark(cell(at),tool))}
        }.pointerInput(tool){
            var working:Region?=null
            var previous:Offset?=null
            fun cell(at:Offset)=((at.y/size.height*side).toInt().coerceIn(0,side-1))*side+
                (at.x/size.width*side).toInt().coerceIn(0,side-1)
            detectDragGestures(onDragStart={at->working=latest.mark(cell(at),tool);previous=at;commit(checkNotNull(working))},
                onDragEnd={working=null;previous=null},onDragCancel={working=null;previous=null}){change,_->
                change.consume()
                val old=previous?:change.position
                val distance=(change.position-old).getDistance()
                val steps=maxOf(1,(distance/minOf(size.width,size.height)*side*2).toInt())
                var value=working?:latest
                for(i in 1..steps){val at=old+(change.position-old)*(i.toFloat()/steps);value=value.mark(cell(at),tool)}
                working=value;previous=change.position;commit(value)
            }
        }.semantics{contentDescription="Paint visible region on the original"}){
            val w=size.width/side;val h=size.height/side
            for(i in region.cells.indices){
                val color=when{region.point==i->Color(0xCCEBC769);region.cells[i]==1->Color(0x77098770)
                    region.cells[i]==0->Color(0x7773264B);else->Color.Transparent}
                if(color!=Color.Transparent)drawRect(color,Offset((i%side)*w,(i/side)*h),Size(w,h))
            }
            for(i in 0..side){
                drawLine(Color.White.copy(alpha=.20f),Offset(i*w,0f),Offset(i*w,size.height),.7f)
                drawLine(Color.White.copy(alpha=.20f),Offset(0f,i*h),Offset(size.width,i*h),.7f)
            }
        }
    }
    Text("Inside "+region.cells.count{it==1}+" · outside "+region.cells.count{it==0}+" · remaining unknown "+region.cells.count{it==-1})
}
@Composable
private fun RegionControls(bitmap:Bitmap,region:Region,update:(Region)->Unit){
    RegionGrid(bitmap,region,update)
    Text("Region type")
    for(group in NexusRecognitionWideDrawing.classes.withIndex().toList().chunked(2))Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
        group.forEach{(i,name)->FilterChip(selected=region.category==i,onClick={update(region.copy(category=i))},label={Text(name)})}
    }
    Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
        for(known in listOf(true,false))FilterChip(selected=region.known==known,onClick={update(region.copy(known=known))},
            label={Text(if(known)"Known" else "Unknown")})
    }
    Text("Mark a visible point and enough inside/outside pixels to span the region. No depth or variance is assumed.")
    TextButton(onClick={update(Region())}){Text("Clear this region")}
}

@Composable
internal fun NexusRecognitionEditor(drawing: NexusRecognitionForm.Drawing, previous: Uri?,
                                    cancel: () -> Unit, saved: (Uri, String) -> Unit) {
    val app = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    var page by drawing.page
    var observations by drawing.observations
    var pending by drawing.choosingOutput
    var signal by remember { mutableStateOf<CancellationSignal?>(null) }
    var problem by remember { mutableStateOf("") }
    var discarding by remember { mutableStateOf(false) }
    var review by remember { mutableStateOf<String?>(null) }
    val idle = pending == null && signal == null
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) signal?.cancel() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); signal?.cancel() }
    }
    LaunchedEffect(page, review) { scroll.scrollTo(0) }
    fun savePrivate(text:String){
        if(!idle)return
        val task=CancellationSignal();signal=task
        scope.launch{
            try{
                val (uri,digest)=withContext(Dispatchers.IO){NexusRecognitionForm.savePrivate(app,drawing,text,task)}
                task.throwIfCanceled()
                if(signal===task)saved(uri,digest)
            }catch(cancelled:CancellationException){task.cancel();throw cancelled}
            catch(_:Exception){problem="The original or saved observations changed. Check the original and retry."}
            finally{if(signal===task)signal=null}
        }
    }
    fun close() {
        when {
            !idle -> signal?.cancel()
            review != null -> review = null
            else -> discarding = true
        }
    }
    Dialog(onDismissRequest = ::close, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(scroll).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton(onClick = ::close, enabled = pending == null) {
                    Text(if (signal != null) "Stop saving" else if (review != null) "Edit measurements" else "Close")
                }
                Text("Identification · observations", style = MaterialTheme.typography.titleLarge)
                val frozen = review
                if (frozen == null && idle) {
                    val count=NexusRecognitionWideDrawing.QUERIES
                    for(group in (0 until count).toList().chunked(4))Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
                        group.forEach{index->FilterChip(selected=page==index,onClick={page=index;problem=""},label={Text("Region ${index+1}")})}
                    }
                    TextButton(onClick={page=count}){Text("Record answers")}
                    if(page<count)key(page){
                        RegionControls(drawing.preview,observations.regions[page]){next->
                            observations=observations.copy(regions=observations.regions.toMutableList().apply{set(page,next)})
                        }
                        Button(onClick={page++}){Text(if(page+1==count)"Record answers" else "Next region")}
                    } else {
                        Row(verticalAlignment=Alignment.CenterVertically){
                            Checkbox(checked=observations.completeCoverage,onCheckedChange={observations=observations.copy(completeCoverage=it)})
                            Text("I marked every visible region in this picture.")
                        }
                        Text("Use your own observations. Enter a direct answer, one conditional answer and a correction of a prior answer.")
                        NexusRecognitionWideDrawing.questions.forEachIndexed { i, (name, maximum) ->
                            val line = observations.text[i]
                            val bytes = NexusCorpusProtocol.utf8(line).size
                            OutlinedTextField(line, { value ->
                                if (value.length <= 256) observations = observations.copy(
                                    text = observations.text.toMutableList().apply { set(i, value) })
                            }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(name) },
                                supportingText = { Text(bytes.toString() + " / " + maximum + " UTF-8 bytes") },
                                isError = bytes > maximum)
                        }
                        Button(onClick = {
                            try {
                                review = NexusRecognitionWideDrawing.encode(drawing.source, observations)
                                problem = ""
                            } catch (failure: IllegalArgumentException) {
                                problem = failure.message?.takeIf { it.startsWith("Region ") || it.startsWith("Check ") ||
                                    it.startsWith("Enter ") || it.startsWith("Mark ") || it.startsWith("Answers ") }
                                    ?: "Check measured values and remove control characters."
                            } catch (_: Exception) { problem = "The observations could not be encoded." }
                        }) { Text("Review observations") }
                    }
                } else if (frozen != null) {
                    observations.regions.forEachIndexed{i,region->if(region.used){
                        Text("Region "+(i+1)+" · "+NexusRecognitionWideDrawing.classes[checkNotNull(region.category)]+(if(region.known==true)" · known" else " · unknown"))
                        Text("Box "+region.box().joinToString())
                    }}
                    Text("Only actual marked cells and visible points are supervised. Unused regions remain unobserved. Depth and variance are not inferred.")
                    Button(enabled = idle, onClick = {
                        savePrivate(frozen)
                    }) { Text("Confirm measurements and save") }
                }
                if (!idle) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (problem.isNotBlank()) Text(problem, color = MaterialTheme.colorScheme.error)
            }
        }
    }
    if (discarding) AlertDialog(onDismissRequest = { discarding = false },
        title = { Text("Discard these unsaved marks?") },
        confirmButton = { TextButton(onClick = cancel) { Text("Discard") } },
        dismissButton = { TextButton(onClick = { discarding = false }) { Text("Keep editing") } })
}
