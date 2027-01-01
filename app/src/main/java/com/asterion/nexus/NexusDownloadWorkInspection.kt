package com.asterion.nexus

import android.content.Context
import android.media.MediaPlayer
import android.net.Uri
import android.view.Surface
import android.view.SurfaceHolder
import android.view.SurfaceView
import androidx.compose.ui.viewinterop.AndroidView
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlocal.office.core.FgDownloadNetwork
import com.azrael.galleryflow.GalleryListing
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import java.io.File
import java.net.URL
import org.json.JSONObject

private typealias DownloadWork = NexusDownloadV11Contract.Work
private typealias DownloadReceipt = NexusDownloadV11Contract.Receipt

private fun facts(raw:String)=runCatching{JSONObject(raw)}.getOrDefault(JSONObject())
private fun JSONObject.label(vararg fields:String)=fields.firstNotNullOfOrNull{field->
    optString(field).takeIf{it.isNotBlank()&&it!="null"&&!it.startsWith("http://")&&!it.startsWith("https://")}
}.orEmpty()
private data class DownloadSample(val url:String,val mime:String,val referer:String,val originals:Set<String>)
private fun sample(work:DownloadWork,family:String="audio"):DownloadSample?{
    val m=facts(work.metadata).optJSONObject("downloadPreview")?:return null
    if(m.optString("evidence")!="selected-publisher-preview")return null
    val url=m.optString("url")
    val type=m.optString("mime")
    if(!url.startsWith("https://")||!GalleryListing.retainable(url)||!type.startsWith("$family/"))return null
    if(work.members.any{it.url==url})return null
    return DownloadSample(url,type,m.optString("referer"),work.members.map{it.url}.toSet())
}

