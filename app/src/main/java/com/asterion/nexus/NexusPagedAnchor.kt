package com.asterion.nexus

import androidx.compose.foundation.interaction.DragInteraction
import androidx.compose.foundation.interaction.InteractionSource
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.grid.LazyGridState
import androidx.compose.foundation.pager.PagerState
import androidx.compose.foundation.lazy.staggeredgrid.LazyStaggeredGridState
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
    val context=androidx.compose.ui.platform.LocalContext.current.applicationContext
    // Only ordinary Gallery passes a fully scoped persistent key. Other
    // internal consumers keep their existing activity-local restoration.
    val persistentKey=remember(scope){scope.takeIf{it.startsWith("gallery-persistent:")}?.let{
        java.security.MessageDigest.getInstance("SHA-256").digest(it.toByteArray()).joinToString(""){b->"%02x".format(b.toInt()and 255)}
    }}
    val store=remember(context){context.getSharedPreferences("nexus_gallery_anchors",android.content.Context.MODE_PRIVATE)}
    val restored=remember(persistentKey){persistentKey?.let{key->runCatching{org.json.JSONArray(store.getString(key,null))}.getOrNull()}}
    var saved by rememberSaveable(scope){mutableStateOf(restored?.optString(0)?.takeIf{it.isNotBlank()})}
    var offset by rememberSaveable(scope){mutableIntStateOf(restored?.optInt(1)?.coerceAtLeast(0)?:0)}
    LaunchedEffect(persistentKey,saved,offset){
        val key=persistentKey?:return@LaunchedEffect
        // Do not store an ordinal or clear a missing anchor during an incomplete page.
        if(saved==null)store.edit().remove(key).apply()
        else store.edit().putString(key,org.json.JSONArray(listOf(saved,offset)).toString()).apply()
    }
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


@Composable
internal fun NexusRestoreStaggeredAnchor(state:LazyStaggeredGridState,keys:List<String>,scope:String,
    complete:Boolean,canPage:Boolean,onMore:()->Unit):Boolean =
    NexusRestorePagedAnchor(state,state.interactionSource,keys,scope,complete,canPage,onMore,
        position={
            val i=state.firstVisibleItemIndex
            if(state.isScrollInProgress||state.layoutInfo.visibleItemsInfo.none{it.index==i&&it.key==keys.getOrNull(i)})null
            else Pair(i,state.firstVisibleItemScrollOffset)
        },scrolling={state.isScrollInProgress},move={i,o->state.scrollToItem(i,o)})
