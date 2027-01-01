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
import kotlinx.coroutines.flow.first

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
    data class Point(val identity:String,val layout:String,val offset:Int,val offsets:Map<String,Int> = emptyMap(),val witness:String?=null)
    fun offset(previous:Point?,identity:String,layout:String):Int =
        previous?.takeIf{it.identity==identity}?.let{if(it.layout==layout)it.offset else it.offsets[layout]}?:0
    fun transfer(previous:Point?,identity:String,layout:String,offset:Int,witness:String?=null):Point{
        val same=previous?.takeIf{it.identity==identity}
        // A newly verified revision is still the same original, but its
        // new dimensions need not accommodate old per-layout pixel offsets.
        val changed=same?.witness!=null&&witness!=null&&same.witness!=witness
        val offsets=if(changed)emptyMap() else same?.let{it.offsets+(it.layout to it.offset)}.orEmpty()
        return Point(identity,layout,offset.coerceAtLeast(0),offsets+(layout to offset.coerceAtLeast(0)),witness?:same?.witness)
    }
    fun resolve(point:Point,keys:List<String>,identities:List<String>,complete:Boolean):Int{
        val exact=point.witness?.let(keys::indexOf)?:-1
        if(exact>=0&&identities.getOrNull(exact)==point.identity)return exact
        var found=-1
        for(i in identities.indices){
            if(identities[i]!=point.identity)continue
            if(found>=0)return if(complete)NexusPagedAnchorPolicy.MISSING else NexusPagedAnchorPolicy.WAIT
            found=i
        }
        return if(found>=0)found else if(complete)NexusPagedAnchorPolicy.MISSING else NexusPagedAnchorPolicy.WAIT
    }
    fun restoredOffset(point:Point,targetWitness:String,layout:String):Int =
        if(point.witness!=null&&point.witness!=targetWitness)0 else offset(point,point.identity,layout)
}
internal class NexusLinkedAnchor(private val store:android.content.SharedPreferences,private val key:String) {
    var point: NexusLinkedAnchorPolicy.Point? = runCatching{
        val value=org.json.JSONArray(store.getString(key,null))
        val savedOffsets=value.optJSONObject(3)
        val offsets=if(savedOffsets==null)emptyMap() else savedOffsets.keys().asSequence().associateWith{savedOffsets.optInt(it).coerceAtLeast(0)}
        NexusLinkedAnchorPolicy.Point(value.getString(0),value.getString(1),value.getInt(2).coerceAtLeast(0),offsets,value.optString(4,"").takeIf{it.isNotBlank()})
    }.getOrNull()
        private set
    fun remember(identity:String,layout:String,offset:Int,witness:String?=null){
        val next=NexusLinkedAnchorPolicy.transfer(point,identity,layout,offset,witness)
        if(point==next)return
        point=next
        if(explicitIdentity==identity&&witness!=null)explicitWitness=witness
        store.edit().putString(key,org.json.JSONArray(listOf(identity,layout,next.offset,org.json.JSONObject(next.offsets),next.witness.orEmpty())).toString()).apply()
    }
    private var explicitIdentity:String?=null
    private var explicitWitness:String?=null
    fun choose(identity:String,layout:String,offset:Int,witness:String){
        val validOffset=point?.takeIf{it.identity==identity}?.let{NexusLinkedAnchorPolicy.restoredOffset(it,witness,layout)}?:offset
        remember(identity,layout,validOffset,witness)
        explicitIdentity=identity
        explicitWitness=witness
    }
    fun ownerScroll(){explicitIdentity=null;explicitWitness=null}
    fun mayCapture(identity:String,witness:String)=explicitIdentity==null||
        (explicitIdentity==identity&&(explicitWitness==null||explicitWitness==witness))
    fun clear(){
        point=null;ownerScroll();store.edit().remove(key).apply()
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
    linked:NexusLinkedAnchor?=null,identities:List<String> = keys,visible:(Int)->Boolean={position()?.first==it}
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
    val requested=linked?.point
    var linkedRestored by remember(owner,scope){mutableStateOf(initialRequest==null)}
    val currentPosition by rememberUpdatedState(position)
    val currentMove by rememberUpdatedState(move)
    val targetVisible by rememberUpdatedState(visible)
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
    val resolved=if(requested!=null)NexusLinkedAnchorPolicy.resolve(requested,keys,identities,complete)
        else NexusPagedAnchorPolicy.resolve(saved,keys,complete)
    val pending=!ownerMoved&&resolved==NexusPagedAnchorPolicy.WAIT
    LaunchedEffect(owner,keys,identities,scope,complete,canPage,ownerMoved){
        val target=if(ownerMoved)NexusPagedAnchorPolicy.MISSING else resolved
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
                var targetOffset=if(requested!=null)NexusLinkedAnchorPolicy.restoredOffset(requested,keys[target],scope) else offset
                if(requested!=null){
                    // Wait for actual settling, then recheck the measured
                    // identity. Programmatic restoration must not start a
                    // decoder on an unrelated first page.
                    snapshotFlow{inGesture()}.first{!it}
                    if(!ownerMoved&&currentPosition()!=Pair(target,targetOffset))currentMove(target,targetOffset)
                    withFrameNanos{}
                    if(!targetVisible(target)){
                        // A retained scroll offset may no longer fit after a
                        // viewport change. Recover the exact item at its edge.
                        targetOffset=0
                        currentMove(target,targetOffset)
                    }
                    snapshotFlow{targetVisible(target)&&!inGesture()}.first{it}
                    saved=keys[target];offset=targetOffset
                    linked?.remember(requested.identity,scope,targetOffset,keys[target])
                }else if(!ownerMoved&&!inGesture()&&currentPosition()!=Pair(target,targetOffset))currentMove(target,targetOffset)
                linkedRestored=true
            }
        }
        snapshotFlow{currentPosition()}.collect{current->
            if(current!=null)keys.getOrNull(current.first)?.let{
                // Grid rows may share a leading ordinal. Do not replace an
                // explicitly restored second-column identity until the user scrolls.
                if((requested==null||ownerMoved||target<0||current.first==target)&&
                    (identities.getOrNull(current.first)?.let{identity->linked?.mayCapture(identity,keys[current.first])}!=false)){
                    saved=it
                    offset=current.second
                    identities.getOrNull(current.first)?.let{identity->linked?.remember(identity,scope,current.second,keys[current.first])}
                }
            }
        }
    }
    return pending||(!ownerMoved&&(!linkedRestored||(requested!=null&&resolved>=0&&!targetVisible(resolved))))
}

