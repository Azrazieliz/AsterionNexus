package com.asterion.nexus

import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.os.CancellationSignal
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit
import org.json.JSONObject
import kotlin.math.*

private typealias Artifact=NexusIntegratedResults.Saved
private val previewPermit=Semaphore(1)

/** Visible previews and expanded evidence share a single decoder budget. */
internal suspend fun <T> readResultWindow(block:()->T):T=previewPermit.withPermit{
    runInterruptible(Dispatchers.IO){block()}
}

internal object NexusResultReference {
    fun save(c:Context,f:Artifact)=JSONObject().put("uri",NexusIntegratedResults.uri(c,f).toString())
        .put("revision",f.revision).put("producer",f.producer).put("sha",f.sha).put("project",f.project)
        .put("bytes",f.bytes).put("created",f.created).put("namespace",f.namespace).toString()
    fun reopen(c:Context,profile:String,token:String):Artifact{
        val ref=JSONObject(token)
        val f=NexusIntegratedResults.resolve(c,Uri.parse(ref.getString("uri"))).first
        require(f.profile==profile&&f.revision==ref.getString("revision")&&f.producer==ref.getString("producer")&&
            f.sha==ref.getString("sha")&&f.project==ref.opt("project")&&f.bytes==ref.getLong("bytes")&&
            f.created==ref.getLong("created")&&f.namespace==ref.getString("namespace"))
        return f
    }
}

private class Sample(
    val caption:String,val bitmap:Bitmap?=null,val text:String?=null,val wave:NexusResultSamples.Wave?=null,
    val mesh:NexusResultSamples.Mesh?=null,val plan:String?=null,val details:List<String> = emptyList()
)

private fun inspectObservation(c:Context,f:Artifact,signal:CancellationSignal):Sample{
    val pages=NexusIntegratedResults.observations(c,f,signal)
    val rows=pages.read(pages.firstPage,signal)
    val first=rows.getJSONObject(0)
    val observed=first.optJSONObject("payload")?:first
    val count=if(pages.count>1)pages.count else rows.length()
    if(f.profile=="E09"){
        val summary=NexusCreatorObservation.inspect(observed)
        return Sample(summary.title+" · $count retained records · not issued Knowledge",text=summary.lines.joinToString("\n"))
    }
    val grid=NexusIdentificationStudy.plane(observed,0,signal::throwIfCanceled)
    val summary=NexusIdentificationStudy.summary(observed).joinToString("\n")
    return Sample(grid?.description?:"Identification · $count records · no canonical update",
        bitmap=grid?.let{Bitmap.createBitmap(it.colors,it.width,it.height,Bitmap.Config.ARGB_8888)},text=summary)

}

