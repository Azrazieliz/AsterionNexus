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

/**
 * A directory has one selected original across presentation modes. Keep a
 * mode's pixel offset only for that same identity; an ordinal or an offset
 * from a different layout cannot locate a file. The stable provider identity
 * is separate from the revision witness used by Compose's measured items.
 */
internal object NexusLinkedAnchorPolicy {
    fun identity(scope:String,objectId:String,version:String):String=
        objectId.toLongOrNull()?.takeIf{it>0L}?.let{"$scope:object:$it"}?:version
    data class Point(val identity:String,val layout:String,val offset:Int,val offsets:Map<String,Int> = emptyMap())
    fun offset(previous:Point?,identity:String,layout:String):Int =
        previous?.takeIf{it.identity==identity}?.let{if(it.layout==layout)it.offset else it.offsets[layout]}?:0
    fun transfer(previous:Point?,identity:String,layout:String,offset:Int):Point{
        val offsets=previous?.takeIf{it.identity==identity}?.let{it.offsets+(it.layout to it.offset)}.orEmpty()
        return Point(identity,layout,offset.coerceAtLeast(0),offsets+(layout to offset.coerceAtLeast(0)))
    }
}
internal class NexusLinkedAnchor(private val store:android.content.SharedPreferences,private val key:String) {
    var point: NexusLinkedAnchorPolicy.Point? = runCatching{
        val value=org.json.JSONArray(store.getString(key,null))
        val savedOffsets=value.optJSONObject(3)
        val offsets=if(savedOffsets==null)emptyMap() else savedOffsets.keys().asSequence().associateWith{savedOffsets.optInt(it).coerceAtLeast(0)}
        NexusLinkedAnchorPolicy.Point(value.getString(0),value.getString(1),value.getInt(2).coerceAtLeast(0),offsets)
    }.getOrNull()
        private set
    fun remember(identity:String,layout:String,offset:Int){
        val next=NexusLinkedAnchorPolicy.transfer(point,identity,layout,offset)
        if(point==next)return
        point=next
        store.edit().putString(key,org.json.JSONArray(listOf(identity,layout,next.offset,org.json.JSONObject(next.offsets))).toString()).apply()
    }
    private var explicitIdentity:String?=null
    fun choose(identity:String,layout:String,offset:Int){
        remember(identity,layout,offset)
        explicitIdentity=identity
    }
    fun ownerScroll(){explicitIdentity=null}
    fun mayCapture(identity:String)=explicitIdentity==null||explicitIdentity==identity
    fun clear(){
        point=null;explicitIdentity=null;store.edit().remove(key).apply()
    }
}
@Composable
internal fun rememberNexusLinkedAnchor(scope:String):NexusLinkedAnchor{
    val c=androidx.compose.ui.platform.LocalContext.current.applicationContext
    return remember(c,scope){
        val key=java.security.MessageDigest.getInstance("SHA-256").digest(scope.toByteArray()).joinToString(""){b->"%02x".format(b.toInt()and 255)}
        NexusLinkedAnchor(c.getSharedPreferences("nexus_gallery_linked_anchors",android.content.Context.MODE_PRIVATE),key)
    }
}

@Composable
private fun NexusRestorePagedAnchor(
    owner:Any,interactions:InteractionSource,keys:List<String>,scope:String,complete:Boolean,canPage:Boolean,onMore:()->Unit,
    position:()->Pair<Int,Int>?,scrolling:()->Boolean,move:suspend (Int,Int)->Unit,
    linked:NexusLinkedAnchor?=null,identities:List<String> = keys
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
    val initialRequest=remember(owner,scope,linked){linked?.point}
    val requested=linked?.point?:initialRequest
    var linkedRestored by remember(owner,scope){mutableStateOf(initialRequest==null)}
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
            if(event is DragInteraction.Start){
                linked?.ownerScroll()
                if(!ownerMoved){
                    ownerMoved=true
                    saved=null;offset=0
                }
            }
        }
    }
    val restoreKeys=if(requested!=null)identities else keys
    val restoreIdentity=requested?.identity?:saved
    val pending=!ownerMoved&&NexusPagedAnchorPolicy.resolve(restoreIdentity,restoreKeys,complete)==NexusPagedAnchorPolicy.WAIT
    LaunchedEffect(owner,keys,identities,scope,complete,canPage,ownerMoved){
        val target=NexusPagedAnchorPolicy.resolve(if(ownerMoved)null else restoreIdentity,restoreKeys,complete)
        when(target){
            NexusPagedAnchorPolicy.WAIT->{
                if(canPage)requestMore()
                return@LaunchedEffect
            }
            NexusPagedAnchorPolicy.MISSING->{if(!ownerMoved&&complete){
                saved=null;offset=0
                if(requested!=null&&linked?.point==requested)linked?.clear()
                linkedRestored=true
            }}
            else->{
                val targetOffset=if(requested!=null)NexusLinkedAnchorPolicy.offset(requested,requested.identity,scope) else offset
                if(!ownerMoved&&!inGesture()&&currentPosition()!=Pair(target,targetOffset))currentMove(target,targetOffset)
                if(requested!=null){
                    saved=keys[target];offset=targetOffset
                    linked?.remember(requested.identity,scope,targetOffset)
                }
                linkedRestored=true
            }
        }
        snapshotFlow{currentPosition()}.collect{current->
            if(current!=null)keys.getOrNull(current.first)?.let{
                // Grid rows may share a leading ordinal. Do not replace an
                // explicitly restored second-column identity until the user scrolls.
                if((requested==null||ownerMoved||target<0||current.first==target)&&
                    (identities.getOrNull(current.first)?.let{linked?.mayCapture(it)}!=false)){
                    saved=it
                    offset=current.second
                    identities.getOrNull(current.first)?.let{identity->linked?.remember(identity,scope,current.second)}
                }
            }
        }
    }
    return pending||(!ownerMoved&&!linkedRestored)
}

