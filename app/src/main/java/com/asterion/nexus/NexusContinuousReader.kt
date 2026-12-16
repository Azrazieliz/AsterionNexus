package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListItemInfo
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
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.nativeCanvas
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
import androidx.compose.ui.graphics.drawscope.clipRect
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.layout.layout
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.roundToInt
import androidx.compose.ui.platform.ViewCompositionStrategy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Raster headers describe the full original, not a safe Compose measure
 * request. Fit the scrolling axis first and reduce the cross-axis uniformly
 * only when a full-width strip cannot be represented. Never trim the tail. */
internal object NexusReaderStripLayout{
    private fun length(cross:Int,ratio:Float,horizontal:Boolean)=
        if(horizontal)cross*ratio.toDouble() else cross/ratio.toDouble()

    fun frame(cross:Int,ratio:Float,horizontal:Boolean):Constraints{
        require(cross in 1 until Constraints.Infinity && ratio.isFinite() && ratio>0f)
        val axis=length(cross,ratio,horizontal)
        val width=if(horizontal)axis else cross.toDouble()
        val height=if(horizontal)cross.toDouble() else axis
        fun finite(pixels:Double)=pixels.roundToInt().coerceIn(1,Constraints.Infinity-1)
        val w=finite(width)
        val h=finite(height)
        val fit=if(horizontal)Constraints.fitPrioritizingWidth(0,w,0,h)
            else Constraints.fitPrioritizingHeight(0,w,0,h)
        if(w==fit.maxWidth && h==fit.maxHeight)return Constraints.fixed(w,h)
        val scale=minOf(fit.maxWidth/width,fit.maxHeight/height)
        return Constraints.fixed((width*scale).roundToInt().coerceIn(1,fit.maxWidth),
            (height*scale).roundToInt().coerceIn(1,fit.maxHeight))
    }

    /** One original, one logical page. Only the lazy drawing cells are
     * split. Their common measured type carries the mapping, so an old
     * placeholder can never lend its dimensions to a newly decoded page. */
    data class Bands(val extent:Int,val cross:Int,val step:Int){
        val count=1+(extent-1)/step
        fun start(index:Int)=index*step
        fun size(index:Int)=minOf(step,extent-start(index))
        fun origin(index:Int,reversed:Boolean)=if(reversed)extent-start(index)-size(index) else start(index)
        fun position(offset:Int)=offset.coerceIn(0,extent-1).let{it/step to it%step}
        fun cell(index:Int,horizontal:Boolean)=if(horizontal)Constraints.fixed(size(index),cross)
            else Constraints.fixed(cross,size(index))
    }

    fun bands(cross:Int,ratio:Float,horizontal:Boolean,frame:Constraints):Bands{
        val fittedCross=if(horizontal)frame.maxHeight else frame.maxWidth
        val fittedExtent=if(horizontal)frame.maxWidth else frame.maxHeight
        val full=length(cross,ratio,horizontal).roundToInt()
        // The native canvas transforms pixel edges with Float. Beyond
        // its exact integer range keep the complete scaled fallback.
        // 4096 also fits beside every representable cross-axis size.
        if(fittedCross<cross&&full>fittedExtent&&full<=(1 shl 24)&&
            Constraints.fitPrioritizingWidth(0,cross,0,4096).maxWidth==cross)
            return Bands(full,cross,4096)
        return Bands(fittedExtent,fittedCross,fittedExtent)
    }
}

/** Keep the same physical pixel frame for placeholders and originals. A
 * round-trip through dp near a packed size boundary can invalidate the fit. */
internal fun Modifier.nexusStripFrame(frame:Constraints)=layout{measurable,_->
    val page=measurable.measure(frame)
    layout(page.width,page.height){page.placeRelative(0,0)}
}

