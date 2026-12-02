package com.asterion.nexus

import android.graphics.Bitmap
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

/** Video browsing is intentionally independent of artwork density and pinch layout. */
@Composable
internal fun <T> NexusTwoColumnVideoGrid(entries:List<T>,modifier:Modifier=Modifier,
    keyOf:(T)->String,onVisible:(Int)->Unit={},footer:@Composable ()->Unit={},
    cell:@Composable (T)->Unit){
    val state=rememberLazyGridState()
    val onVisibleCurrent by rememberUpdatedState(onVisible)
    LaunchedEffect(state,entries.size){
        snapshotFlow{state.layoutInfo.visibleItemsInfo.lastOrNull()?.index?.coerceAtMost(entries.lastIndex)?:-1}
            .collect{onVisibleCurrent(it)}
    }
    LazyVerticalGrid(columns=GridCells.Fixed(2),state=state,modifier=modifier.fillMaxWidth(),
        contentPadding=PaddingValues(horizontal=4.dp,vertical=4.dp),
        horizontalArrangement=Arrangement.spacedBy(4.dp),verticalArrangement=Arrangement.spacedBy(8.dp)){
        items(entries,key=keyOf){cell(it)}
        item(key="video-grid-footer",span={GridItemSpan(maxLineSpan)}){footer()}
    }
}
@OptIn(ExperimentalFoundationApi::class)
@Composable
internal fun NexusVideoTile(title:String,preview:Bitmap?,selected:Boolean,onOpen:()->Unit,onLong:()->Unit){
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
        .combinedClickable(onClick=onOpen,onLongClick=onLong).semantics{contentDescription="Open "+title}){
        Box(Modifier.fillMaxWidth().aspectRatio(16f/9f).background(NexusVisual.imageBackdrop),contentAlignment=Alignment.Center){
            if(preview!=null)Image(preview.asImageBitmap(),title,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
            else Text("Preview unavailable",color=NexusVisual.muted,style=MaterialTheme.typography.labelSmall)
            Surface(Modifier.align(Alignment.BottomEnd).padding(5.dp),shape=RoundedCornerShape(6.dp),color=NexusVisual.panel){
                Text(if(selected)"Selected" else "▶",Modifier.padding(horizontal=7.dp,vertical=3.dp),color=NexusVisual.text)
            }
        }
        Text(title,Modifier.padding(horizontal=5.dp,vertical=4.dp),color=NexusVisual.text,
            style=MaterialTheme.typography.labelMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
    }
}