@Composable
internal fun NexusRestoreListAnchor(state:LazyListState,keys:List<String>,scope:String,
    complete:Boolean,canPage:Boolean,onMore:()->Unit,linked:NexusLinkedAnchor?,identities:List<String>):Boolean =
    NexusRestorePagedAnchor(state,state.interactionSource,keys,scope,complete,canPage,onMore,
        position={
            val i=state.firstVisibleItemIndex
            if(state.isScrollInProgress||state.layoutInfo.visibleItemsInfo.none{it.index==i&&it.key==keys.getOrNull(i)})null
            else Pair(i,state.firstVisibleItemScrollOffset)
        },scrolling={state.isScrollInProgress},move={i,o->state.scrollToItem(i,o)},linked=linked,identities=identities,
        visible={i->state.layoutInfo.visibleItemsInfo.any{it.index==i&&it.key==keys.getOrNull(i)}})

@Composable
internal fun NexusRestoreGridAnchor(state:LazyGridState,keys:List<String>,scope:String,
    complete:Boolean,canPage:Boolean,onMore:()->Unit,linked:NexusLinkedAnchor?,identities:List<String>):Boolean =
    NexusRestorePagedAnchor(state,state.interactionSource,keys,scope,complete,canPage,onMore,
        position={
            val i=state.firstVisibleItemIndex
            if(state.isScrollInProgress||state.layoutInfo.visibleItemsInfo.none{it.index==i&&it.key==keys.getOrNull(i)})null
            else Pair(i,state.firstVisibleItemScrollOffset)
        },scrolling={state.isScrollInProgress},move={i,o->state.scrollToItem(i,o)},linked=linked,identities=identities,
        visible={i->state.layoutInfo.visibleItemsInfo.any{it.index==i&&it.key==keys.getOrNull(i)}})

@Composable
internal fun NexusRestorePagerAnchor(state:PagerState,keys:List<String>,scope:String,
    complete:Boolean,canPage:Boolean,onMore:()->Unit,linked:NexusLinkedAnchor?,identities:List<String>):Boolean =
    NexusRestorePagedAnchor(state,state.interactionSource,keys,scope,complete,canPage,onMore,
        position={
            val i=state.settledPage
            if(state.isScrollInProgress||state.layoutInfo.visiblePagesInfo.none{it.index==i&&it.key==keys.getOrNull(i)})null
            else Pair(i,0)
        },scrolling={state.isScrollInProgress},move={i,_->state.scrollToPage(i)},linked=linked,identities=identities,
        visible={i->state.settledPage==i&&state.layoutInfo.visiblePagesInfo.any{it.index==i&&it.key==keys.getOrNull(i)}})


@Composable
internal fun NexusRestoreStaggeredAnchor(state:LazyStaggeredGridState,keys:List<String>,scope:String,
    complete:Boolean,canPage:Boolean,onMore:()->Unit,linked:NexusLinkedAnchor?,identities:List<String>):Boolean =
    NexusRestorePagedAnchor(state,state.interactionSource,keys,scope,complete,canPage,onMore,
        position={
            val i=state.firstVisibleItemIndex
            if(state.isScrollInProgress||state.layoutInfo.visibleItemsInfo.none{it.index==i&&it.key==keys.getOrNull(i)})null
            else Pair(i,state.firstVisibleItemScrollOffset)
        },scrolling={state.isScrollInProgress},move={i,o->state.scrollToItem(i,o)},linked=linked,identities=identities,
        visible={i->state.layoutInfo.visibleItemsInfo.any{it.index==i&&it.key==keys.getOrNull(i)}})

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