/** Virtualized native scrolling with one shared bounded page decoder. */
internal class NexusContinuousReader(
    context: Context,
    private val count: Int,
    initial: Int,
    readingPage: Int,
    initialOffset: Int,
    initialFraction:Double,
    horizontal: Boolean,
    decoder: Decoder,
    cached: CachedPage,
    knownAspect:KnownAspect,
    private val comicDetail:ComicDetail?,
    onPosition: PositionListener,
    private val onTap:Runnable,
    onScroll:Runnable,
    onSettled:Runnable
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
    fun interface ComicDetail {
        @Throws(Exception::class)
        fun open(index:Int,overviewCross:Int,horizontal:Boolean):NexusComicPageDetail?
    }

    private val slots = Semaphore(2)
    private val displayedPages=mutableStateMapOf<Int,Boolean>()
    private var detailNotice by mutableStateOf<Int?>(null)
    private var detailAttempt by mutableIntStateOf(0)
    private var foregroundReading by mutableStateOf(false)
    fun setReadingActive(active:Boolean){foregroundReading=active}
    private val singleArchive=count==1&&comicDetail!=null
    private val initialIndex=initial.coerceIn(0,count-1)
    private val relativeRestore=NexusReaderPagePolicy.normalizedAnchor(initialFraction)
    private val rawRestore=singleArchive&&!relativeRestore&&initialOffset>0
    private val list = LazyListState(initialIndex, if(relativeRestore||rawRestore)0 else initialOffset.coerceAtLeast(0))
    private data class Seek(val index:Int,val sequence:Int,val fraction:Double)
    private var target by mutableStateOf(Seek(initialIndex,0,initialFraction))
    private var appliedSequence by mutableIntStateOf(if(relativeRestore||rawRestore)-1 else 0)
    private var superseded by mutableIntStateOf(-1)
    private var preferredPage by mutableIntStateOf(
        NexusReaderPagePolicy.initialSelection(readingPage,initialIndex,initialOffset,initialFraction))
    private val navigationSettled get()=appliedSequence==target.sequence
    // scrollToItem snaps without a nested scroll. Consumed user motion
    // (including keyboard/accessibility scroll) releases the selection;
    // a fling from before a pending seek must not cancel the new target.
    private val readingScroll=object:NestedScrollConnection{
        override fun onPostScroll(consumed:Offset,available:Offset,source:NestedScrollSource):Offset{
            if((navigationSettled||source==NestedScrollSource.UserInput)&&
                (if(horizontal)consumed.x else consumed.y)!=0f){
                if(!navigationSettled)superseded=target.sequence
                preferredPage=-1
            }
            return Offset.Zero
        }
    }
    private val LazyListItemInfo.bands get()=contentType as? NexusReaderStripLayout.Bands
    private val LazyListItemInfo.page get()=if(singleArchive)0 else index
    private val LazyListItemInfo.decoded get()=displayedPages[page]==true&&(!singleArchive||bands?.size(index)==size)
    private val LazyListItemInfo.base get()=bands?.start(index)?:0
    private val LazyListItemInfo.extent get()=bands?.extent?:size
    private fun displayedIndex():Int?{
        if(!navigationSettled)return null
        val info=list.layoutInfo
        var best:Int?=null
        var coverage=0
        for(entry in info.visibleItemsInfo){
            val pixels=NexusReaderPagePolicy.visibleExtent(preferredPage,entry.page,entry.decoded,
                entry.offset,entry.size,info.viewportStartOffset,info.viewportEndOffset)
            if(pixels>coverage){coverage=pixels;best=entry.page}
        }
        return best
    }
    data class Anchor(val index:Int,val fraction:Double,val offset:Int)
    private var retainedAnchor:Anchor?=null
    private fun visibleAnchor():Anchor?{
        val info=list.layoutInfo
        val first=info.visibleItemsInfo.firstOrNull{
            NexusReaderPagePolicy.visibleExtent(preferredPage,it.page,it.decoded,
                it.offset,it.size,info.viewportStartOffset,info.viewportEndOffset)>0
        }?:return null
        val offset=first.base+(info.viewportStartOffset-first.offset).coerceIn(0,first.size-1)
        return Anchor(first.page,NexusReaderPagePolicy.anchorFraction(offset,first.extent),offset)
    }
    fun readingAnchor():Anchor?=if(navigationSettled)visibleAnchor()?:retainedAnchor else null
    // Saving a manual bookmark requires pixels actually visible now.
    // A cached previous page or a pending seek is not such evidence.
    fun bookmarkAnchor(page:Int):Anchor?=
        if(!list.isScrollInProgress&&displayedIndex()==page)visibleAnchor() else null
    fun finalEdgeVisible():Boolean{
        if(!navigationSettled)return false
        val info=list.layoutInfo
        val page=info.visibleItemsInfo.lastOrNull{it.page==count-1&&it.decoded&&it.base+it.size==it.extent}?:return false
        return NexusReaderPagePolicy.finalEdgeVisible(page.offset,page.size,info.viewportStartOffset,info.viewportEndOffset)
    }
    val view = ComposeView(context).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        setContent { NexusSkin {
            val request=target
            LaunchedEffect(request) {
                try{
                    val relative=NexusReaderPagePolicy.normalizedAnchor(request.fraction)
                    if(request.sequence!=0&&superseded!=request.sequence&&(!singleArchive||!relative))
                        list.scrollToItem(request.index)
                    if(!relative&&!(request.sequence==0&&rawRestore))return@LaunchedEffect
                    // A tall PDF/comic page may still be a differently sized
                    // placeholder. Use the measured page for both session
                    // restore and explicit bookmarks, never a pixel guess.
                    val position=snapshotFlow{
                        when{
                            request!=target||superseded==request.sequence||list.isScrollInProgress->-1 to 0
                            else->list.layoutInfo.visibleItemsInfo.firstOrNull{
                                it.page==request.index&&it.size>0&&it.decoded
                            }?.let{entry->
                                val offset=if(relative)NexusReaderPagePolicy.anchorOffset(request.fraction,entry.extent)
                                    else initialOffset
                                entry.bands?.position(offset)?: (request.index to offset)
                            }
                        }
                    }.first{it!=null}?:return@LaunchedEffect
                    if(position.first>=0&&!list.isScrollInProgress&&request==target&&superseded!=request.sequence)
                        list.scrollToItem(position.first,position.second)
                }finally{
                    if(request==target)appliedSequence=request.sequence
                }
            }
            LaunchedEffect(list.isScrollInProgress){
                if(list.isScrollInProgress)onScroll.run()
            }
            LaunchedEffect(list) {
                snapshotFlow {
                    // Include the seek generation so A → B → A still clears
                    // the opening state when B never finished decoding.
                    displayedIndex()?.let{target.sequence to it}
                }.collect { if(it!=null&&it.first==target.sequence)onPosition.changed(it.second) }
            }
            LaunchedEffect(list){
                snapshotFlow{
                    if(navigationSettled)visibleAnchor()?.let{it to !list.isScrollInProgress} else null
                }.collect{observed->
                    if(observed!=null){
                        retainedAnchor=observed.first
                        if(observed.second)onSettled.run()
                    }
                }
            }
            BoxWithConstraints(Modifier.fillMaxSize().nestedScroll(readingScroll).background(NexusVisual.imageBackdrop)) {
                val viewportPixels=if(horizontal)constraints.maxHeight else constraints.maxWidth
                if(viewportPixels<=0 || viewportPixels==Constraints.Infinity)return@BoxWithConstraints
                if(singleArchive){
                    // A change of viewing width can replace many cells by
                    // one while a fresh authorized overview is pending.
                    // Keep the last actually seen fraction, not a cell ID.
                    val prior=remember(viewportPixels){if(navigationSettled)retainedAnchor else null}
                    if(prior!=null)LaunchedEffect(viewportPixels){
                        if(request==target&&navigationSettled&&!list.isScrollInProgress)
                            jump(0,0,prior.fraction)
                    }
                }
                LaunchedEffect(list,viewportPixels,horizontal){
                    // Wait for a genuinely displayed, settled page, then
                    // fill its two immediate neighbours. Scrolling cancels
                    // the obsolete request instead of occupying the decoder.
                    snapshotFlow {
                        if(!foregroundReading||list.isScrollInProgress)null else displayedIndex()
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
                // A lone archive member owns its overview and detail lease
                // outside the lazy cells, never one decoder per band.
                if(singleArchive)Page(0,viewportPixels,horizontal,decoder,cached,knownAspect)
                else PageList(horizontal,count,null){index->
                    Page(index,viewportPixels,horizontal,decoder,cached,knownAspect)
                }
                if(detailNotice!=null&&!list.isScrollInProgress&&detailNotice==displayedIndex()){
                    TextButton(onClick={detailNotice=null;detailAttempt++},
                        modifier=Modifier.align(Alignment.BottomCenter).background(NexusVisual.panel)){
                        Text("Sharper detail unavailable · Retry",color=NexusVisual.text)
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
        } }
    }

    fun jump(index: Int) {
        val page=index.coerceIn(0,count-1)
        jump(page,page,-1.0)
    }

    fun jump(page:Int,anchor:Int,fraction:Double){
        require(page in 0 until count&&anchor in 0..page)
        retainedAnchor=null
        preferredPage=NexusReaderPagePolicy.initialSelection(page,anchor,0,fraction)
        target=Seek(anchor,target.sequence+1,fraction)
    }

    fun scrollOffset() = if(singleArchive)visibleAnchor()?.offset?:0 else list.firstVisibleItemScrollOffset
    fun scrollAnchor() = if(singleArchive)0 else list.firstVisibleItemIndex
    fun hasDisplayed(index:Int)=list.layoutInfo.visibleItemsInfo.any{it.page==index&&it.decoded}

    @Composable
    private fun PageList(horizontal:Boolean,size:Int,bands:NexusReaderStripLayout.Bands?,cell:@Composable (Int)->Unit){
        // A placeholder with the same dimensions must also be remeasured
        // before any bookmark or completion can be inferred from its size.
        val identity:(Int)->Any={if(singleArchive&&bands==null)-1 else it}
        if(horizontal)LazyRow(state=list,modifier=Modifier.fillMaxSize(),verticalAlignment=Alignment.CenterVertically){
            items(size,key=identity,contentType={bands}){index->cell(index)}
        }else LazyColumn(state=list,modifier=Modifier.fillMaxSize(),horizontalAlignment=Alignment.CenterHorizontally){
            items(size,key=identity,contentType={bands}){index->cell(index)}
        }
    }

    private fun visibleComicWindow(index:Int,viewportPixels:Int,overviewCross:Int,horizontal:Boolean,rtl:Boolean,
                                   bands:NexusReaderStripLayout.Bands?):NexusComicPageDetail.Window?{
        if(list.isScrollInProgress||viewportPixels<=overviewCross)return null
        val info=list.layoutInfo
        val item=info.visibleItemsInfo.firstOrNull{it.page==index&&it.decoded&&it.bands==bands&&it.size>0}?:return null
        val slice=NexusImageRegion.slice(horizontal,rtl,item.offset-item.base,item.extent,
            info.viewportStartOffset,info.viewportEndOffset)
        if(slice.end<=slice.start)return null
        // Quantize a modest margin, so a small scroll can keep the same
        // original window and a large one replaces it, not the whole strip.
        val start=slice.start/128*128
        val end=((slice.end+127L)/128L*128L).coerceAtMost(item.extent.toLong()).toInt()
        return NexusComicPageDetail.Window(horizontal,item.extent,start,end,viewportPixels,overviewCross)
    }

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
        val measured=knownAspect.ratio(index)
        // Retain original aspect even if this bitmap was evicted. This
        // prevents page placeholders collapsing a previously read scroll position.
        // If a decode failed, keep the retry affordance at a readable size.
        val ratio=measured.takeIf{it.isFinite() && it>0f && result?.isFailure!=true}
            ?:bitmap?.let{it.width.toFloat()/it.height.coerceAtLeast(1)}
            ?:if(horizontal)0.68f else 0.78f
        val frame=remember(viewportPixels,ratio,horizontal){
            NexusReaderStripLayout.frame(viewportPixels,ratio,horizontal)
        }
        val bands=if(singleArchive&&bitmap!=null)remember(viewportPixels,ratio,horizontal,frame){
            NexusReaderStripLayout.bands(viewportPixels,ratio,horizontal,frame)
        }else null
        val rtl=LocalLayoutDirection.current==LayoutDirection.Rtl
        val shownCross=bands?.cross?:if(horizontal)frame.maxHeight else frame.maxWidth
        var tile by remember(bitmap,index,frame,bands,rtl){mutableStateOf<NexusComicPageDetail.Tile?>(null)}
        val overviewCross=if(horizontal)bitmap?.height else bitmap?.width
        if(comicDetail!=null&&overviewCross!=null&&overviewCross<shownCross){
            LaunchedEffect(index,bitmap,frame,bands,rtl,detailAttempt){
                fun currentWindow()=visibleComicWindow(index,shownCross,overviewCross,horizontal,rtl,bands)
                snapshotFlow{foregroundReading&&navigationSettled&&displayedIndex()==index}.collectLatest{focused->
                    if(!focused){
                        tile=null
                        if(detailNotice==index)detailNotice=null
                        return@collectLatest
                    }
                    var source:NexusComicPageDetail?=null
                    var notSharper=false
                    var last:NexusComicPageDetail.Window?=null
                    try{
                        snapshotFlow{currentWindow()}.collectLatest window@{visible->
                            if(visible==null||visible==last||notSharper)return@window
                            delay(180L)
                            var pending:NexusComicPageDetail.Tile?=null
                            try{
                                runInterruptible(Dispatchers.IO){
                                    val exact=source?:comicDetail.open(index,overviewCross,horizontal).also{source=it}
                                    if(exact==null)notSharper=true else pending=exact.read(visible)
                                }
                                currentCoroutineContext().ensureActive()
                                if(!foregroundReading || displayedIndex()!=index ||
                                    visible!=currentWindow())return@window
                                tile=pending
                                pending=null
                                if(!notSharper)detailNotice=if(tile==null)index else null
                                last=visible
                            }catch(cancelled:CancellationException){throw cancelled}
                            catch(_:Exception){
                                currentCoroutineContext().ensureActive()
                                tile=null;detailNotice=index;last=visible
                            }catch(_:OutOfMemoryError){
                                currentCoroutineContext().ensureActive()
                                tile=null;detailNotice=index;last=visible
                            }catch(_:LinkageError){
                                currentCoroutineContext().ensureActive()
                                tile=null;detailNotice=index;last=visible
                            }finally{pending?.discardUnpublished()}
                        }
                    }finally{
                        tile=null
                        if(detailNotice==index)detailNotice=null
                        withContext(NonCancellable+Dispatchers.IO){
                            try{source?.close()}
                            catch(cancelled:CancellationException){throw cancelled}
                            catch(_:Exception){android.util.Log.w("NexusReader","Comic detail cleanup unavailable")}
                        }
                    }
                }
            }
        }
        LaunchedEffect(index,bitmap){displayedPages[index]=bitmap!=null}
        DisposableEffect(index){onDispose{displayedPages.remove(index)}}
        @Composable fun PageContent() {
            Box(Modifier.nexusStripFrame(frame), contentAlignment = Alignment.Center) {
                when {
                    bitmap != null -> {
                        Image(bitmap.asImageBitmap(),"Page ${index + 1}",
                            modifier=Modifier.fillMaxSize().clickable(onClick={onTap.run()}).drawWithContent{
                                val exact=tile
                                if(exact==null)drawContent() else
                                    exact.draw(drawContext.canvas.nativeCanvas,0f,0f,size.width,size.height){drawContent()}
                            },
                            contentScale=if(comicDetail==null)ContentScale.Fit else ContentScale.FillBounds)
                    }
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
        if(!singleArchive)PageContent()
        else PageList(horizontal,bands?.count?:1,bands){part->
            if(bands==null||bands.count==1||bitmap==null)PageContent()
            else{
                val origin=bands.origin(part,horizontal&&rtl)
                val left=if(horizontal)-origin else 0
                val top=if(horizontal)0 else -origin
                val width=if(horizontal)bands.extent else bands.cross
                val height=if(horizontal)bands.cross else bands.extent
                val overview=remember(bitmap){bitmap.asImageBitmap()}
                Canvas(Modifier.nexusStripFrame(bands.cell(part,horizontal))
                    .clickable(onClick={onTap.run()}).semantics{contentDescription="Page 1"}){
                    clipRect{
                        fun drawOverview()=drawImage(overview,dstOffset=IntOffset(left,top),dstSize=IntSize(width,height))
                        val exact=tile
                        if(exact==null)drawOverview() else exact.draw(drawContext.canvas.nativeCanvas,
                            left.toFloat(),top.toFloat(),width.toFloat(),height.toFloat()){drawOverview()}
                    }
                }
            }
        }
    }
}