private fun inspect(c:Context,f:Artifact,compact:Boolean,signal:CancellationSignal):Sample{
    val store=NexusIntegratedResults
    if(f.mime=="application/json")return inspectObservation(c,f,signal)
    val (current,source)=store.resolve(c,store.uri(c,f))
    require(current==f)
    store.verify(source,f,signal)
    signal.throwIfCanceled()
    val receipt=File(source.parentFile,"receipt.json")
    require(receipt.isFile&&receipt.canonicalFile==receipt&&receipt.length() in 1..8L*1024*1024)
    val meta=JSONObject(receipt.readText()).getJSONObject("nativeResult")
    val schema=meta.optString("schema")
    val details=buildList{
        for(group in listOf("rules","knowledge","pins")){
            val rows=meta.optJSONArray(group)?:continue
            for(i in 0 until min(32,rows.length())){
                val row=rows.optJSONObject(i)?:continue
                val profile=row.optString("profile")
                val revision=row.optString("revision")
                if(profile.matches(Regex("[KE]0[1-9]"))&&NexusCorpusProtocol.sha.matches(revision))
                    add("Uses $profile · $revision")
            }
            if(rows.length()>32)add("Showing first 32 references from $group")
        }
    }.distinct()
    return when(f.mime){
        "image/png","image/apng"->{
            val options=BitmapFactory.Options().apply{inJustDecodeBounds=true;inScaled=false}
            BitmapFactory.decodeFile(source.path,options)
            val w=options.outWidth;val h=options.outHeight
            require(w>0&&h>0)
            val runtime=Runtime.getRuntime()
            val remaining=runtime.maxMemory()-(runtime.totalMemory()-runtime.freeMemory())
            val side=min(if(compact)320 else 960,sqrt(remaining.coerceAtLeast(0L)/96.0).toInt())
            require(side>=64)
            var factor=1
            while(max(w,h).toLong()>side.toLong()*factor)factor=Math.multiplyExact(factor,2)
            signal.throwIfCanceled()
            options.inSampleSize=factor;options.inJustDecodeBounds=false
            val preview=checkNotNull(BitmapFactory.decodeFile(source.path,options))
            val plan=if(f.profile=="E04"&&schema==NexusAnimationTakes.SCHEMA)
                meta.optString("plan").takeIf{NexusCorpusProtocol.sha.matches(it)} else null
            val caption=when{
                plan!=null->"Animation poster · "+meta.getInt("frames")+" frames at "+meta.getInt("fps")+" fps"
                f.mime=="image/apng"->"Animation poster"
                else->"Canvas"
            }
            Sample("$caption · $w × $h",preview,plan=plan,details=details)
        }
        "audio/wav","audio/x-wav"->{
            val wave=NexusResultSamples.wave(source,signal::throwIfCanceled)
            val structure=when(schema){
                "nexus.sound-arrangement/3"->if(meta.optString("clock")=="elapsed-sample/1")"Elapsed-time sound · ${meta.getJSONArray("plan").length()} section(s)" else "${meta.getInt("bars")} bars · ${meta.getInt("bpm")} bpm"+
                    (meta.optJSONObject("barDecisions")?.let{row->
                        " · bar memory used in ${row.getInt("selected")}/${row.getInt("compared")} comparisons"
                    }.orEmpty())
                "nexus.vocal-phrases/1"->"${NexusVoiceTimeline.count(meta)} vocal phrases"
                NexusVoiceDialoguePlan.POLICY->"${meta.getInt("speakers")} speakers · ${meta.getInt("turns")} dialogue turns"
                else->if(f.profile=="E06")"Voice" else "Sound"
            }
            Sample("$structure · "+String.format("%.2f s",wave.seconds)+" · ${wave.rate} Hz · ${wave.channels} ch · ${wave.bits}-bit",
                wave=wave,details=details)
        }
        "audio/flac","audio/x-flac"->{
            val extractor=android.media.MediaExtractor()
            try{
                extractor.setDataSource(source.path)
                val format=(0 until extractor.trackCount).map{extractor.getTrackFormat(it)}
                    .first{NexusSoundLibrary.audioMime(it.getString(android.media.MediaFormat.KEY_MIME).orEmpty())=="audio/flac"}
                val rate=format.getInteger(android.media.MediaFormat.KEY_SAMPLE_RATE)
                val channels=format.getInteger(android.media.MediaFormat.KEY_CHANNEL_COUNT)
                val time=if(format.containsKey(android.media.MediaFormat.KEY_DURATION))
                    " · "+String.format("%.2f s",format.getLong(android.media.MediaFormat.KEY_DURATION)/1_000_000.0) else ""
                Sample("Lossless FLAC · $rate Hz · $channels ch"+time,details=details)
            }finally{extractor.release()}
        }
        "model/gltf-binary"->{
            val mesh=NexusResultSamples.mesh(source,signal::throwIfCanceled)
            Sample("First primitive · ${mesh.vertices} vertices · ${mesh.triangles} triangles\n"+
                "File · ${mesh.materials} materials · ${mesh.skins} skins · ${mesh.animations} animations",
                mesh=mesh,details=details)
        }
        "text/plain"->{
            val passage=source.bufferedReader(Charsets.UTF_8).use{reader->
                val chars=CharArray(if(compact)160 else 900)
                val n=reader.read(chars)
                require(n>0)
                val end=if(chars[n-1].isHighSurrogate())n-1 else n
                String(chars,0,end)+if(reader.read()!=-1)"…" else ""
            }
            Sample("Writing candidate · opening passage",text=passage,details=details)
        }
        else->error("Unsupported preview")
    }
}

