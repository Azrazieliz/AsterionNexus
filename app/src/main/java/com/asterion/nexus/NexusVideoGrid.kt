package com.asterion.nexus

import android.graphics.Bitmap
import android.net.Uri
import android.view.View
import android.view.accessibility.AccessibilityManager
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.openlocal.office.core.FgMediaPreview
import com.openlocal.office.core.FgVideoTiming
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridItemSpan
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.items
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** Only a sufficiently visible item nearest the viewport centre can play.
 * Stable input order breaks the tie between equally centred columns. */
internal object NexusVideoViewportPolicy{
    data class Candidate(val key:String,val top:Int,val height:Int)
    fun measured(keys:List<String>,index:Int,key:Any?,top:Int,height:Int):Candidate?=
        keys.getOrNull(index)?.takeIf{it==key}?.let{Candidate(it,top,height)}
    fun centered(start:Int,end:Int,items:List<Candidate>):String?{
        if(end<=start)return null
        val center=(start.toDouble()+end)/2
        return items.asSequence().filter{item->
            val visibleHeight=(minOf(end,item.top+item.height)-maxOf(start,item.top)).coerceAtLeast(0)
            item.height>0 && visibleHeight>=item.height*0.55
        }.minByOrNull{kotlin.math.abs(it.top+it.height/2.0-center)}?.key
    }
}

@Composable
internal fun NexusInlinePreviewAllowed(enabled:Boolean):Boolean{
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var resumed by remember(lifecycle){mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))}
    DisposableEffect(lifecycle){
        val observer=LifecycleEventObserver{_,_->resumed=lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)}
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer)}
    }
    val context=LocalContext.current
    val accessibility=remember(context){runCatching{context.getSystemService(AccessibilityManager::class.java)}.getOrNull()}
    var exploring by remember(accessibility){mutableStateOf(true)}
    DisposableEffect(accessibility){
        val listener=AccessibilityManager.TouchExplorationStateChangeListener{exploring=it}
        val observed=runCatching{accessibility?.addTouchExplorationStateChangeListener(listener)==true}.getOrDefault(false)
        exploring=!observed||runCatching{accessibility?.isTouchExplorationEnabled!=false}.getOrDefault(true)
        onDispose{if(observed)runCatching{accessibility?.removeTouchExplorationStateChangeListener(listener)}}
    }
    // Dialog windows can obscure a still-RESUMED Activity. Releasing the
    // decoder here also stops automatic cloud reads while a choice is open.
    return enabled&&resumed&&!exploring&&androidx.compose.ui.platform.LocalWindowInfo.current.isWindowFocused&&
        NexusInlineResources.permitted()
}