internal object NexusDownloadSamples{
    data class State(val id:String="",val loading:Boolean=false,val playing:Boolean=false,
                     val position:Int=0,val duration:Int=0,val error:String?=null,
                     val video:Boolean=false,val width:Int=0,val height:Int=0)
    val state=MutableStateFlow(State())
    private val scope=CoroutineScope(SupervisorJob()+Dispatchers.Main.immediate)
    private var job:Job?=null
    private var player:MediaPlayer?=null
    private var cached:File?=null
    private var generation=0L
    private var videoOwner:String?=null
    private var videoSurface:Surface?=null
    private var seeking=false
    private var nextSeek:Int?=null
    fun output(id:String,surface:Surface?,detaching:Surface?=null){
        if(surface==null&&(videoOwner!=id||detaching!=null&&detaching!==videoSurface))return
        videoOwner=if(surface==null)null else id
        videoSurface=surface
        if(state.value.id==id&&state.value.video)player?.let{p->
            try{p.setSurface(surface?.takeIf{it.isValid})}catch(_:IllegalStateException){/* decoder concurrently released */}
        }
    }
    fun seek(id:String,millis:Int){
        if(state.value.id!=id||state.value.loading||state.value.duration<=0)return
        val target=millis.coerceIn(0,state.value.duration)
        state.value=state.value.copy(position=target)
        if(seeking){nextSeek=target;return}
        player?.let{seeking=true;it.seekTo(target)}
    }
    fun stop(){
        generation++
        seeking=false;nextSeek=null
        job?.cancel();job=null
        player?.release();player=null
        cached?.delete();cached=null
        state.value=State()
    }
    fun toggle(c:Context,w:DownloadWork,family:String="audio"){
        if(state.value.id==w.id&&state.value.video==(family=="video")){
            if(state.value.loading){stop();return}
            val p=player
            if(p!=null){if(p.isPlaying)p.pause() else p.start();state.value=state.value.copy(playing=p.isPlaying);return}
        }
        stop()
        val declared=sample(w,family)?:return
        val ticket=generation
        state.value=State(w.id,loading=true,video=family=="video")
        // The owner knows the temporary pathname before entering the
        // interruptible dispatcher, including cancellation during dispatch.
        val file=File(c.cacheDir,"download-sample-"+java.util.UUID.randomUUID()+".part")
        job=scope.launch{
            try{
                runInterruptible(Dispatchers.IO){fetch(c.applicationContext,declared,file)}
                if(ticket!=generation)return@launch
                cached=file
                val p=MediaPlayer();player=p
                p.setDataSource(file.absolutePath)
                if(family=="video"&&videoOwner==w.id)p.setSurface(videoSurface?.takeIf{it.isValid})
                p.setOnVideoSizeChangedListener{_,width,height->if(ticket==generation&&width>0&&height>0)state.value=state.value.copy(width=width,height=height)}
                p.setOnPreparedListener{if(ticket==generation){it.start();state.value=state.value.copy(playing=true,loading=false,
                    duration=it.duration,width=it.videoWidth.takeIf{w->w>0}?:state.value.width,height=it.videoHeight.takeIf{h->h>0}?:state.value.height)}}
                p.setOnSeekCompleteListener{if(ticket==generation){
                    val pending=nextSeek;nextSeek=null
                    if(pending!=null)it.seekTo(pending)
                    else {seeking=false;state.value=state.value.copy(position=it.currentPosition)}
                }}
                p.setOnCompletionListener{if(ticket==generation)stop()}
                p.setOnErrorListener{_,_,_->if(ticket==generation){stop();state.value=State(w.id,error="Preview unavailable",video=family=="video")};true}
                p.prepareAsync()
                while(ticket==generation){
                    delay(300)
                    if(!state.value.loading&&player===p)state.value=state.value.copy(position=if(seeking)state.value.position else p.currentPosition,duration=p.duration,playing=p.isPlaying)
                }
            }catch(cancel:CancellationException){throw cancel}
            catch(_:Exception){if(ticket==generation){stop();state.value=State(w.id,error="Preview unavailable",video=family=="video")}}
            finally{if(file!=cached)file.delete()}
        }
    }
    private fun fetch(c:Context,s:DownloadSample,out:File):File{
        try{
            FgDownloadNetwork.begin(c).use{
                var url=s.url
                repeat(9){
                    require(url.startsWith("https://")&&GalleryListing.retainable(url)&&url !in s.originals)
                    val http=FgDownloadNetwork.open(c,URL(url))
                    try{
                        http.instanceFollowRedirects=false
                        http.connectTimeout=15000;http.readTimeout=15000
                        if(s.referer.startsWith("https://")&&GalleryListing.retainable(s.referer))http.setRequestProperty("Referer",s.referer)
                        val code=http.responseCode
                        if(code in 300..399){url=URL(URL(url),http.getHeaderField("Location")?:error("Missing redirect")).toString();return@repeat}
                        require(code==200&&http.contentType?.substringBefore(';')?.startsWith(s.mime.substringBefore('/')+"/")==true)
                        val capacity=c.cacheDir.usableSpace/2
                        val extent=http.contentLengthLong
                        require(capacity>0&&(extent<0||extent<=capacity))
                        var count=0L
                        http.inputStream.use{input->out.outputStream().use{output->
                            val buffer=ByteArray(64*1024)
                            while(true){
                                FgDownloadNetwork.checkCurrentIfScoped()
                                if(Thread.currentThread().isInterrupted)throw InterruptedException()
                                val n=input.read(buffer);if(n<0)break
                                count+=n;require(count<=capacity)
                                output.write(buffer,0,n)
                            }
                        }}
                        require(count>0&&(extent<0||extent==count))
                        return out
                    }finally{http.disconnect()}
                }
                error("Preview redirects")
            }
        }catch(e:Throwable){out.delete();throw e}
    }
}
private suspend fun openReceipt(c:Context,r:DownloadReceipt,onOpen:(Uri,String,String,Int)->Unit){
    val opened=runInterruptible(Dispatchers.IO){
        FgDownloadNetwork.begin(c).use{NexusDownloadV11Library.open(c,r){Thread.currentThread().isInterrupted}}
    }
    NexusDownloadSamples.stop()
    onOpen(opened.uri,opened.mime,opened.name,-1)
}
@Composable internal fun NexusDownloadTrackPlay(work:DownloadWork,modifier:Modifier=Modifier,
    onOpen:((Uri,String,String,Int)->Unit)?=null){
    val c=LocalContext.current
    val scope=rememberCoroutineScope()
    val state by NexusDownloadSamples.state.collectAsState()
    var failure by remember(work.id){mutableStateOf(false)}
    Box(modifier.clickable{
        failure=false
        scope.launch {
            try{
                val exact=runInterruptible(Dispatchers.IO){NexusDownloadV11Store(c).use{it.inspect(work.id)}}
                if(exact!=null&&sample(exact.work)!=null)NexusDownloadSamples.toggle(c,exact.work)
                else {
                    val receipt=exact?.members.orEmpty().flatMap{m->m.receipts}.distinct().singleOrNull()
                    if(receipt!=null)openReceipt(c,receipt,onOpen?:{uri,mime,name,_->
                        var owner:Context=c
                        while(owner !is android.app.Activity&&owner is android.content.ContextWrapper)owner=owner.baseContext
                        val activity=owner as? android.app.Activity?:error("Gallery unavailable")
                        NexusFileOpen.openSaved(activity,uri,mime,name)
                    }) else failure=true
                }
            }catch(e:CancellationException){throw e}catch(_:Exception){failure=true}
        }
    },contentAlignment=Alignment.Center){
        Text(if(failure||state.id==work.id&&state.error!=null)"—" else if(state.id==work.id&&state.playing)"Ⅱ" else if(state.id==work.id&&state.loading)"…" else "▷",
            color=NexusVisual.accent,fontSize=24.sp)
    }
}
@Composable internal fun NexusDownloadTrackProgress(work:DownloadWork,modifier:Modifier=Modifier){
    val state by NexusDownloadSamples.state.collectAsState()
    if(state.id==work.id){
        if(state.loading)LinearProgressIndicator(modifier.height(1.dp),color=NexusVisual.accent)
        else if(state.duration>0)LinearProgressIndicator(progress={state.position.toFloat()/state.duration},modifier=modifier.height(1.dp),color=NexusVisual.accent)
        else state.error?.let{Text(it,modifier,color=NexusVisual.muted,fontSize=11.sp)}
    }
}

