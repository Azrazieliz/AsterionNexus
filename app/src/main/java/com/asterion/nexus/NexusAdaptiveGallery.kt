package com.asterion.nexus

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/** Row composition is driven by actual preview proportions, not fixed lanes.
 * The catalogue remains the source of order and identity. No original is
 * decoded or acquired merely to establish a gallery layout. */
internal object NexusGalleryRows {
    private val observed by lazy{android.util.LruCache<String,Float>(12000)}
    private val diskRatios by lazy{android.util.LruCache<String,Float>(12000)}
    private val writer by lazy{java.util.concurrent.Executors.newSingleThreadScheduledExecutor()}
    private val writeQueued=java.util.concurrent.atomic.AtomicBoolean(false)
    private val changed=java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var loaded=false
    private fun prefs(context:android.content.Context)=context.getSharedPreferences("nexus_gallery_geometry",android.content.Context.MODE_PRIVATE)
    /** Only hashed revision identities and measured ratios are retained.
     * This small presentation cache does not store original media or paths. */
    @Synchronized fun restore(context:android.content.Context){
        if(loaded)return
        prefs(context).all.entries.take(12000).forEach{(key,value)->
            if(key.matches(Regex("[0-9a-f]{64}"))&&value is Float&&value.isFinite()&&value>0f)
                diskRatios.put(key,ratio(value))
        }
        loaded=true
    }
    fun known(key:String,fallback:Float):Float=observed.get(key)
        ?:diskRatios.get(NexusOriginalStore.sourceKey(key))?:fallback
    fun remember(context:android.content.Context,key:String,value:Float){
        val measured=ratio(value)
        if(observed.get(key)==measured)return
        observed.put(key,measured)
        val hashed=NexusOriginalStore.sourceKey(key)
        if(diskRatios.get(hashed)==measured)return
        diskRatios.put(hashed,measured);changed.set(true)
        queueWrite(context.applicationContext)
    }
    private fun queueWrite(context:android.content.Context){
        if(!writeQueued.compareAndSet(false,true))return
        writer.schedule({
            try{
                if(changed.getAndSet(false)){
                    val snapshot=diskRatios.snapshot()
                    val edit=prefs(context).edit().clear()
                    snapshot.forEach{(key,value)->edit.putFloat(key,value)}
                    if(!edit.commit())changed.set(true)
                }
            }finally{
                writeQueued.set(false)
                if(changed.get())queueWrite(context)
            }
        },2,java.util.concurrent.TimeUnit.SECONDS)
    }
    data class Row(val start:Int,val end:Int,val sum:Float,val tail:Boolean=false)
    data class Layout(val keys:List<String>,val proportions:List<Float>,val rows:List<Row>,val density:Int)
    /** An append cannot repack already-visible rows. Apply newly learned geometry
     * at the next explicit density change or catalogue replacement. */
    fun layout(previous:Layout?,keys:List<String>,measured:List<Float>,density:Int):Layout=
        layout(previous,keys,density){index->measured[index]}
    fun layout(previous:Layout?,keys:List<String>,density:Int,measured:(Int)->Float):Layout{
        val prefix=previous?.takeIf{it.density==density&&keys.size>=it.keys.size&&keys.subList(0,it.keys.size)==it.keys}
        val start=prefix?.keys?.size?:0
        if(prefix!=null&&start==keys.size)return prefix
        // Only new entries need revision hashing and proportion lookup.
        // Recompute the full catalogue only after a real density change.
        val tail=(start until keys.size).map{ratio(measured(it))}
        return Layout(keys,(prefix?.proportions?:emptyList())+tail,
            (prefix?.rows?:emptyList())+plan(tail,density).map{it.copy(start=it.start+start,end=it.end+start)},density)
    }
    fun ratio(value:Float):Float=if(value.isFinite()&&value>0f)value.coerceIn(.18f,8f) else 1f
    fun plan(values:List<Float>,density:Int):List<Row>{
        val target=density.coerceIn(2,5)*.76f
        val rows=ArrayList<Row>()
        var first=0
        while(first<values.size){
            val initial=ratio(values[first])
            val wide=if(density<=3)1.65f else target*.9f
            if(initial>=wide){
                rows.add(Row(first,first+1,initial));first++;continue
            }
            var end=first+1
            var sum=initial
            while(end<values.size&&end-first<density.coerceIn(2,5)+1){
                val next=ratio(values[end])
                if(next>=wide&&sum>=target*.65f)break
                if(sum>=target*.8f&&abs(sum-target)<=abs(sum+next-target))break
                sum+=next;end++
                if(sum>=target)break
            }
            rows.add(Row(first,end,sum));first=end
        }
        return rows.mapIndexed{index,row->row.copy(tail=index==rows.lastIndex)}
    }
}

