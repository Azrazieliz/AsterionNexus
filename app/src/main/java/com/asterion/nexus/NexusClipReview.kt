package com.asterion.nexus

import android.graphics.Bitmap
import android.media.MediaMetadataRetriever
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** The edit list is authoritative. Missing/invalid trims cannot be silently
 * clamped to create plausible looking output offsets or preview frames. */
internal object NexusCutLayout {
    data class Span(val start:Long?,val end:Long?,val duration:Long)
    /** Android's interactive video positions are signed milliseconds.
     * An incomplete field or invalid mark must never turn into a cut at
     * zero, the last frame or the neighbouring boundary. */
    data class Marks(val start:Int,val end:Int)
    /** Context never changes a retained edge. It can only show up to
     * four seconds either side inside the actual source or adjacent cuts. */
    fun around(cue:Long,duration:Long,earliest:Long=0L,latest:Long=duration):Marks{
        require(duration in 1L..Int.MAX_VALUE.toLong() && earliest>=0L && latest<=duration &&
            earliest<latest && cue in earliest..latest)
        return Marks(maxOf(earliest,cue-4000L).toInt(),minOf(latest,cue+4000L).toInt())
    }
    fun preview(span:Span):Marks? {
        val start=span.start?:return null
        val end=span.end?:return null
        if(span.duration !in 1L..Int.MAX_VALUE.toLong() || start<0 || start>=end || end>span.duration)return null
        return Marks(start.toInt(),end.toInt())
    }
    data class Cut(val offset:Long?,val until:Long?,val sampleUs:Long?,val fraction:Pair<Float,Float>?)
    fun place(spans:List<Span>):List<Cut>{
        var cursor:Long?=0L
        return spans.map{span->
            val start=span.start;val end=span.end
            val offset=cursor
            if(start==null || end==null || start<0 || end<=start || end>span.duration){
                cursor=null
                Cut(offset,null,null,null)
            }else{
                val length=end-start
                cursor=offset?.takeIf{it<=Long.MAX_VALUE-length}?.plus(length)
                // Never sample a neighbouring cut, even for a one-ms mark.
                val sample=start+minOf(750L,(length-1)/2)
                Cut(offset,cursor,sample.takeIf{it<=Long.MAX_VALUE/1000}?.times(1000),
                    (start.toFloat()/span.duration) to (end.toFloat()/span.duration))
            }
        }
    }
    fun clock(ms:Long?):String{
        if(ms==null)return "—"
        return (ms/60_000).toString()+":"+(ms/1000%60).toString().padStart(2,'0')+
            "."+(ms%1000).toString().padStart(3,'0')
    }
    fun focus(index:Int,moveBy:Int,newSize:Int):Int =
        (index+moveBy).coerceIn(0,(newSize-1).coerceAtLeast(0))
}

internal data class NexusReviewClip(val source:NexusVideoExport.Source,val span:NexusCutLayout.Span)
internal data class NexusReviewSequence(val clips:List<NexusReviewClip>,val focus:Int,val locked:Boolean)
private val reviewDecoder=Semaphore(1)

@Composable
private fun ClipFrame(clip:NexusReviewClip,sampleUs:Long?,locked:Boolean){
    var frame by remember(clip.source.item.sha256,sampleUs,clip.source.file){mutableStateOf<Bitmap?>(null)}
    LaunchedEffect(clip.source.item.sha256,sampleUs,clip.source.file,locked){
        if(locked || sampleUs==null || frame!=null)return@LaunchedEffect
        // A rapid edit or fling cancels unstarted sampling. Use only
        // the source that was already verified for this editor lease.
        delay(180)
        try{
            frame=reviewDecoder.withPermit{
                runInterruptible(Dispatchers.IO){
                    val reader=MediaMetadataRetriever()
                    try{
                        reader.setDataSource(clip.source.file.absolutePath)
                        reader.getScaledFrameAtTime(sampleUs,MediaMetadataRetriever.OPTION_CLOSEST,320,180)
                    }finally{reader.release()}
                }
            }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){frame=null}
        catch(_:OutOfMemoryError){frame=null}
    }
    val bitmap=frame
    if(bitmap!=null)Image(bitmap.asImageBitmap(),clip.source.item.displayName,
        Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
    else Text(if(sampleUs==null)"Check marks" else "Clip preview",style=MaterialTheme.typography.labelLarge)
}

@Composable
internal fun NexusClipReview(sequence:NexusReviewSequence,onSelect:(Int)->Unit){
    val clips=sequence.clips
    if(clips.isEmpty())return
    val cuts=remember(clips){NexusCutLayout.place(clips.map{it.span})}
    val list=rememberLazyListState()
    val selected=cuts[sequence.focus]
    LaunchedEffect(sequence.focus,clips.size){
        val shown=list.layoutInfo.visibleItemsInfo.firstOrNull{it.index==sequence.focus}
        if(shown==null || shown.offset<list.layoutInfo.viewportStartOffset ||
            shown.offset+shown.size>list.layoutInfo.viewportEndOffset)list.scrollToItem(sequence.focus)
    }
    Column(Modifier.fillMaxWidth().padding(vertical=8.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
            Text("Clip ${sequence.focus+1} / ${clips.size}",style=MaterialTheme.typography.titleMedium)
            Text("Cut · "+NexusCutLayout.clock(cuts.last().until),style=MaterialTheme.typography.titleMedium)
        }
        LazyRow(Modifier.fillMaxWidth(),state=list,horizontalArrangement=Arrangement.spacedBy(8.dp)){
            items(clips.size){index->
                val current=sequence.focus==index
                val clip=clips[index]
                val cut=cuts[index]
                val accent=MaterialTheme.colorScheme.primary
                val track=MaterialTheme.colorScheme.outline
                Surface(modifier=Modifier.width(152.dp).clickable(enabled=!sequence.locked,
                    onClickLabel=if(current)"Preview and mark clip" else "Edit clip ${index+1}"){
                    onSelect(index)
                },shape=MaterialTheme.shapes.small,color=MaterialTheme.colorScheme.surfaceVariant,
                    border=if(current)BorderStroke(2.dp,accent) else null){
                    Column{
                        Box(Modifier.fillMaxWidth().aspectRatio(16f/9f),contentAlignment=Alignment.Center){
                            ClipFrame(clip,cut.sampleUs,sequence.locked)
                        }
                        Canvas(Modifier.fillMaxWidth().height(4.dp)){
                            drawRect(track)
                            cut.fraction?.let{(a,b)->
                                drawRect(accent,Offset(a*size.width,0f),Size((b-a)*size.width,size.height))
                            }
                        }
                        Text("${index+1}. "+clip.source.item.displayName,Modifier.padding(6.dp),
                            style=MaterialTheme.typography.labelLarge,maxLines=1,overflow=TextOverflow.Ellipsis)
                    }
                }
            }
        }
        Text(if(selected.until==null)"Correct the marked ranges to calculate output time"
            else "In output  "+NexusCutLayout.clock(selected.offset)+"  →  "+NexusCutLayout.clock(selected.until),
            style=MaterialTheme.typography.bodyMedium)
    }
}