/** An explicitly designated sample is fetched through the same authenticated
 * route, then decoded from private temporary storage. The full unverified
 * original is never used as a fallback. Controls act on the real decoder. */
@Composable private fun DownloadVideoPreview(work:DownloadWork){
    val c=LocalContext.current
    val current by NexusDownloadSamples.state.collectAsState()
    val active=current.id==work.id&&current.video
    val available=sample(work,"video")!=null
    DisposableEffect(work.id){
        onDispose{
            NexusDownloadSamples.output(work.id,null)
            if(NexusDownloadSamples.state.value.let{it.id==work.id&&it.video})NexusDownloadSamples.stop()
        }
    }
    val ratio=if(active&&current.width>0&&current.height>0)current.width.toFloat()/current.height else 16f/9
    BoxWithConstraints(Modifier.fillMaxWidth().heightIn(min=120.dp,max=420.dp),contentAlignment=Alignment.Center){
        val width=minOf(maxWidth,420.dp*ratio)
        Box(Modifier.width(width).aspectRatio(ratio),contentAlignment=Alignment.Center){
            if(active&&current.error==null){
                AndroidView(factory={context->SurfaceView(context).apply{
                    holder.addCallback(object:SurfaceHolder.Callback{
                        override fun surfaceCreated(holder:SurfaceHolder){NexusDownloadSamples.output(work.id,holder.surface)}
                        override fun surfaceChanged(holder:SurfaceHolder,format:Int,width:Int,height:Int){NexusDownloadSamples.output(work.id,holder.surface)}
                        override fun surfaceDestroyed(holder:SurfaceHolder){NexusDownloadSamples.output(work.id,null,holder.surface)}
                    })
                }},modifier=Modifier.fillMaxSize())
            }else NexusDownloadPreview(work,Modifier.fillMaxSize(),false)
            if(available&&(!active||!current.playing)){
                Text(if(active&&current.loading)"…" else "▷",Modifier.clickable{NexusDownloadSamples.toggle(c,work,"video")}
                    .padding(22.dp),color=NexusVisual.text,fontSize=34.sp)
            }
        }
    }
    if(!available)Text("Publisher preview unavailable",color=NexusVisual.muted,fontSize=13.sp)
    else if(active&&current.error!=null)Text(current.error.orEmpty(),color=NexusVisual.error)
    else if(active){
        if(current.loading)LinearProgressIndicator(Modifier.fillMaxWidth().height(1.dp),color=NexusVisual.accent)
        else if(current.duration>0){
            val duration=current.duration
            val progress=current.position.toFloat()/duration
            Box(Modifier.fillMaxWidth().height(24.dp).pointerInput(work.id,duration){
                detectTapGestures{p->if(size.width>0)NexusDownloadSamples.seek(work.id,(p.x/size.width*duration).toInt())}
            },contentAlignment=Alignment.Center){
                LinearProgressIndicator(progress={progress.coerceIn(0f,1f)},modifier=Modifier.fillMaxWidth().height(1.dp),color=NexusVisual.accent)
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically){
                TextButton(onClick={NexusDownloadSamples.seek(work.id,NexusDownloadSamples.state.value.position-10000)}){Text("−10")}
                TextButton(onClick={NexusDownloadSamples.toggle(c,work,"video")}){Text(if(current.playing)"Ⅱ" else "▷")}
                TextButton(onClick={NexusDownloadSamples.seek(work.id,NexusDownloadSamples.state.value.position+10000)}){Text("+10")}
            }
            fun stamp(ms:Int)=android.text.format.DateUtils.formatElapsedTime(ms.coerceAtLeast(0).toLong()/1000)
            Text(stamp(current.position)+" / "+stamp(duration),color=NexusVisual.muted,fontSize=12.sp)
        }
    }
}

