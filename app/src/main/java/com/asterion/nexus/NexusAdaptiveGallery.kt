package com.asterion.nexus

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.*
import kotlinx.coroutines.delay
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs

/** Row composition is driven by actual preview proportions, not fixed lanes.
 * The catalogue remains the source of order and identity. No original is
 * decoded or acquired merely to establish a gallery layout. */
internal object NexusGalleryRows {
    private val observed=android.util.LruCache<String,Float>(12000)
    fun known(key:String,fallback:Float):Float=observed.get(key)?:fallback
    fun remember(key:String,ratio:Float){observed.put(key,ratio)}
    data class Row(val start:Int,val end:Int,val sum:Float)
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
        return rows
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
    val ratios=remember{mutableStateMapOf<String,Float>()}
    val keys=remember(entries){entries.map(keyOf)}
    val seedRatios=remember(keys){entries.map{NexusGalleryRows.known(keyOf(it),initialRatio(it))}}
    // Keep measurements only for this catalogue. Versioned keys invalidate
    // replaced originals; new metadata pages do not reset known proportions.
    LaunchedEffect(keys){
        val current=keys.toHashSet()
        ratios.keys.toList().filterNot{it in current}.forEach{ratios.remove(it)}
    }
    val proportions=keys.mapIndexed{i,id->NexusGalleryRows.ratio(ratios[id]?:seedRatios[i])}
    val rows=remember(proportions,density){NexusGalleryRows.plan(proportions,density)}
    val list=rememberLazyListState()
    val pending=remember{mutableMapOf<String,Float>()}
    var measurementEpoch by remember{mutableIntStateOf(0)}
    // Batch asynchronous measurements after scrolling stops. A completed
    // preview may update pixels immediately but must not move touched rows.
    LaunchedEffect(measurementEpoch,list.isScrollInProgress,keys){
        if(!list.isScrollInProgress&&pending.isNotEmpty()){
            delay(100L)
            val visibleKeys=keys.toHashSet()
            val batch=pending.toMap();pending.clear()
            batch.forEach{(id,value)->if(id in visibleKeys)ratios[id]=value}
        }
    }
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
                val height=if(index<rows.lastIndex)naturalHeight.coerceAtMost(width*1.35f)
                    else naturalHeight.coerceAtMost(cap.coerceAtLeast(width*.44f))
                Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(1.dp,androidx.compose.ui.Alignment.CenterHorizontally)){
                    for(i in row.start until row.end){
                        val item=entries[i]
                        val id=keys[i]
                        key(id){
                            cell(item,Modifier.width((height*proportions[i]).coerceAtLeast(1.dp)).height(height)){measured->
                                val value=NexusGalleryRows.ratio(measured)
                                NexusGalleryRows.remember(id,value)
                                if(abs((pending[id]?:ratios[id]?:seedRatios[i])-value)>.015f){
                                    pending[id]=value
                                    measurementEpoch++
                                }
                            }
                        }
                    }
                }
            }
            item(key="gallery-footer"){footer()}
        }
    }
}