@Composable
private fun MeshStudy(mesh:NexusResultSamples.Mesh,compact:Boolean){
    var angle by remember(mesh){mutableFloatStateOf(23f)}
    Canvas(Modifier.fillMaxWidth().height(if(compact)108.dp else 216.dp)
        .background(NexusVisual.panel).semantics{contentDescription="Object-space wireframe, ${mesh.points.size/9} sampled triangles"}){
        val theta=angle*PI/180
        val s=sin(theta).toFloat();val c=cos(theta).toFloat()
        val p=mesh.points
        val side=size.minDimension*.65f
        fun xy(i:Int):Offset{
            val x=p[i]*c+p[i+2]*s
            val y=.94f*p[i+1]+.34f*(p[i+2]*c-p[i]*s)
            return center+Offset(x*side,-y*side)
        }
        for(i in p.indices step 9){
            val a=xy(i);val b=xy(i+3);val d=xy(i+6)
            val ink=NexusVisual.accent.copy(alpha=.65f)
            drawLine(ink,a,b);drawLine(ink,b,d);drawLine(ink,d,a)
        }
    }
    if(!compact){
        Text("Object space · ${mesh.points.size/9} sampled triangles",style=MaterialTheme.typography.labelSmall)
        Slider(value=angle,onValueChange={angle=it},valueRange=-180f..180f,
            modifier=Modifier.semantics{contentDescription="Rotate wireframe";stateDescription="${angle.roundToInt()} degrees"})
    }
}

@Composable
private fun AnimationLink(f:Artifact,plan:String){
    val host=LocalContext.current
    val app=host.applicationContext
    var pin by remember(f,plan){mutableStateOf<NexusPrivateReviewSource.Binding?>(null)}
    var target by remember(f,plan){mutableStateOf<NexusDirectorResultOpen.Target?>(null)}
    var error by remember(f,plan){mutableStateOf(false)}
    var retry by remember(f,plan){mutableIntStateOf(0)}
    LaunchedEffect(f,plan,retry){
        error=false;pin=null;target=null
        try{
            val exact=runInterruptible(Dispatchers.IO){
                val binding=NexusIntegratedExecutables.retainedBinding(app,"E04",f.producer)
                val retained=NexusIntegratedResults.sequence(app,binding,plan)
                require(binding.revision==f.revision&&retained.saved==f)
                NexusDirectorResultOpen.capture(binding,plan,retained)
            }
            target=exact;pin=exact.pin
        }catch(e:CancellationException){throw e}
        catch(_:Exception){error=true}
        catch(_:LinkageError){error=true}
    }
    val binding=pin
    val opened=target
    if(binding!=null&&opened!=null){
        var editReview by rememberSaveable(plan){mutableStateOf(false)}
        TextButton(onClick={editReview=!editReview}){Text(if(editReview)"Close cut review" else "Review the saved cuts")}
        if(editReview)NexusAnimationEditorialPanel(binding,plan,opened.selection)
        else AnimationPlayback(binding,plan,0,true,expectedSaved=f,expectedSelection=opened.selection)
        TextButton(onClick={
            try{
                host.startActivity(opened.intent(host))
            }catch(_:Exception){error=true}
        }){Text("Open this cut in Director")}
    }
    if(error){
        Text("The matching director revision or shot plan is unavailable. You can still export the original.",
            style=MaterialTheme.typography.bodySmall)
        TextButton(onClick={retry++}){Text("Check again")}
    }
}

/** Shelves never parse multi-megabyte originals in the background. Results
 * offer explicit, cancellable verification regardless of original size. */
