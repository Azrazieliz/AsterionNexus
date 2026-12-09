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
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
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
    val accessibility=remember(context){context.getSystemService(AccessibilityManager::class.java)}
    var exploring by remember(accessibility){mutableStateOf(accessibility?.isTouchExplorationEnabled==true)}
    DisposableEffect(accessibility){
        val listener=AccessibilityManager.TouchExplorationStateChangeListener{exploring=it}
        accessibility?.addTouchExplorationStateChangeListener(listener)
        onDispose{accessibility?.removeTouchExplorationStateChangeListener(listener)}
    }
    return enabled&&resumed&&!exploring&&android.animation.ValueAnimator.areAnimatorsEnabled()
}

/** Video browsing is intentionally independent of artwork density and pinch layout. */
@Composable
internal fun <T> NexusTwoColumnVideoGrid(entries:List<T>,modifier:Modifier=Modifier,
    keyOf:(T)->String,onVisible:(Int)->Unit={},footer:@Composable ()->Unit={},
    autoplayEnabled:Boolean=false,anchorScope:String="",entriesComplete:Boolean=true,
    restoreCanPage:Boolean=false,onMissingAnchor:()->Unit={},cell:@Composable (T,Boolean)->Unit){
    val state=rememberLazyGridState()
    val onVisibleCurrent by rememberUpdatedState(onVisible)
    LaunchedEffect(state,entries.size){
        snapshotFlow{state.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.coerceAtMost(entries.lastIndex)?:-1}
            .collect{onVisibleCurrent(it)}
    }
    val keys=entries.map(keyOf)
    val restoring=NexusRestoreGridAnchor(state,keys,anchorScope,entriesComplete,restoreCanPage,onMissingAnchor)
    val allowed=NexusInlinePreviewAllowed(autoplayEnabled)&&!restoring
    var activeKey by remember{mutableStateOf<String?>(null)}
    LaunchedEffect(state,allowed,keys){
        activeKey=null
        if(allowed)snapshotFlow{
            if(state.isScrollInProgress)null else{
                val info=state.layoutInfo
                NexusVideoViewportPolicy.centered(info.viewportStartOffset,info.viewportEndOffset,
                    info.visibleItemsInfo.sortedBy{it.index}.mapNotNull{item->
                        keys.getOrNull(item.index)?.let{NexusVideoViewportPolicy.Candidate(it,item.offset.y,item.size.height)}
                    })
            }
        }.collectLatest{candidate->
            // Release old playback before allowing another source connection.
            activeKey=null
            if(candidate!=null){delay(350);activeKey=candidate}
        }
    }
    LazyVerticalGrid(columns=GridCells.Fixed(2),state=state,modifier=modifier.fillMaxWidth(),
        contentPadding=PaddingValues(horizontal=4.dp,vertical=4.dp),
        horizontalArrangement=Arrangement.spacedBy(4.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        items(entries,key=keyOf){cell(it,allowed&&activeKey==keyOf(it))}
        item(key="video-grid-footer",span={GridItemSpan(maxLineSpan)}){footer()}
    }
}
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun NexusVideoTile(title:String,preview:Bitmap?,selected:Boolean,onOpen:()->Unit,onLong:()->Unit,
                            uri:Uri?=null,autoplay:Boolean=false,onOpenAt:((Long)->Unit)?=null){
    val active=autoplay&&!selected&&uri!=null
    var player by remember(uri,active){mutableStateOf<FgMediaPreview?>(null)}
    var ready by remember(uri,active){mutableStateOf(false)}
    var failed by remember(uri,active){mutableStateOf(false)}
    var ratio by remember(uri,active){mutableFloatStateOf(16f/9f)}
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
        .combinedClickable(onClick={
            val position=runCatching{player?.positionMs()?:0L}.getOrDefault(0L)
            runCatching{player?.pause()}
            if(ready&&onOpenAt!=null)onOpenAt(position)else onOpen()
        },onLongClick=onLong).semantics{contentDescription="Open "+title}){
        BoxWithConstraints(Modifier.fillMaxWidth().aspectRatio(16f/9f).background(NexusVisual.imageBackdrop),contentAlignment=Alignment.Center){
            if(preview!=null)Image(preview.asImageBitmap(),title,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
            else if(!ready)Text(if(active&&!failed)"Opening preview" else "Preview unavailable",color=NexusVisual.muted,style=MaterialTheme.typography.labelSmall)
            if(active&&!failed&&uri!=null){
                AndroidView(factory={context->
                    try{
                        val engine=FgMediaPreview(context,uri,{ready=true},{failed=true},{value->
                            if(value.isFinite()&&value>0f)ratio=value
                        })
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
            Surface(Modifier.align(Alignment.BottomEnd).padding(5.dp),shape=RoundedCornerShape(6.dp),color=NexusVisual.panel){
                Text(if(selected)"Selected" else if(active&&ready&&!failed)"Muted" else "▶",
                    Modifier.padding(horizontal=7.dp,vertical=3.dp),color=NexusVisual.text)
            }
        }
        Text(title,Modifier.padding(horizontal=5.dp,vertical=4.dp),color=NexusVisual.text,
            style=MaterialTheme.typography.labelMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
    }
}