@Composable
internal fun <T> NexusAdaptiveGallery(
    entries:List<T>,
    density:Int,
    onDensity:(Int)->Unit,
    modifier:Modifier=Modifier,
    keyOf:(T)->String,
    initialRatio:(T)->Float={1f},
    onVisible:(Int)->Unit={},
    footer:@Composable ()->Unit={},
    contentPadding:PaddingValues=PaddingValues(0.dp),
    cell:@Composable (T,Modifier,(Float)->Unit)->Unit
){
    val context=androidx.compose.ui.platform.LocalContext.current.applicationContext
    LaunchedEffect(context){
        try{kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO){NexusGalleryRows.restore(context)}}
        catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}
        catch(_:Exception){/* Stable fallback geometry; visible media still load. */}
    }
    // A cold geometry cache is not a reason to block the actual catalogue.
    val keys=remember(entries){entries.map(keyOf)}
    // Keep row identity and geometry through late thumbnails and paging.
    // Preview dimensions are learned without triggering a layout invalidation.
    val previous=remember{arrayOfNulls<NexusGalleryRows.Layout>(1)}
    val layout=remember(keys,density){
        NexusGalleryRows.layout(previous[0],keys,density){index->
            NexusGalleryRows.known(keys[index],initialRatio(entries[index]))
        }
    }
    SideEffect{previous[0]=layout}
    val proportions=layout.proportions
    val rows=layout.rows
    val list=rememberLazyListState()
    val onVisibleCurrent by rememberUpdatedState(onVisible)
    val updateDensity by rememberUpdatedState(onDensity)
    val currentDensity by rememberUpdatedState(density)
    var anchorKey by androidx.compose.runtime.saveable.rememberSaveable{mutableStateOf<String?>(null)}
    var anchorOffset by androidx.compose.runtime.saveable.rememberSaveable{mutableIntStateOf(0)}
    LaunchedEffect(list,rows,keys){
        val prior=anchorKey
        if(prior!=null&&!list.isScrollInProgress){
            val entry=keys.indexOf(prior)
            val row=rows.indexOfFirst{entry>=it.start&&entry<it.end}
            if(row>=0&&row!=list.firstVisibleItemIndex)list.scrollToItem(row,anchorOffset)
        }
        snapshotFlow{list.firstVisibleItemIndex to list.firstVisibleItemScrollOffset}.collect{position->
            rows.getOrNull(position.first)?.let{
                anchorKey=keys[it.start]
                anchorOffset=position.second
            }
        }
    }
    LaunchedEffect(list,rows,keys){
        snapshotFlow{
            val last=list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1
            rows.getOrNull(last)?.end?.minus(1)?:if(last>=rows.size)entries.lastIndex else -1
        }.collect{onVisibleCurrent(it)}
    }
    BoxWithConstraints(modifier.fillMaxWidth()){
        val width=maxWidth
        LazyColumn(state=list,modifier=Modifier.fillMaxSize().pointerInput(Unit){
            awaitEachGesture{
                var zoom=1f
                do{
                    val event=awaitPointerEvent()
                    if(event.changes.count{it.pressed}>=2){
                        zoom*=event.calculateZoom()
                        if(zoom>=1.24f||zoom<=.81f){
                            updateDensity((currentDensity+if(zoom>=1.24f)-1 else 1).coerceIn(2,5))
                            zoom=1f
                        }
                        event.changes.forEach{it.consume()}
                    }
                }while(event.changes.any{it.pressed})
            }
        },verticalArrangement=Arrangement.spacedBy(1.dp),contentPadding=contentPadding){
            items(count=rows.size,key={index->"row:"+keys[rows[index].start]}){index->
                val row=rows[index]
                val count=row.end-row.start
                val available=(width-1.dp*(count-1)).coerceAtLeast(1.dp)
                val naturalHeight=available/row.sum
                // An incomplete portrait row must not stretch to screen height.
                // A single landscape can use the entire width.
                val cap=if(count==1&&row.sum>=1.45f)width*.72f else width/density.coerceIn(2,5)*1.45f
                // A completed aspect-aware row fills its available width.
                // Only an unfinished last row keeps the current density;
                // do not shrink completed media merely to meet a height cap.
                val height=if(row.tail&&count<density&&row.sum<1.45f)
                    naturalHeight.coerceAtMost(cap) else naturalHeight
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(1.dp,androidx.compose.ui.Alignment.Start)){
                    for(i in row.start until row.end){
                        val item=entries[i]
                        val id=keys[i]
                        key(id){
                            cell(item,Modifier.width((height*proportions[i]).coerceAtLeast(1.dp)).height(height)){measured->
                                val value=NexusGalleryRows.ratio(measured)
                                NexusGalleryRows.remember(context,id,value)

                            }
                        }
                    }
                }
            }
            item(key="gallery-footer"){footer()}
        }
    }
}
