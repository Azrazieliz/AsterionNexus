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
    private val pending=java.util.concurrent.ConcurrentHashMap<String,Float>()
    private class GeometryDb(context:android.content.Context):
        android.database.sqlite.SQLiteOpenHelper(context.applicationContext,"nexus-gallery-geometry-v2.db",null,1){
        override fun onCreate(db:android.database.sqlite.SQLiteDatabase){
            db.execSQL("CREATE TABLE ratios(identity TEXT PRIMARY KEY,ratio REAL NOT NULL)")
        }
        override fun onUpgrade(db:android.database.sqlite.SQLiteDatabase,old:Int,new:Int){}
    }
    @Volatile private var database:GeometryDb?=null
    private fun db(context:android.content.Context):GeometryDb=database?:synchronized(this){
        database?:GeometryDb(context).also{database=it}
    }
    /** Migrate every retained legacy measurement once, without clearing the
     * old store until the transaction has committed. The 12k bound applies
     * to memory only, never to the full Library's persistent geometry. */
    @Synchronized fun restore(context:android.content.Context){
        val prefs=context.getSharedPreferences("nexus_gallery_geometry",android.content.Context.MODE_PRIVATE)
        if(prefs.getBoolean("sqlite_migrated",false))return
        val target=db(context).writableDatabase
        target.beginTransactionNonExclusive()
        try{
            prefs.all.forEach{(key,value)->
                if(key.matches(Regex("[0-9a-f]{64}"))&&value is Float&&value.isFinite()&&value>0f){
                    target.execSQL("INSERT OR IGNORE INTO ratios(identity,ratio) VALUES(?,?)",arrayOf(key,ratio(value)))
                    diskRatios.put(key,ratio(value))
                }
            }
            target.setTransactionSuccessful()
        }finally{target.endTransaction()}
        prefs.edit().putBoolean("sqlite_migrated",true).commit()
    }
    fun prime(context:android.content.Context,keys:List<String>){
        restore(context)
        val missing=keys.map(NexusOriginalStore::sourceKey).distinct().filter{diskRatios.get(it)==null}
        val source=db(context).readableDatabase
        missing.chunked(256).forEach{batch->
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Geometry read cancelled")
            source.rawQuery("SELECT identity,ratio FROM ratios WHERE identity IN ("+
                batch.joinToString(","){"?"}+")",batch.toTypedArray()).use{c->
                while(c.moveToNext())diskRatios.put(c.getString(0),ratio(c.getFloat(1)))
            }
        }
    }
    fun known(key:String,fallback:Float):Float=observed.get(key)
        ?:diskRatios.get(NexusOriginalStore.sourceKey(key))?:fallback
    fun remember(context:android.content.Context,key:String,value:Float){
        val measured=ratio(value)
        if(observed.get(key)==measured)return
        observed.put(key,measured)
        val hashed=NexusOriginalStore.sourceKey(key)
        if(diskRatios.get(hashed)==measured)return
        diskRatios.put(hashed,measured);pending[hashed]=measured
        queueWrite(context.applicationContext)
    }
    private fun queueWrite(context:android.content.Context){
        if(!writeQueued.compareAndSet(false,true))return
        writer.schedule({
            try{
                val snapshot=pending.entries.associate{it.key to it.value}
                if(snapshot.isNotEmpty()){
                    restore(context)
                    val target=db(context).writableDatabase
                    target.beginTransactionNonExclusive()
                    try{
                        snapshot.forEach{(key,value)->
                            target.execSQL("INSERT OR REPLACE INTO ratios(identity,ratio) VALUES(?,?)",arrayOf(key,value))
                        }
                        target.setTransactionSuccessful()
                    }finally{target.endTransaction()}
                    snapshot.forEach{(key,value)->pending.remove(key,value)}
                }
            }catch(_:Exception){/* Preserve pending measurements for retry. */}
            finally{
                writeQueued.set(false)
                if(pending.isNotEmpty())queueWrite(context)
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
    fun anchorRow(keys:List<String>,rows:List<Row>,key:String):Int{
        val entry=keys.indexOf(key)
        if(entry<0)return -1
        return rows.indexOfFirst{entry>=it.start&&entry<it.end}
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
    anchorScope:String="",
    entriesComplete:Boolean=true,
    restoreCanPage:Boolean=false,
    onMissingAnchor:()->Unit={},
    cell:@Composable (T,Modifier,(Float)->Unit)->Unit
){
    val context=androidx.compose.ui.platform.LocalContext.current.applicationContext
    val keys=entries.map(keyOf)
    // Preload only the initial/new catalogue keys, not every stored image.
    // Wait for this small local metadata lookup before planning a new page;
    // never repack existing rows after a preview arrives.
    var primed by remember{mutableStateOf<List<String>>(emptyList())}
    LaunchedEffect(context,keys){
        val prefix=primed.size.takeIf{keys.size>=it&&keys.subList(0,it)==primed}?:0
        try{kotlinx.coroutines.runInterruptible(kotlinx.coroutines.Dispatchers.IO){
            NexusGalleryRows.prime(context,keys.drop(prefix))
        }}catch(cancelled:kotlinx.coroutines.CancellationException){throw cancelled}
        catch(_:Exception){/* Stable fallback geometry; visible media still load. */}
        primed=keys
    }
    val plannedCount=if(primed==keys)keys.size else if(keys.size>=primed.size&&keys.subList(0,primed.size)==primed)primed.size else 0
    val plannedKeys=keys.take(plannedCount)
    // Keep row identity and geometry through late thumbnails and paging.
    // Preview dimensions are learned without triggering a layout invalidation.
    val previous=remember{arrayOfNulls<NexusGalleryRows.Layout>(1)}
    val layout=remember(plannedKeys,density){
        NexusGalleryRows.layout(previous[0],plannedKeys,density){index->
            NexusGalleryRows.known(plannedKeys[index],initialRatio(entries[index]))
        }
    }
    SideEffect{previous[0]=layout}
    val proportions=layout.proportions
    val rows=layout.rows
    val list=rememberLazyListState()
    val onVisibleCurrent by rememberUpdatedState(onVisible)
    val updateDensity by rememberUpdatedState(onDensity)
    val currentDensity by rememberUpdatedState(density)
    var anchorKey by androidx.compose.runtime.saveable.rememberSaveable(anchorScope){mutableStateOf<String?>(null)}
    var anchorOffset by androidx.compose.runtime.saveable.rememberSaveable(anchorScope){mutableIntStateOf(0)}
    val requestAnchorPage by rememberUpdatedState(onMissingAnchor)
    LaunchedEffect(list,rows,keys,entriesComplete,restoreCanPage,anchorScope){
        val prior=anchorKey
        if(prior!=null&&!list.isScrollInProgress){
            val row=NexusGalleryRows.anchorRow(keys,rows,prior)
            if(row>=0){
                if(row!=list.firstVisibleItemIndex||anchorOffset!=list.firstVisibleItemScrollOffset)
                    list.scrollToItem(row,anchorOffset)
            }else if(prior in keys||!entriesComplete){
                // A cold restoration can initially have only page one.
                // Neither a partial catalogue nor unprimed row geometry
                // establishes the saved version's absence. Preserve its
                // identity and continue normal bounded metadata paging.
                if(prior !in keys&&restoreCanPage)requestAnchorPage()
                return@LaunchedEffect
            }else{
                anchorKey=null
                anchorOffset=0
            }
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
