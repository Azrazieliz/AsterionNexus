package com.asterion.nexus

import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp

/** The selected cover is the surface. Pagination is by exact observation;
 * refreshing a neighbour never substitutes an ordinal for a missing book. */
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun <T> NexusCoverDeck(
    items:List<T>,keyOf:(T)->String,title:(T)->String,folder:(T)->Boolean,
    selected:(T)->Boolean,select:(T)->Unit,open:(T)->Unit,
    hasMore:Boolean,loading:Boolean,onMore:()->Unit,anchorScope:String,indexComplete:Boolean,
    firstOffset:Int=0,onEarlier:()->Unit={},
    linkedAnchor:NexusLinkedAnchor?=null,identityOf:(T)->String=keyOf,
    cover:@Composable (T)->HomePreview
){
    if(items.isEmpty())return
    val pager=rememberPagerState(pageCount={items.size})
    val pending=NexusRestorePagerAnchor(pager,items.map(keyOf),anchorScope,indexComplete,hasMore&&!loading,onMore,linkedAnchor,items.map(identityOf))
    LaunchedEffect(pager.settledPage,items.size,hasMore,loading,pending,firstOffset){
        if(loading||pending)return@LaunchedEffect
        val at=pager.settledPage
        if(firstOffset>0&&at<=2){
            if(pager.layoutInfo.visiblePagesInfo.any{it.index==at&&it.key==items.getOrNull(at)?.let(keyOf)})onEarlier()
        }else if(hasMore&&at>=items.lastIndex-2)onMore()
    }
    val motion=android.animation.ValueAnimator.areAnimatorsEnabled()
    Column(Modifier.fillMaxSize(),horizontalAlignment=Alignment.CenterHorizontally){
        if(pending||loading)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
        BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()){
            val gutter=(maxWidth*.06f).coerceIn(12.dp,48.dp)
            HorizontalPager(state=pager,contentPadding=PaddingValues(horizontal=gutter),
                pageSpacing=6.dp,beyondViewportPageCount=1,modifier=Modifier.fillMaxSize(),key={keyOf(items[it])}){index->
                val item=items[index]
                val value=cover(item)
                val name=title(item)
                val directory=folder(item)
                val picked=selected(item)
                Box(Modifier.fillMaxSize().graphicsLayer{
                    val distance=kotlin.math.abs((pager.currentPage-index)+pager.currentPageOffsetFraction).coerceIn(0f,1f)
                    val scale=if(motion)1f-.065f*distance else 1f
                    scaleX=scale;scaleY=scale
                }.padding(vertical=6.dp)
                    .background(NexusVisual.imageBackdrop)
                    .combinedClickable(onClick={open(item)},onLongClick={select(item)})
                    .semantics{
                        contentDescription=(if(directory)"Book folder: " else "Book: ")+name
                        if(picked)stateDescription="Selected"
                    },contentAlignment=Alignment.Center){
                    val bitmap=value.image
                    if(bitmap!=null)Image(bitmap.asImageBitmap(),null,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                    else Column(horizontalAlignment=Alignment.CenterHorizontally,
                        modifier=Modifier.padding(24.dp)){
                        if(directory)NexusMediaGlyph("folder",NexusVisual.silver,Modifier.size(40.dp))
                        Text(name,color=NexusVisual.text,style=MaterialTheme.typography.titleMedium,
                            maxLines=4,overflow=TextOverflow.Ellipsis)
                        when{
                            value.loading->LinearProgressIndicator(Modifier.fillMaxWidth(.6f).height(2.dp))
                            value.failed->TextButton(onClick=value.retry){Text("Cover failed · Retry")}
                            !directory->TextButton(onClick=value.retry){Text("No cover · Retry")}
                            else->Unit
                        }
                    }
                    if(picked)Text("✓",Modifier.align(Alignment.TopEnd).padding(10.dp),color=NexusVisual.accent)
                }
            }
        }
        val current=items.getOrNull(pager.currentPage)?:items.last()
        Row(Modifier.fillMaxWidth().padding(horizontal=16.dp,vertical=6.dp),
            verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(12.dp)){
            if(folder(current))NexusMediaGlyph("folder",NexusVisual.silver,Modifier.size(20.dp))
            Text(title(current),Modifier.weight(1f),color=NexusVisual.text,
                style=MaterialTheme.typography.bodyMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
            val page=firstOffset+(pager.currentPage+1).coerceIn(1,items.size)
            Text(if(indexComplete)"$page / ${firstOffset+items.size}" else "$page / ${firstOffset+items.size} loaded",
                color=NexusVisual.muted,style=MaterialTheme.typography.labelMedium)
        }
    }
}
