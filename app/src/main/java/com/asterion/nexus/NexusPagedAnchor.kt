package com.asterion.nexus

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.InteractionSource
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
    owner:Any,interactions:InteractionSource,keys:List<String>,scope:String,complete:Boolean,canPage:Boolean,onMore:()->Unit,
    position:()->Pair<Int,Int>?,scrolling:()->Boolean,move:suspend (Int,Int)->Unit
):Boolean {
    var saved by rememberSaveable(scope){mutableStateOf<String?>(null)}
    var offset by rememberSaveable(scope){mutableIntStateOf(0)}
    val currentPosition by rememberUpdatedState(position)
    val currentMove by rememberUpdatedState(move)
    val inGesture by rememberUpdatedState(scrolling)
    val requestMore by rememberUpdatedState(onMore)
    var ownerMoved by remember(owner,interactions,scope){mutableStateOf(false)}
    // The observer lives independently of WAIT, which can span many pages.
    // DragInteraction starts after scroll slop; taps and the restoration's
    // own programmatic scroll cannot claim the owner's viewport.
    LaunchedEffect(owner,interactions,scope){
        interactions.interactions.collect{event->
            if(event is DragInteraction.Start&&!ownerMoved){
                ownerMoved=true
                saved=null;offset=0
            }
        }
    }
    val pending=!ownerMoved&&NexusPagedAnchorPolicy.resolve(saved,keys,complete)==NexusPagedAnchorPolicy.WAIT
    LaunchedEffect(owner,keys,scope,complete,canPage,ownerMoved){
        when(val target=NexusPagedAnchorPolicy.resolve(if(ownerMoved)null else saved,keys,complete)){
            NexusPagedAnchorPolicy.WAIT->{
                if(canPage)requestMore()
                return@LaunchedEffect
            }
            NexusPagedAnchorPolicy.MISSING->{if(!ownerMoved&&complete&&saved!=null){saved=null;offset=0}}
            else->{
                if(!ownerMoved&&!inGesture()&&currentPosition()!=Pair(target,offset))currentMove(target,offset)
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
    NexusRestorePagedAnchor(state,state.interactionSource,keys,scope,complete,canPage,onMore,
        position={
            val i=state.firstVisibleItemIndex
            if(state.isScrollInProgress||state.layoutInfo.visibleItemsInfo.none{it.index==i&&it.key==keys.getOrNull(i)})null
            else Pair(i,state.firstVisibleItemScrollOffset)
        },scrolling={state.isScrollInProgress},move={i,o->state.scrollToItem(i,o)})

@Composable
internal fun NexusRestoreGridAnchor(state:LazyGridState,keys:List<String>,scope:String,
    complete:Boolean,canPage:Boolean,onMore:()->Unit):Boolean =
    NexusRestorePagedAnchor(state,state.interactionSource,keys,scope,complete,canPage,onMore,
        position={
            val i=state.firstVisibleItemIndex
            if(state.isScrollInProgress||state.layoutInfo.visibleItemsInfo.none{it.index==i&&it.key==keys.getOrNull(i)})null
            else Pair(i,state.firstVisibleItemScrollOffset)
        },scrolling={state.isScrollInProgress},move={i,o->state.scrollToItem(i,o)})

@Composable
internal fun NexusRestorePagerAnchor(state:PagerState,keys:List<String>,scope:String,
    complete:Boolean,canPage:Boolean,onMore:()->Unit):Boolean =
    NexusRestorePagedAnchor(state,state.interactionSource,keys,scope,complete,canPage,onMore,
        position={
            val i=state.settledPage
            if(state.isScrollInProgress||state.layoutInfo.visiblePagesInfo.none{it.index==i&&it.key==keys.getOrNull(i)})null
            else Pair(i,0)
        },scrolling={state.isScrollInProgress},move={i,_->state.scrollToPage(i)})