/** Video browsing is intentionally independent of artwork density and pinch layout. */
@Composable
internal fun <T> NexusTwoColumnVideoGrid(entries:List<T>,modifier:Modifier=Modifier,
    keyOf:(T)->String,onVisible:(Int)->Unit={},footer:@Composable ()->Unit={},
    autoplayEnabled:Boolean=false,anchorScope:String="",entriesComplete:Boolean=true,
    restoreCanPage:Boolean=false,onMissingAnchor:()->Unit={},deviceEdges:((Int,Int)->Unit)?=null,
    linkedAnchor:NexusLinkedAnchor?=null,identityOf:(T)->String=keyOf,
    cell:@Composable (T,Boolean)->Unit){
    val state=rememberLazyStaggeredGridState()
    val onVisibleCurrent by rememberUpdatedState(onVisible)
    LaunchedEffect(state,entries.size){
        snapshotFlow{state.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.coerceAtMost(entries.lastIndex)?:-1}
            .collect{onVisibleCurrent(it)}
    }
    val keys=entries.map(keyOf)
    val restoring=NexusRestoreStaggeredAnchor(state,keys,anchorScope,entriesComplete,restoreCanPage,onMissingAnchor,linkedAnchor,entries.map(identityOf))
    val currentEdges by rememberUpdatedState(deviceEdges)
    LaunchedEffect(state,keys,restoring,deviceEdges!=null){
        if(deviceEdges==null||restoring)return@LaunchedEffect
        snapshotFlow{
            if(state.isScrollInProgress)null else state.layoutInfo.visibleItemsInfo
                .filter{it.key==keys.getOrNull(it.index)}.takeIf{it.isNotEmpty()}
                ?.let{it.first().index to it.last().index}
        }.collect{edge->if(edge!=null)currentEdges?.invoke(edge.first,edge.second)}
    }
    val allowed=NexusInlinePreviewAllowed(autoplayEnabled)&&!restoring
    var activeKey by remember(allowed,keys){mutableStateOf<String?>(null)}
    LaunchedEffect(state,allowed,keys){
        activeKey=null
        if(allowed)snapshotFlow{
            if(state.isScrollInProgress)null else{
                val info=state.layoutInfo
                NexusVideoViewportPolicy.centered(info.viewportStartOffset,info.viewportEndOffset,
                    info.visibleItemsInfo.sortedBy{it.index}.mapNotNull{item->
                        // A replacement list may be newer than the measured
                        // layout. Never play the new item at a stale ordinal.
                        NexusVideoViewportPolicy.measured(keys,item.index,item.key,
                            item.offset.y,item.size.height)
                    })
            }
        }.collectLatest{candidate->
            // Release old playback before allowing another source connection.
            activeKey=null
            if(candidate!=null){delay(350);activeKey=candidate}
        }
    }
    LazyVerticalStaggeredGrid(columns=StaggeredGridCells.Fixed(2),state=state,modifier=modifier.fillMaxWidth(),
        contentPadding=PaddingValues(0.dp),
        horizontalArrangement=Arrangement.spacedBy(0.dp),verticalItemSpacing=0.dp){
        items(entries,key=keyOf){cell(it,allowed&&activeKey==keyOf(it))}
        item(key="video-grid-footer",span=StaggeredGridItemSpan.FullLine){footer()}
    }
}
internal enum class NexusPosterPhase { PREPARING, READY, UNAVAILABLE, FAILED }
internal data class NexusPosterControls(val phase:NexusPosterPhase,val retry:(()->Unit)?)
internal object NexusVideoHandoff {
    fun time(milliseconds:Long):String?{
        if(milliseconds<=0L)return null
        if(milliseconds<1000L)return "<1 s"
        val seconds=milliseconds/1000L
        val hours=seconds/3600L
        val minutes=seconds/60L%60L
        val tail=(seconds%60L).toString().padStart(2,'0')
        return if(hours>0L)"$hours:"+minutes.toString().padStart(2,'0')+":" + tail else "$minutes:$tail"
    }
    fun position(active:Boolean,ready:Boolean,failed:Boolean,actual:Long?):Long?=
        actual?.takeIf{active&&ready&&!failed&&it>=0L}
    fun phase(hasPoster:Boolean,finished:Boolean,failed:Boolean)=when{
        hasPoster->NexusPosterPhase.READY
        !finished->NexusPosterPhase.PREPARING
        failed->NexusPosterPhase.FAILED
        else->NexusPosterPhase.UNAVAILABLE
    }
}

private data class NexusPosterResult(val image:Bitmap?,val finished:Boolean=false,val failed:Boolean=false)

/** One visible, exact revision owns its retry. A retry must neither re-list
 * the folder nor discard unrelated warm frames or restart their players. */