/** Local preview transform only: prepared pixels retain their true
 * aspect ratio, and a one-finger drag at fit belongs to the member pager.
 * Pinch and zoomed panning instead take ownership locally. */
@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable private fun DownloadZoomPreview(
    identity:String,modifier:Modifier=Modifier,onOpen:(()->Unit)?=null,
    onZoom:(Boolean)->Unit={},content:@Composable (Modifier)->Unit
){
    var viewport by remember(identity){mutableStateOf(IntSize.Zero)}
    var scale by remember(identity){mutableFloatStateOf(1f)}
    var pan by remember(identity){mutableStateOf(Offset.Zero)}
    val latestOpen by rememberUpdatedState(onOpen)
    val latestZoom by rememberUpdatedState(onZoom)
    fun transform(newScale:Float,newPan:Offset){
        scale=newScale.coerceIn(1f,8f)
        if(scale<=1.001f){
            scale=1f;pan=Offset.Zero
        }else{
            val maxX=viewport.width*(scale-1)/2f
            val maxY=viewport.height*(scale-1)/2f
            pan=Offset(newPan.x.coerceIn(-maxX,maxX),newPan.y.coerceIn(-maxY,maxY))
        }
        latestZoom(scale>1f)
    }
    val gestures=rememberTransformableState{factor,delta,_->
        if(factor.isFinite()&&delta.x.isFinite()&&delta.y.isFinite()){
            val next=(scale*factor).coerceIn(1f,8f)
            transform(next,pan*(next/scale)+delta)
        }
    }
    val accessibility=if(onOpen!=null)Modifier.semantics{
        role=Role.Button
        onClick(label="Open verified original"){latestOpen?.invoke();true}
    }else Modifier
    Box(modifier.clipToBounds().onSizeChanged{ viewport=it;transform(scale,pan)}
        .then(accessibility)
        .transformable(state=gestures,canPan={scale>1f},lockRotationOnZoomPan=true)
        .pointerInput(identity){detectTapGestures(
            onTap={if(scale<=1f)latestOpen?.invoke()},
            onDoubleTap={point->
                if(scale>1f)transform(1f,Offset.Zero)
                else{
                    val centre=Offset(size.width/2f,size.height/2f)
                    transform(2.5f,(centre-point)*1.5f)
                }
            }
        )},contentAlignment=Alignment.Center){
        content(Modifier.fillMaxSize().graphicsLayer(scaleX=scale,scaleY=scale,translationX=pan.x,translationY=pan.y))
    }
}
@Composable
internal fun NexusDownloadWorkInspection(workId:String,onOpen:(Uri,String,String,Int)->Unit,onClose:()->Unit,
    onViewArtist:(DownloadWork)->Unit={},onFindSimilar:(DownloadWork)->Unit={}){
    val c=LocalContext.current
    val scope=rememberCoroutineScope()
    var snapshot by remember(workId){mutableStateOf<NexusDownloadV11Store.Inspection?>(null)}
    var torrentProgress by remember(workId){mutableStateOf<List<JSONObject>>(emptyList())}
    var failure by rememberSaveable(workId){mutableStateOf<String?>(null)}
    var busy by remember(workId){mutableStateOf(false)}
    var update by remember(workId){mutableIntStateOf(0)}
    val changes=remember(workId){mutableStateMapOf<String,String?>()}
    LaunchedEffect(workId,update){
        while(isActive){
            try{
                val observed=runInterruptible(Dispatchers.IO){
                    val inspected=NexusDownloadV11Store(c).use{it.inspect(workId)}
                    val progress=inspected?.work?.takeIf{it.module=="Torrents"}?.let{NexusDownloadV11Torrents.progress(c,it)}.orEmpty()
                    inspected to progress
                }
                snapshot=observed.first;torrentProgress=observed.second
            }
            catch(e:CancellationException){throw e}catch(_:Exception){torrentProgress=emptyList();failure="Work details unavailable"}
            delay(1800)
        }
    }
    val data=snapshot
    Column(Modifier.fillMaxSize().background(NexusVisual.canvas).safeDrawingPadding()){
        Row(Modifier.fillMaxWidth().padding(20.dp),verticalAlignment=Alignment.CenterVertically){
            Text("‹",Modifier.clickable{onClose()},color=NexusVisual.accent,fontSize=32.sp)
            Spacer(Modifier.weight(1f))
            Text(data?.work?.module.orEmpty(),color=NexusVisual.muted)
        }
        if(data==null){Text(failure?:"Loading publication…",Modifier.padding(24.dp),color=NexusVisual.muted);return@Column}
        val work=data.work
        val meta=facts(work.metadata)
        val rows=data.members
        val current=rows.flatMap{it.receipts}.distinct()
        val previous=data.previousBooks.flatMap{listOf(it.receipt)}.distinct().filterNot{it in current}
        val receipts=current+previous
        val owned=data.status.verified
        val modules by produceState(emptyList<String>(),workId){try{value=runInterruptible(Dispatchers.IO){NexusDownloadV11Store(c).use{it.modules().minus("Torrents")}}}catch(e:CancellationException){throw e}catch(_:Exception){}}
        val admission by produceState<NexusGameInstall.Admission?>(null,workId,owned){if(work.module=="Games"||work.module=="Torrents")try{value=runInterruptible(Dispatchers.IO){NexusGameInstall.admission(c,workId)}}catch(e:CancellationException){throw e}catch(_:Exception){}}
        fun action(block:suspend ()->Unit){
            if(busy)return
            busy=true;failure=null
            scope.launch{try{block();update++}catch(e:CancellationException){throw e}catch(_:Exception){failure="Unable to complete this operation"}finally{busy=false}}
        }
        fun open(r:DownloadReceipt)=action{openReceipt(c,r,onOpen)}
        LazyColumn(Modifier.weight(1f),contentPadding=PaddingValues(horizontal=20.dp,vertical=8.dp),
            verticalArrangement=Arrangement.spacedBy(14.dp)){
            item{
                if(work.module in setOf("Artworks","Cosplays")&&rows.isNotEmpty()){
                    val pager=rememberPagerState{rows.size}
                    var zoomedMember by remember(workId){mutableStateOf<String?>(null)}
                    val activeMember=rows.getOrNull(pager.currentPage)?.member?.id
                    val pagerHeight=(androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp.dp-150.dp).coerceAtLeast(220.dp)
                    HorizontalPager(state=pager,modifier=Modifier.fillMaxWidth().height(pagerHeight),
                        userScrollEnabled=zoomedMember!=activeMember||zoomedMember==null,key={rows[it].member.id}){index->
                        val row=rows[index]
                        val output=row.receipts.singleOrNull()
                        DownloadZoomPreview(row.member.id,Modifier.fillMaxSize(),
                            onOpen=output?.let{r->{open(r)}},
                            onZoom={zoom->if(zoom)zoomedMember=row.member.id else if(zoomedMember==row.member.id)zoomedMember=null}){image->
                            var available by remember(row.member.id){mutableStateOf(false)}
                            Box(image,contentAlignment=Alignment.Center){
                                NexusDownloadMemberPreview(work,row.member,Modifier.fillMaxSize()){available=it}
                                if(!available)Text(if(output!=null)"Open verified original" else "Preview unavailable",color=NexusVisual.muted)
                            }
                        }
                    }
                    Text("${pager.currentPage+1} / ${rows.size}",color=NexusVisual.muted)
                }else if(work.module in setOf("Hentai","Porn")||sample(work,"video")!=null)DownloadVideoPreview(work)
                else NexusDownloadPreview(work,Modifier.fillMaxWidth().height(if(work.module=="Books")310.dp else 235.dp),false)
                Text(work.title,color=NexusVisual.text,style=MaterialTheme.typography.headlineSmall)
                val attribution=meta.label("creator","artist","series","publisher")
                if(attribution.isNotBlank())Text(attribution,color=NexusVisual.muted)
                val details=listOf(meta.label("language"),meta.label("gamePlatform","platform"),meta.label("genre","kind")).filter(String::isNotBlank)
                if(details.isNotEmpty())Text(details.joinToString("  ·  "),color=NexusVisual.muted)
                meta.label("description","summary").takeIf(String::isNotBlank)?.let{Text(it,color=NexusVisual.text)}
                if(work.module=="Audio"){
                    Row(verticalAlignment=Alignment.CenterVertically){
                        NexusDownloadTrackPlay(work,Modifier.size(48.dp),onOpen)
                        Text(if(sample(work)!=null)"Publisher preview" else if(receipts.isNotEmpty())"Play in Gallery" else "Preview unavailable",color=NexusVisual.muted)
                    }
                    NexusDownloadTrackProgress(work,Modifier.fillMaxWidth())
                }
                if(data.status.total>0){
                    Text("$owned / ${data.status.total} verified ${if(work.completeInventory)"" else "known "}parts",color=NexusVisual.muted)
                    LinearProgressIndicator(progress={owned.toFloat()/data.status.total},modifier=Modifier.fillMaxWidth().height(1.dp),color=NexusVisual.accent)
                }
                val allBytes=rows.map{it.member.bytes}
                if(allBytes.isNotEmpty()&&allBytes.all{it!=null}){
                    val pending=rows.filter{it.receipts.isEmpty()&&it.wanted&&!it.unavailable}.sumOf{it.member.bytes?:0L}
                    Text("Selected missing · "+android.text.format.Formatter.formatShortFileSize(c,pending),color=NexusVisual.muted)
                }
                val native=torrentProgress.maxByOrNull{it.optLong("updated")}
                if(native!=null){
                    val wanted=native.optLong("wantedBytes",-1)
                    val verified=native.optLong("verifiedBytes",-1)
                    if(wanted>0&&verified in 0..wanted){
                        Text("Native pieces verified · "+android.text.format.Formatter.formatShortFileSize(c,verified)+
                            " / "+android.text.format.Formatter.formatShortFileSize(c,wanted),color=NexusVisual.muted)
                        LinearProgressIndicator(progress={(verified.toDouble()/wanted).toFloat()},modifier=Modifier.fillMaxWidth().height(1.dp),color=NexusVisual.accent)
                    }
                    val live=data.status.state=="in-progress"&&System.currentTimeMillis()-native.optLong("updated") in 0..12_000L
                    if(live){
                        val peers=native.optInt("peers",-1);val rate=native.optLong("rate",-1)
                        Text(listOfNotNull(peers.takeIf{it>=0}?.let{"$it peers"},
                            rate.takeIf{it>=0}?.let{android.text.format.Formatter.formatShortFileSize(c,it)+"/s"}).joinToString(" · "),color=NexusVisual.muted)
                    }else Text("Last recorded transfer; not a current speed",color=NexusVisual.muted,fontSize=12.sp)
                }
                if(data.status.stagedBytes>0)Text("Staged · "+android.text.format.Formatter.formatShortFileSize(c,data.status.stagedBytes),color=NexusVisual.muted)
                if(data.status.state=="in-progress")Text("Acquiring",color=NexusVisual.accent)
                if(failure!=null)Text(failure.orEmpty(),color=NexusVisual.error)
                if(data.status.error!=null){Text("Acquisition needs attention",color=NexusVisual.error)
                    TextButton(onClick={action{runInterruptible(Dispatchers.IO){NexusDownloadV11Store(c).use{it.retryInspectedWork(workId)};NexusDownloadV11Runtime.kick(c,work.module)}}}){Text("Retry")}}
                if(work.module!="Torrents"){
                    if(data.status.state!="complete"&&data.status.state!="removed")TextButton(enabled=!busy,onClick={action{runInterruptible(Dispatchers.IO){NexusDownloadV11Runtime.selectUser(c,work){Thread.currentThread().isInterrupted}}}}){
                        Text(if(owned>0)"Acquire missing parts" else "Acquire")
                    }
                    if(receipts.size==1)TextButton(enabled=!busy,onClick={open(receipts.single())}){Text(when(work.module){"Books"->"Read";"3D Assets"->"Inspect model";else->"Open in Gallery"})}
                    if(admission!=null)TextButton(enabled=!busy,onClick={NexusGameInstall.open(c,checkNotNull(admission))}){Text("Install on Android")}
                    if(attribution.isNotBlank()&&work.module in setOf("Artworks","Cosplays","Audio"))TextButton(onClick={onViewArtist(work)}){Text("View artist")}
                }else if(rows.isEmpty())TextButton(enabled=!busy,onClick={action{runInterruptible(Dispatchers.IO){NexusDownloadV11Runtime.selectUser(c,work){Thread.currentThread().isInterrupted}}}}){Text("Resolve inventory")}
                if(work.module=="Torrents"&&changes.isNotEmpty()){
                    val selected=rows.filter{r->if(changes.containsKey(r.member.id))changes[r.member.id]!=null else r.wanted||r.receipts.isNotEmpty()}
                    Text("${selected.size} selected · "+android.text.format.Formatter.formatShortFileSize(c,selected.sumOf{it.member.bytes?:0L}),color=NexusVisual.accent)
                    TextButton(enabled=!busy,onClick={val pending=changes.toMap();action{
                        runInterruptible(Dispatchers.IO){NexusDownloadV11Store(c).use{it.overrideTorrentChoices(work,pending)};NexusDownloadV11Runtime.kick(c,"Torrents")};changes.clear()
                    }}){Text("Apply selection")}
                }
            }
            if(work.module=="Torrents"||receipts.size>1||work.module in setOf("Artworks","Cosplays"))items(rows,key={it.member.id}){row->
                val m=row.member
                val destination=if(changes.containsKey(m.id))changes[m.id] else m.destinationModule.takeIf{row.wanted}
                var choosing by remember(m.id){mutableStateOf(false)}
                Column(Modifier.fillMaxWidth().padding(vertical=4.dp)){
                    Text(m.name,color=NexusVisual.text,maxLines=2)
                    Text(listOfNotNull(m.bytes?.let{android.text.format.Formatter.formatShortFileSize(c,it)},destination,
                        if(row.receipts.isNotEmpty())"In Gallery" else if(row.stagedBytes>0)"Staged" else null).joinToString(" · "),color=NexusVisual.muted,fontSize=12.sp)
                    if(row.receipts.isNotEmpty())row.receipts.forEach{r->TextButton(enabled=!busy,onClick={open(r)}){Text("Open")}}
                    else if(work.module=="Torrents"&&!row.unavailable){
                        Row(verticalAlignment=Alignment.CenterVertically){
                            TextButton(onClick={if(destination!=null)changes[m.id]=null else choosing=true}){Text(if(destination!=null)"✓ Selected" else "Select")}
                            if(destination!=null)TextButton(onClick={choosing=true}){Text("Destination")}
                            DropdownMenu(expanded=choosing,onDismissRequest={choosing=false}){
                                modules.forEach{target->DropdownMenuItem(text={Text(target)},onClick={changes[m.id]=target;choosing=false})}
                            }
                        }
                    }
                }
            }
            if(previous.isNotEmpty())items(previous,key={"prior:"+it.remoteId}){receipt->
                TextButton(enabled=!busy,onClick={open(receipt)}){Text("Read retained edition")}
            }
        }
    }
}
