package com.asterion.nexus

import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import kotlinx.coroutines.flow.collect

/** Retain the identity of the viewed original, never only its old ordinal.
 * An incomplete listing is not evidence that the saved version disappeared. */
internal object NexusPagedAnchorPolicy {
    const val WAIT = -2
    const val MISSING = -1
    fun resolve(saved:String?,keys:List<String>,complete:Boolean):Int {
        if(saved==null)return MISSING
        val index=keys.indexOf(saved)
        return if(index>=0)index else if(complete)MISSING else WAIT
    }
}

@Composable
private fun NexusRestorePagedAnchor(
    owner:Any,keys:List<String>,scope:String,complete:Boolean,canPage:Boolean,onMore:()->Unit,
    position:()->Pair<Int,Int>?,scrolling:()->Boolean,move:suspend (Int,Int)->Unit
):Boolean {
    var saved by rememberSaveable(scope){mutableStateOf<String?>(null)}
    var offset by rememberSaveable(scope){mutableIntStateOf(0)}
    val currentPosition by rememberUpdatedState(position)
    val currentMove by rememberUpdatedState(move)
    val inGesture by rememberUpdatedState(scrolling)
    val requestMore by rememberUpdatedState(onMore)
    val pending=NexusPagedAnchorPolicy.resolve(saved,keys,complete)==NexusPagedAnchorPolicy.WAIT
    LaunchedEffect(owner,keys,scope,complete,canPage){
        when(val target=NexusPagedAnchorPolicy.resolve(saved,keys,complete)){
            NexusPagedAnchorPolicy.WAIT->{
                if(canPage)requestMore()
                return@LaunchedEffect
            }
            NexusPagedAnchorPolicy.MISSING->{if(complete&&saved!=null){saved=null;offset=0}}
            else->{
                if(!inGesture()&&currentPosition()!=Pair(target,offset))currentMove(target,offset)
            }
        }
        snapshotFlow{currentPosition()}.collect{current->
            if(current!=null)keys.getOrNull(current.first)?.let{
                saved=it
                offset=current.second
            }
        }
    }
    return pending
}

@Composable
internal fun NexusRestoreListAnchor(state:LazyListState,keys:List<String>,scope:String,
    complete:Boolean,canPage:Boolean,onMore:()->Unit):Boolean =
    NexusRestorePagedAnchor(state,keys,scope,complete,canPage,onMore,
        position={
            val i=state.firstVisibleItemIndex
            if(state.isScrollInProgress||state.layoutInfo.visibleItemsInfo.none{it.index==i&&it.key==keys.getOrNull(i)})null
            else Pair(i,state.firstVisibleItemScrollOffset)
        },scrolling={state.isScrollInProgress},move={i,o->state.scrollToItem(i,o)})

@Composable
internal fun NexusRestoreGridAnchor(state:LazyGridState,keys:List<String>,scope:String,
    complete:Boolean,canPage:Boolean,onMore:()->Unit):Boolean =
    NexusRestorePagedAnchor(state,keys,scope,complete,canPage,onMore,
        position={
            val i=state.firstVisibleItemIndex
            if(state.isScrollInProgress||state.layoutInfo.visibleItemsInfo.none{it.index==i&&it.key==keys.getOrNull(i)})null
            else Pair(i,state.firstVisibleItemScrollOffset)
        },scrolling={state.isScrollInProgress},move={i,o->state.scrollToItem(i,o)})

@Composable
internal fun NexusRestorePagerAnchor(state:PagerState,keys:List<String>,scope:String,
    complete:Boolean,canPage:Boolean,onMore:()->Unit):Boolean =
    NexusRestorePagedAnchor(state,keys,scope,complete,canPage,onMore,
        position={
            val i=state.settledPage
            if(state.isScrollInProgress||state.layoutInfo.visiblePagesInfo.none{it.index==i}||i !in keys.indices)null
            else Pair(i,0)
        },scrolling={state.isScrollInProgress},move={i,_->state.scrollToPage(i)})
