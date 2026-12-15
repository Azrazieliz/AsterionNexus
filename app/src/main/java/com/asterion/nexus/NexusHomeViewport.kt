package com.asterion.nexus

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.items
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.collect

/** Only actual shelves are emitted. Keep their order alongside the lazy
 * content so restoration doesn't have to reproduce any availability rules. */
internal class NexusHomeRows {
    class Shelf(val key:String,val content:@Composable ()->Unit)
    val rows=mutableListOf<Shelf>()
    fun item(key:String,content:@Composable ()->Unit){rows.add(Shelf(key,content))}
}

private data class HomePosition(val moving:Boolean,val key:String?,val index:Int,val offset:Int)

/**
 * The first layout after a viewer closes may contain only the account row.
 * A list index restored against that temporary subset gets clamped and lost.
 * Follow the exact saved key as real shelves arrive, or stay at the top if
 * the owner hadn't scrolled. Any manual scrolling takes priority, even when
 * the old key is still missing. Never retain a credential, URL or media URI.
 */
@Composable
internal fun NexusHomeAnchor(
    list:LazyListState,keys:List<String>,scope:String,active:Boolean,epoch:Int
){
    var saved by rememberSaveable(scope){mutableStateOf("")}
    var offset by rememberSaveable(scope){mutableIntStateOf(0)}
    var pending by remember(list,scope,active,epoch){mutableStateOf<String?>(saved)}
    LaunchedEffect(list,scope,active,epoch,keys){
        if(!active||list.isScrollInProgress||keys.isEmpty())return@LaunchedEffect
        val target=pending?:return@LaunchedEffect
        val wanted=if(target.isEmpty())0 else keys.indexOf(target)
        if(wanted>=0)list.requestScrollToItem(wanted,if(target.isEmpty())0 else offset)
    }
    LaunchedEffect(list,scope,active,epoch){
        if(!active)return@LaunchedEffect
        snapshotFlow{
            val index=list.firstVisibleItemIndex
            val key=list.layoutInfo.visibleItemsInfo.firstOrNull{it.index==index}?.key as? String
            HomePosition(list.isScrollInProgress,key,index,list.firstVisibleItemScrollOffset)
        }.collect{position->
            if(position.moving)pending=null
            else if(pending==null&&position.key!=null){
                saved=if(position.index==0&&position.offset==0)"" else position.key
                offset=position.offset
            }
        }
    }
}

@Composable
internal fun NexusHomeViewport(
    list:LazyListState,modifier:Modifier,firstShelf:String,active:Boolean,epoch:Int,
    content:NexusHomeRows.()->Unit
){
    val shelves=NexusHomeRows().apply(content).rows
    NexusHomeAnchor(list,shelves.map{it.key},firstShelf,active,epoch)
    LazyColumn(state=list,modifier=modifier,
        contentPadding=PaddingValues(start=10.dp,end=10.dp,top=8.dp,bottom=8.dp),
        verticalArrangement=Arrangement.spacedBy(12.dp)){
        items(shelves,key={it.key}){row->row.content()}
    }
}
