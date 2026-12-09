package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.unit.dp
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Virtualized native scrolling with one shared bounded page decoder. */
internal class NexusContinuousReader(
    context: Context,
    private val count: Int,
    initial: Int,
    initialOffset: Int,
    initialFraction:Double,
    horizontal: Boolean,
    decoder: Decoder,
    cached: CachedPage,
    knownAspect:KnownAspect,
    onPosition: PositionListener,
    private val onTap:Runnable,
    onScroll:Runnable
) {
    fun interface Decoder {
        fun page(index: Int, viewportPixels: Int): Bitmap
    }

    fun interface CachedPage {
        fun page(index: Int, viewportPixels: Int): Bitmap?
    }

    fun interface KnownAspect {
        fun ratio(index:Int):Float
    }

    fun interface PositionListener {
        fun changed(index: Int)
    }

    private val slots = Semaphore(2)
    private val displayedPages=mutableStateMapOf<Int,Boolean>()
    private val initialIndex=initial.coerceIn(0,count-1)
    private val relativeRestore=initialFraction.isFinite()&&initialFraction>=0
    private val list = LazyListState(initialIndex, if(relativeRestore)0 else initialOffset.coerceAtLeast(0))
    private var restoreDone by mutableStateOf(!relativeRestore)
    private var target by mutableStateOf(initialIndex to 0)
    data class Anchor(val index:Int,val fraction:Double,val offset:Int)
    private var retainedAnchor:Anchor?=null
    private fun visibleAnchor():Anchor?{
        val info=list.layoutInfo
        val first=info.visibleItemsInfo.firstOrNull{
            it.index in 0 until count&&it.size>0&&displayedPages[it.index]==true&&
                it.offset+it.size>info.viewportStartOffset&&it.offset<info.viewportEndOffset
        }?:return null
        val offset=(info.viewportStartOffset-first.offset).coerceIn(0,first.size-1)
        return Anchor(first.index,NexusReaderPagePolicy.anchorFraction(offset,first.size),offset)
    }
    fun readingAnchor():Anchor?=if(restoreDone)visibleAnchor()?:retainedAnchor else null
    val view = ComposeView(context).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        setContent {
            LaunchedEffect(target) {
                if (target.second != 0) {
                    restoreDone=true
                    list.scrollToItem(target.first)
                }
            }
            LaunchedEffect(Unit){
                if(!relativeRestore)return@LaunchedEffect
                // Wait for the admitted page's actual measured geometry.
                // A gesture or explicit jump supersedes automatic restoration.
                try{
                    val extent=snapshotFlow{
                        when{
                            target.second!=0||list.isScrollInProgress||list.firstVisibleItemIndex!=initialIndex->-1
                            else->list.layoutInfo.visibleItemsInfo.firstOrNull{
                                it.index==initialIndex&&it.size>0&&displayedPages[it.index]==true
                            }?.size?:0
                        }
                    }.first{it!=0}
                    if(extent>0&&!list.isScrollInProgress&&target.second==0)
                        list.scrollToItem(initialIndex,NexusReaderPagePolicy.anchorOffset(initialFraction,extent))
                }finally{restoreDone=true}
            }
            LaunchedEffect(list.isScrollInProgress){
                if(list.isScrollInProgress)onScroll.run()
            }
            LaunchedEffect(list) {
                snapshotFlow {
                    val info=list.layoutInfo
                    if(!restoreDone)null else info.visibleItemsInfo.filter{displayedPages[it.index]==true}.maxByOrNull{entry->
                        (minOf(entry.offset+entry.size,info.viewportEndOffset)-
                            maxOf(entry.offset,info.viewportStartOffset)).coerceAtLeast(0)
                    }?.index
                }.collect { if(it!=null)onPosition.changed(it) }
            }
            LaunchedEffect(list){
                snapshotFlow{if(restoreDone)visibleAnchor()else null}.collect{anchor->
                    if(anchor!=null)retainedAnchor=anchor
                }
            }
            BoxWithConstraints(Modifier.fillMaxSize().background(NexusVisual.imageBackdrop)) {
                val viewportPixels = with(LocalDensity.current) {
                    if (horizontal) maxHeight.roundToPx() else maxWidth.roundToPx()
                }
                LaunchedEffect(list,viewportPixels,horizontal){
                    // Wait for a genuinely displayed, settled page, then
                    // fill its two immediate neighbours. Scrolling cancels
                    // the obsolete request instead of occupying the decoder.
                    snapshotFlow {
                        if(list.isScrollInProgress)null else list.layoutInfo.visibleItemsInfo
                            .filter{displayedPages[it.index]==true}
                            .maxByOrNull{entry->
                                (minOf(entry.offset+entry.size,list.layoutInfo.viewportEndOffset)-
                                    maxOf(entry.offset,list.layoutInfo.viewportStartOffset)).coerceAtLeast(0)
                            }?.index
                    }.collectLatest{selected->
                        if(selected==null||viewportPixels<=0)return@collectLatest
                        delay(250L)
                        for(index in listOf(selected+1,selected-1)){
                            if(index !in 0 until count||cached.page(index,viewportPixels)!=null)continue
                            try{slots.withPermit{
                                runInterruptible(Dispatchers.IO){decoder.page(index,viewportPixels)}
                            }}catch(cancelled:CancellationException){throw cancelled}
                            catch(_:Exception){}catch(_:OutOfMemoryError){}
                        }
                    }
                }
                if (horizontal) {
                    LazyRow(state = list, modifier = Modifier.fillMaxSize()) {
                        items(count,key={it}) { index -> Page(index, viewportPixels, true, decoder, cached,knownAspect) }
                    }
                } else {
                    LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
                        items(count,key={it}) { index -> Page(index, viewportPixels, false, decoder, cached,knownAspect) }
                    }
                }
                if(list.isScrollInProgress&&count>1){
                    val modifier=if(horizontal)Modifier.align(Alignment.BottomCenter).fillMaxWidth(.65f).height(4.dp)
                        else Modifier.align(Alignment.CenterEnd).fillMaxHeight(.65f).width(4.dp)
                    Canvas(modifier){
                        val extent=if(horizontal)size.width else size.height
                        val thumb=(extent/count).coerceAtLeast(12.dp.toPx()).coerceAtMost(extent)
                        val at=(extent-thumb)*list.firstVisibleItemIndex.coerceIn(0,count-1)/(count-1)
                        drawRoundRect(NexusVisual.panel,cornerRadius=CornerRadius(3.dp.toPx()))
                        drawRoundRect(NexusVisual.silver,topLeft=if(horizontal)Offset(at,0f)else Offset(0f,at),
                            size=if(horizontal)Size(thumb,size.height)else Size(size.width,thumb),cornerRadius=CornerRadius(3.dp.toPx()))
                    }
                }
            }
        }
    }

    fun jump(index: Int) {
        retainedAnchor=null
        target = index.coerceIn(0,count-1) to target.second + 1
    }

    fun scrollOffset() = list.firstVisibleItemScrollOffset
    fun scrollAnchor() = list.firstVisibleItemIndex
    fun hasDisplayed(index:Int)=displayedPages[index]==true&&list.layoutInfo.visibleItemsInfo.any{it.index==index}

    @Composable
    private fun Page(index:Int,viewportPixels:Int,horizontal:Boolean,decoder:Decoder,cached:CachedPage,
                     knownAspect:KnownAspect) {
        var retries by remember { mutableIntStateOf(0) }
        val warm=remember(index,viewportPixels,retries){cached.page(index,viewportPixels)}
        val result by androidx.compose.runtime.key(index,viewportPixels,retries){
            produceState<Result<Bitmap>?>(warm?.let{Result.success(it)}, index, viewportPixels, retries) {
            if(warm!=null)return@produceState
            value = try {
                Result.success(slots.withPermit {
                    runInterruptible(Dispatchers.IO) { decoder.page(index, viewportPixels.coerceAtLeast(1)) }
                })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Result.failure(failure)
            } catch (memory: OutOfMemoryError) {
                Result.failure(memory)
            }
        }}
        val bitmap = result?.getOrNull()
        LaunchedEffect(index,bitmap){displayedPages[index]=bitmap!=null}
        DisposableEffect(index){onDispose{displayedPages.remove(index)}}
        val measured=knownAspect.ratio(index)
        // Retain original aspect even if this bitmap was evicted. This
        // prevents page placeholders collapsing a previously read scroll position.
        val ratio=measured.takeIf{it.isFinite()&&it>0f}
            ?:bitmap?.let{it.width.toFloat()/it.height.coerceAtLeast(1)}
            ?:if(horizontal)0.68f else 0.78f
        val dimensions = if (horizontal) Modifier.fillMaxHeight().aspectRatio(ratio, matchHeightConstraintsFirst = true)
            else Modifier.fillMaxWidth().aspectRatio(ratio)
        Box(dimensions, contentAlignment = Alignment.Center) {
            when {
                bitmap != null -> Image(bitmap.asImageBitmap(), "Page ${index + 1}",
                    modifier = Modifier.fillMaxSize().clickable(onClick={onTap.run()}), contentScale = ContentScale.Fit)
                result?.isFailure == true -> TextButton(onClick = { retries++ }) {
                    Text("Retry page ${index + 1}", color = NexusVisual.silver)
                }
                else -> Column(horizontalAlignment=Alignment.CenterHorizontally){
                    CircularProgressIndicator(Modifier.width(20.dp).height(20.dp),strokeWidth=2.dp,color=NexusVisual.silver)
                    Text("Loading page ${index + 1}",color=NexusVisual.muted,modifier=Modifier.padding(6.dp))
                }
            }
        }
    }
}