@Composable
internal fun NexusCloudVideoTile(title:String,uri:Uri,version:String,size:Long,modified:Long,
                                 parent:String,page:Int,objectId:String,selected:Boolean,
                                 onOpen:()->Unit,onLong:()->Unit,autoplay:Boolean=false,
                                 onOpenAt:((Long)->Unit)?=null,canRetry:(()->Boolean)?={true}){
    val context=LocalContext.current.applicationContext
    var attempt by remember(uri,version){mutableIntStateOf(0)}
    val restored=NexusPreviewRestoration.version(uri)
    key(uri,version,attempt,restored){
        val targetEdge=gridPreviewEdge(context,2)
        val warm=remember(targetEdge){NexusMediaPreviews.cachedSelection(context,uri,targetEdge)}
        val result by produceState(NexusPosterResult(warm),uri,version,attempt,targetEdge){
            if(warm==null)NexusMediaPreviews.awaitPreparedSized(context,uri,false,size,modified,objectId,targetEdge){value=NexusPosterResult(it)}
            value=value.copy(finished=true,failed=value.image==null)
        }
        val phase=NexusVideoHandoff.phase(result.image!=null,result.finished,result.failed)
        NexusVideoTile(title,result.image,selected,onOpen,onLong,uri,autoplay,onOpenAt,
            NexusPosterControls(phase,canRetry?.let{allowed->{if(allowed())attempt++}}),
            remember(uri,version){FgVideoTiming.cloudKey(uri)})
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun NexusVideoTile(title:String,preview:Bitmap?,selected:Boolean,onOpen:()->Unit,onLong:()->Unit,
                            uri:Uri?=null,autoplay:Boolean=false,onOpenAt:((Long)->Unit)?=null,
                            poster:NexusPosterControls?=null,durationKey:String?=null){
    var timeline by remember(uri,durationKey){mutableLongStateOf(-1L)}
    val clock=NexusVideoHandoff.time(if(timeline>0)timeline else if(preview!=null)FgVideoTiming.read(durationKey) else -1L)
    val active=autoplay&&!selected&&uri!=null
    var player by remember(uri,durationKey,active){mutableStateOf<FgMediaPreview?>(null)}
    var ready by remember(uri,durationKey,active){mutableStateOf(false)}
    var failed by remember(uri,durationKey,active){mutableStateOf(false)}
    var ratio by remember(uri,durationKey,active){mutableFloatStateOf(16f/9f)}
    // Stable geometry from the bound item, not a late preview measurement.
    val posterAspect=remember(uri,title){.88f+((uri?.toString()?:title).hashCode().ushr(1)%4)*.1f}
    Column(Modifier.fillMaxWidth()
        .combinedClickable(onClick={
            val position=NexusVideoHandoff.position(active,ready,failed,runCatching{player?.positionMs()}.getOrNull())
            runCatching{player?.pause()}
            if(position!=null&&onOpenAt!=null)onOpenAt(position)else onOpen()
        },onLongClick=onLong).semantics{contentDescription=if(selected)"Selected: "+title else "Open "+title}){
        BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(posterAspect).background(NexusVisual.imageBackdrop),contentAlignment=Alignment.Center){
            if(preview!=null)Image(preview.asImageBitmap(),title,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
            else if(!ready||failed){
                val waiting=poster?.phase==NexusPosterPhase.PREPARING||(poster==null&&active&&!failed)
                val label=when{
                    waiting->"Preparing preview"
                    failed||poster?.phase==NexusPosterPhase.FAILED->"Preview failed"
                    else->"No preview"
                }
                val retry=poster?.retry
                if(!waiting&&retry!=null&&!selected)
                    androidx.compose.material3.TextButton(onClick=retry){
                        Text("$label · Retry",style=MaterialTheme.typography.labelSmall)
                    }
                else Text(label,color=NexusVisual.muted,style=MaterialTheme.typography.labelSmall)
            }
            if(active&&!failed&&uri!=null)key(uri,durationKey){
                AndroidView(factory={context->
                    try{
                        val engine=FgMediaPreview(context,uri,{ready=true},{failed=true},{value->
                            if(value.isFinite()&&value>0f)ratio=value
                        },{ms->timeline=ms;FgVideoTiming.remember(durationKey,ms)})
                        player=engine
                        engine.view.apply{tag=engine}
                    }catch(_:Exception){failed=true;View(context)}
                },modifier=Modifier.size(minOf(maxWidth,maxHeight*ratio),minOf(maxHeight,maxWidth/ratio))
                    .alpha(if(ready)1f else 0f),
                    onReset=null,onRelease={view->
                        val engine=view.tag as? FgMediaPreview
                        engine?.close()
                        if(player===engine)player=null
                        view.tag=null
                    },update={})
            }
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(
                    androidx.compose.ui.graphics.Color.Transparent,androidx.compose.ui.graphics.Color.Black.copy(alpha=.78f))))
                .padding(start=12.dp,end=12.dp,top=30.dp,bottom=11.dp)){
                Text(remember(title){NexusMediaCaption.title(title)},color=NexusVisual.text,
                    style=MaterialTheme.typography.labelLarge,maxLines=2,overflow=TextOverflow.Ellipsis)
                if(clock!=null)Text(clock,color=NexusVisual.muted,style=MaterialTheme.typography.labelSmall,maxLines=1)
            }
            if(selected)Text("✓",Modifier.align(Alignment.TopEnd).padding(10.dp),color=NexusVisual.silver)
        }
    }
}