@Composable
internal fun NexusResultPreview(f:Artifact,compact:Boolean=false){
    val app=LocalContext.current.applicationContext
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var active by remember(lifecycle){mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))}
    DisposableEffect(lifecycle){
        val observer=LifecycleEventObserver{_,_->active=lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)}
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer)}
    }
    if(!active)return
    val automatic=f.bytes<=if(compact)1024L*1024 else 8L*1024*1024
    var requested by remember(f,compact){mutableStateOf(automatic)}
    var attempt by remember(f){mutableIntStateOf(0)}
    var details by rememberSaveable(f.locator){mutableStateOf(false)}
    if(requested){
        val signal=remember(f,compact,attempt){CancellationSignal()}
        DisposableEffect(signal){onDispose{signal.cancel()}}
        var sample by remember(signal){mutableStateOf<Sample?>(null)}
        var failed by remember(signal){mutableStateOf(false)}
        LaunchedEffect(signal){
            try{
                sample=readResultWindow{inspect(app,f,compact,signal)}
            }catch(cancel:CancellationException){throw cancel}
            catch(_:Exception){failed=true}
            catch(_:OutOfMemoryError){failed=true}
            catch(_:StackOverflowError){failed=true}
        }
        val value=sample
        if(value!=null){
            value.bitmap?.let{poster->
                BoxWithConstraints(Modifier.fillMaxWidth()){
                    val target=(maxWidth.value*poster.height/ poster.width).coerceIn(88f,if(compact)120f else 352f)
                    Image(poster.asImageBitmap(),f.name,contentScale=ContentScale.Fit,
                        modifier=Modifier.fillMaxWidth().height(target.dp).background(NexusVisual.imageBackdrop))
                }
            }
            value.wave?.let{wave->
                Canvas(Modifier.fillMaxWidth().height(if(compact)68.dp else 104.dp).background(NexusVisual.panel)
                    .semantics{contentDescription="Sampled peak amplitude across the recording"}){
                    val width=size.width/wave.peaks.size
                    drawLine(NexusVisual.border,Offset(0f,center.y),Offset(size.width,center.y))
                    for(i in wave.peaks.indices){
                        val x=(i+.5f)*width;val height=wave.peaks[i]*size.height*.45f
                        drawLine(NexusVisual.accent,Offset(x,center.y-height),Offset(x,center.y+height),width*.7f)
                    }
                }
                if(!compact)Text("Sampled peaks · all channels",style=MaterialTheme.typography.labelSmall,color=NexusVisual.muted)
            }
            value.mesh?.let{MeshStudy(it,compact)}
            value.text?.takeIf{it.isNotBlank()}?.let{
                Text(it,style=MaterialTheme.typography.bodyMedium,maxLines=if(compact)4 else 12,overflow=TextOverflow.Ellipsis)
            }
            Text(value.caption,style=MaterialTheme.typography.bodySmall,color=NexusVisual.silver,
                maxLines=if(compact)2 else Int.MAX_VALUE,overflow=TextOverflow.Ellipsis)
            if(!compact)value.plan?.let{AnimationLink(f,it)}
        }else if(failed){
            Text("No verified preview available.",style=MaterialTheme.typography.bodySmall,color=NexusVisual.muted)
            if(!compact)TextButton(onClick={attempt++}){Text("Retry preview")}
        }else{
            LinearProgressIndicator(Modifier.fillMaxWidth())
            if(!compact)TextButton(onClick={requested=false}){Text("Stop preview")}
        }
        if(!compact&&details&&value!=null){
            if(value.details.isEmpty())Text("No direct dependency pins recorded in this view.",style=MaterialTheme.typography.bodySmall)
            else SelectionContainer{Text(value.details.joinToString("\n"),style=MaterialTheme.typography.bodySmall)}
        }
    }else if(!compact){
        TextButton(onClick={requested=true}){Text("Verify and preview · "+NexusDownloadMeter.size(f.bytes))}
    }
    if(!compact){
        TextButton(onClick={details=!details}){Text(if(details)"Hide provenance" else "Provenance")}
        if(details)SelectionContainer{
            Text("Output SHA-256 · "+f.sha+"\nProducer · "+f.namespace+"\nRevision · "+f.revision+"\nExecutable SHA-256 · "+f.producer,
                style=MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
internal fun NexusResultComparison(
    host:NexusExecutableResultsActivity,profile:String,reference:String,other:String,projectName:(String?)->String,
    dismiss:()->Unit
){
    var pair by remember(reference,other){mutableStateOf<Pair<Artifact,Artifact>?>(null)}
    var unavailable by remember(reference,other){mutableStateOf(false)}
    var message by remember{mutableStateOf("")}
    var opening by remember{mutableStateOf(false)}
    val scope=rememberCoroutineScope()
    LaunchedEffect(reference,other){
        try{
            pair=runInterruptible(Dispatchers.IO){
                val a=NexusResultReference.reopen(host,profile,reference)
                val b=NexusResultReference.reopen(host,profile,other)
                require(a.locator!=b.locator)
                a to b
            }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){unavailable=true}
    }
    Dialog(onDismissRequest=dismiss,properties=androidx.compose.ui.window.DialogProperties(usePlatformDefaultWidth=false)){
        Surface(color=NexusVisual.canvas,modifier=Modifier.fillMaxSize()){
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal=16.dp)){
                Row(verticalAlignment=androidx.compose.ui.Alignment.CenterVertically){
                    Text("Compare outputs",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
                    TextButton(onClick=dismiss){Text("Close")}
                }
                val ready=pair
                if(unavailable)Text("One of these exact revisions is no longer available. Choose another reference.")
                else if(ready==null)LinearProgressIndicator(Modifier.fillMaxWidth())
                else{
                    val (first,second)=ready
                    Text(if(first.sha==second.sha)"Same recorded byte digest" else "Different recorded bytes",
                        style=MaterialTheme.typography.labelLarge,color=NexusVisual.accent)
                    val audio=first.mime=="audio/wav"&&second.mime=="audio/wav"&&profile in setOf("E05","E06")
                    val pixels=first.mime=="image/png"&&second.mime=="image/png"&&profile in setOf("E01","E02")
                    Text(if(first.producer==second.producer)"Same producer edition · owner review only"
                         else "Different producer editions · owner review only, not a qualification",
                        style=MaterialTheme.typography.bodySmall)
                    if(message.isNotEmpty())Text(message,color=NexusVisual.error)
                    @Composable fun Side(label:String,file:Artifact,token:String,modifier:Modifier){
                        Column(modifier.padding(vertical=12.dp),verticalArrangement=Arrangement.spacedBy(4.dp)){
                            Text(label+"  /  "+projectName(file.project),style=MaterialTheme.typography.labelMedium,color=NexusVisual.accent)
                            Text(file.name,style=MaterialTheme.typography.titleMedium)
                            Text(java.text.DateFormat.getDateTimeInstance().format(java.util.Date(file.created))+
                                " · "+file.revision.take(12),style=MaterialTheme.typography.bodySmall)
                            NexusResultPreview(file)
                            OutlinedButton(enabled=!opening,onClick={
                                opening=true;message=""
                                scope.launch{
                                    try{
                                        runInterruptible(Dispatchers.IO){require(NexusResultReference.reopen(host,profile,token)==file)}
                                        NexusFileOpen.open(host,NexusGeneratedAudioPlayback.openUri(host,file),
                                            if(file.mime=="application/json")"text/plain" else file.mime,
                                            file.name+"."+file.file.substringAfterLast('.'))
                                    }catch(e:CancellationException){throw e}
                                    catch(_:Exception){message="Could not reopen the selected original."}
                                    finally{opening=false}
                                }
                            }){Text(if(file.mime=="audio/wav")"Listen to $label" else "Open $label")}
                        }
                    }
                    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)){
                        if(audio||pixels)Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())){
                            if(audio)NexusSoundResultReview(first,second)
                            if(audio&&profile=="E06")NexusVoiceRetakePanel(first,second)
                            if(audio&&profile=="E05")NexusSoundRetakePanel(first,second)
                            if(pixels)NexusImageDetailReview(first,second)
                            HorizontalDivider()
                            Side("A",first,reference,Modifier.fillMaxWidth())
                            HorizontalDivider()
                            Side("B",second,other,Modifier.fillMaxWidth())
                        }
                        else if(maxWidth>=540.dp)Row(Modifier.fillMaxSize().verticalScroll(rememberScrollState()),
                            horizontalArrangement=Arrangement.spacedBy(20.dp)){
                            Side("A",first,reference,Modifier.weight(1f))
                            Side("B",second,other,Modifier.weight(1f))
                        }else Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState())){
                            Side("A",first,reference,Modifier.fillMaxWidth())
                            HorizontalDivider()
                            Side("B",second,other,Modifier.fillMaxWidth())
                        }
                    }
                }
            }
        }
    }
}