@Composable
internal fun NexusRestoreListAnchor(state:LazyListState,keys:List<String>,scope:String,
    complete:Boolean,canPage:Boolean,onMore:()->Unit,linked:NexusLinkedAnchor?,identities:List<String>):Boolean =
    NexusRestorePagedAnchor(state,state.interactionSource,keys,scope,complete,canPage,onMore,
        position={
            val i=state.firstVisibleItemIndex
            if(state.isScrollInProgress||state.layoutInfo.visibleItemsInfo.none{it.index==i&&it.key==keys.getOrNull(i)})null
            else Pair(i,state.firstVisibleItemScrollOffset)
        },scrolling={state.isScrollInProgress},move={i,o->state.scrollToItem(i,o)},linked=linked,identities=identities)

@Composable
internal fun NexusRestoreGridAnchor(state:LazyGridState,keys:List<String>,scope:String,
    complete:Boolean,canPage:Boolean,onMore:()->Unit,linked:NexusLinkedAnchor?,identities:List<String>):Boolean =
    NexusRestorePagedAnchor(state,state.interactionSource,keys,scope,complete,canPage,onMore,
        position={
            val i=state.firstVisibleItemIndex
            if(state.isScrollInProgress||state.layoutInfo.visibleItemsInfo.none{it.index==i&&it.key==keys.getOrNull(i)})null
            else Pair(i,state.firstVisibleItemScrollOffset)
        },scrolling={state.isScrollInProgress},move={i,o->state.scrollToItem(i,o)},linked=linked,identities=identities)

@Composable
internal fun NexusRestorePagerAnchor(state:PagerState,keys:List<String>,scope:String,
    complete:Boolean,canPage:Boolean,onMore:()->Unit,linked:NexusLinkedAnchor?,identities:List<String>):Boolean =
    NexusRestorePagedAnchor(state,state.interactionSource,keys,scope,complete,canPage,onMore,
        position={
            val i=state.settledPage
            if(state.isScrollInProgress||state.layoutInfo.visiblePagesInfo.none{it.index==i&&it.key==keys.getOrNull(i)})null
            else Pair(i,0)
        },scrolling={state.isScrollInProgress},move={i,_->state.scrollToPage(i)},linked=linked,identities=identities)


@Composable
internal fun NexusRestoreStaggeredAnchor(state:LazyStaggeredGridState,keys:List<String>,scope:String,
    complete:Boolean,canPage:Boolean,onMore:()->Unit,linked:NexusLinkedAnchor?,identities:List<String>):Boolean =
    NexusRestorePagedAnchor(state,state.interactionSource,keys,scope,complete,canPage,onMore,
        position={
            val i=state.firstVisibleItemIndex
            if(state.isScrollInProgress||state.layoutInfo.visibleItemsInfo.none{it.index==i&&it.key==keys.getOrNull(i)})null
            else Pair(i,state.firstVisibleItemScrollOffset)
        },scrolling={state.isScrollInProgress},move={i,o->state.scrollToItem(i,o)},linked=linked,identities=identities)

@Composable
internal fun NexusRestoreListAnchor(state:LazyListState,keys:List<String>,scope:String,
    complete:Boolean,canPage:Boolean,onMore:()->Unit):Boolean =
    NexusRestoreListAnchor(state,keys,scope,complete,canPage,onMore,null,keys)

@Composable
internal fun NexusRestoreGridAnchor(state:LazyGridState,keys:List<String>,scope:String,
    complete:Boolean,canPage:Boolean,onMore:()->Unit):Boolean =
    NexusRestoreGridAnchor(state,keys,scope,complete,canPage,onMore,null,keys)

@Composable
internal fun NexusRestorePagerAnchor(state:PagerState,keys:List<String>,scope:String,
    complete:Boolean,canPage:Boolean,onMore:()->Unit):Boolean =
    NexusRestorePagerAnchor(state,keys,scope,complete,canPage,onMore,null,keys)

@Composable
internal fun NexusRestoreStaggeredAnchor(state:LazyStaggeredGridState,keys:List<String>,scope:String,
    complete:Boolean,canPage:Boolean,onMore:()->Unit):Boolean =
    NexusRestoreStaggeredAnchor(state,keys,scope,complete,canPage,onMore,null,keys)