/** Full-page and grid previews share the same mute and frame-ready contract.
 * A poster is a preview, not evidence the video was played or opened. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun NexusVideoPage(title:String,uri:Uri,poster:HomePreview,active:Boolean,
    selected:Boolean,onLong:()->Unit,durationKey:String?,previewControls:Boolean=true,onOpen:(Long)->Unit){
    var timeline by remember(uri,durationKey){mutableLongStateOf(-1L)}
    val clock=NexusVideoHandoff.time(if(timeline>0)timeline else if(poster.image!=null)FgVideoTiming.read(durationKey) else -1L)
    key(uri,active,durationKey){
        var preview by remember{mutableStateOf<FgMediaPreview?>(null)}
        var ready by remember{mutableStateOf(false)}
        var failed by remember{mutableStateOf(false)}
        var ratio by remember{mutableFloatStateOf(16f/9f)}
        var playing by remember{mutableStateOf(true)}
        var seeking by remember{mutableStateOf(false)}
        var seekProgress by remember{mutableFloatStateOf(0f)}
        val observedPosition by produceState(0L,active,ready){
            if(active)while(true){value=preview?.positionMs()?.coerceAtLeast(0L)?:0L;delay(300L)}
        }
        BoxWithConstraints(Modifier.fillMaxSize().background(NexusVisual.imageBackdrop)
            .combinedClickable(onLongClick=onLong,onClick={
                if(active&&ready&&!failed){preview?.toggle();playing=preview?.playing()==true}
                else if(failed||!active)onOpen(-1L)
            }).semantics{contentDescription=if(selected)"Selected: $title" else "Open $title"},
            contentAlignment=Alignment.Center){
            if(!ready||failed){
                if(poster.image!=null)Image(poster.image.asImageBitmap(),null,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                else if(!selected&&previewControls)NexusPreviewRecovery(title,poster)
            }
            if(active&&!failed){
                AndroidView(factory={context->
                    try{
                        val engine=FgMediaPreview(context,uri,{ready=true},{failed=true},{value->
                            if(value.isFinite()&&value>0f)ratio=value
                        },{ms->timeline=ms;FgVideoTiming.remember(durationKey,ms)})
                        preview=engine
                        engine.view.apply{tag=engine}
                    }catch(_:Exception){failed=true;View(context)}
                },modifier=Modifier.size(minOf(maxWidth,maxHeight*ratio),minOf(maxHeight,maxWidth/ratio))
                    .alpha(if(ready)1f else 0f),
                    onReset=null,onRelease={view->
                        val engine=view.tag as? FgMediaPreview
                        engine?.close()
                        if(preview===engine)preview=null
                        view.tag=null
                    },update={})
            }
            if(active&&ready&&!failed&&LocalNexusChromeVisible.current){
                Row(Modifier.align(Alignment.Center),verticalAlignment=Alignment.CenterVertically,
                    horizontalArrangement=Arrangement.spacedBy(30.dp)){
                    androidx.compose.material3.TextButton(onClick={preview?.seekRelative(-10000L)}){Text("↶10",color=NexusVisual.text)}
                    androidx.compose.material3.TextButton(onClick={preview?.toggle();playing=preview?.playing()==true}){Text(if(playing)"Ⅱ" else "▶",color=NexusVisual.text)}
                    androidx.compose.material3.TextButton(onClick={preview?.seekRelative(10000L)}){Text("10↷",color=NexusVisual.text)}
                }
            }
            if(LocalNexusChromeVisible.current||selected){
                Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                    .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(
                        androidx.compose.ui.graphics.Color.Transparent,androidx.compose.ui.graphics.Color.Black.copy(alpha=.85f))))
                    .padding(start=16.dp,end=16.dp,top=32.dp,bottom=16.dp)){
                    Row(verticalAlignment=Alignment.CenterVertically){
                        if(selected)Text("✓",Modifier.padding(end=8.dp),color=NexusVisual.silver)
                        Text(title,Modifier.weight(1f),color=NexusVisual.text,style=MaterialTheme.typography.titleSmall,
                            maxLines=2,overflow=TextOverflow.Ellipsis)
                        if(clock!=null)Text(clock,Modifier.padding(start=8.dp),color=NexusVisual.text,
                            style=MaterialTheme.typography.labelMedium,maxLines=1)
                        androidx.compose.material3.TextButton(onClick={
                            val position=NexusVideoHandoff.position(active,ready,failed,runCatching{preview?.positionMs()}.getOrNull())
                            runCatching{preview?.pause()};onOpen(position?:-1L)
                        }){Text("⋯",color=NexusVisual.text)}
                    }
                    val progress=if(seeking)seekProgress else if(timeline>0)observedPosition.toFloat()/timeline else 0f
                    val muted=NexusVisual.muted.copy(alpha=.45f);val accent=NexusVisual.accent
                    Canvas(Modifier.fillMaxWidth().height(48.dp)
                        .semantics{contentDescription="Playback position"}
                        .pointerInput(timeline,active,ready){
                            if(active&&ready&&timeline>0)awaitEachGesture{
                                val down=awaitFirstDown(requireUnconsumed=false);down.consume()
                                seeking=true
                                seekProgress=(down.position.x/size.width).coerceIn(0f,1f)
                                var pressed=true
                                while(pressed){
                                    val event=awaitPointerEvent()
                                    val change=event.changes.firstOrNull{it.id==down.id}?:break
                                    seekProgress=(change.position.x/size.width).coerceIn(0f,1f)
                                    change.consume();pressed=change.pressed
                                }
                                preview?.seekToPosition((timeline*seekProgress).toLong())
                                seeking=false
                            }
                        }){
                        val x=size.width*progress.coerceIn(0f,1f)
                        drawLine(muted,Offset(0f,center.y),Offset(size.width,center.y),strokeWidth=1.5.dp.toPx())
                        drawLine(accent,Offset(0f,center.y),Offset(x,center.y),strokeWidth=1.5.dp.toPx())
                    }
                }
            }
        }
    }
}
