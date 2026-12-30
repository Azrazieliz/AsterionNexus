package com.asterion.nexus

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Animatable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.compose.ui.viewinterop.AndroidView
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.background
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.border
import androidx.compose.ui.semantics.selected
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.calculatePan
import androidx.compose.foundation.gestures.calculateCentroid
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListItemInfo
import androidx.compose.foundation.lazy.LazyListLayoutInfo
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Surface
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.foundation.Canvas
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import kotlinx.coroutines.delay
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import kotlin.math.roundToInt
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.composed
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.PointerEventType
import androidx.compose.ui.input.pointer.util.VelocityTracker
import androidx.compose.ui.input.nestedscroll.NestedScrollDispatcher
import androidx.compose.ui.input.nestedscroll.NestedScrollConnection
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.input.nestedscroll.nestedScroll
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.LocalPinnableContainer
import androidx.compose.ui.unit.Velocity
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlocal.office.core.FgRounderOriginalPreviews
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Job
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.runInterruptible
import java.io.IOException
import kotlin.math.sqrt
import kotlin.math.abs

import android.app.Activity
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.DialogWindowProvider
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.BorderStroke
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.Saver

import kotlin.math.min
import kotlin.math.max

internal enum class NexusViewerPane { Details, Rating, Actions }

internal data class NexusGalleryItem(val key:String,val uri:Uri,val mime:String,val title:String,
    val geometryKey:String?=null,val deviceImage:NexusObservedDeviceImage?=null,
    val deviceDocument:NexusDeviceOrganization.RetainedDocument?=null,val refreshDeviceFolder:(()->Unit)?=null,
    val cloudChanged:()->Unit={})

/** A large SAF document ID is not a suitable saved-state field. The full
 * address stays in the admitting directory; never open by the witness. */
internal fun galleryWitness(value:String):String=
    if(value.length<=512)value else "gallery-revision:"+NexusOriginalStore.sourceKey(value)

private data class NexusGalleryFocusLink(val witness:String,
    val read:()->NexusGalleryFocus.Anchor?,val write:(NexusGalleryFocus.Anchor?)->Unit)

private data class NexusContinuousImagePan(
    val horizontal: Boolean,
    val scope: CoroutineScope,
    val allowed: () -> Boolean,
    val transferred: (Any, Boolean) -> Unit,
)

// A transformed crop can re-clamp while the viewport changes. Do not
// turn that correction into extra or opposite-direction list movement.
private fun galleryScrollRemainder(requested:Float,used:Float):Float=
    (requested-used).coerceIn(min(0f,requested),max(0f,requested))

private val galleryImageNestedScroll = object : NestedScrollConnection {}

private val galleryFocusSaver=Saver<NexusGalleryFocus.Anchor?,Bundle>(
    save={anchor->anchor?.let{value->Bundle().apply{
        putString("w",value.witness());putFloat("zoom",value.zoom())
        putFloat("x",value.x());putFloat("y",value.y())
    }}},
    restore={state->NexusGalleryFocus.Anchor(state.getString("w").orEmpty(),
        state.getFloat("zoom"),state.getFloat("x"),state.getFloat("y")).takeIf{it.valid()}}
)

private fun LazyListLayoutInfo.priority(entry:LazyListItemInfo,tapped:String?)=
    NexusReaderPagePolicy.galleryPriority(entry.key==tapped,entry.offset,entry.size,
        viewportStartOffset,viewportEndOffset)

/** One original viewer for the Gallery collection and individually opened files.
 * Only the selected image is decoded; neighbouring pages retain their identities
 * and use metadata-only pagination in the caller's original collection.
 */
@Composable
internal fun NexusGalleryDialog(
    items:List<NexusGalleryItem>, initialKey:String, hasMore:Boolean, loading:Boolean,
    failed:Boolean, onMore:()->Unit, onRetry:()->Unit, onClose:()->Unit,
    pageProgress:Any?=null,indexOffset:Int=0,onCurrent:(String)->Unit={},
    checkReceipt:(@Composable (NexusGalleryItem,(Uri)->Unit)->Unit)?=null,
    preview:@Composable (NexusGalleryItem)->Bitmap?={null}
){
    val usageSession=rememberSaveable(initialKey){NexusUsageEvidence.session()}
    var selectedKey by rememberSaveable(initialKey){mutableStateOf(initialKey)}
    var chrome by rememberSaveable { mutableStateOf(false) }
    var mode by rememberSaveable { mutableStateOf("Continuous") }
    // Keep visual state above asynchronous re-pagination and both lazy layouts.
    var retainedFocus by rememberSaveable(initialKey,stateSaver=galleryFocusSaver){
        mutableStateOf<NexusGalleryFocus.Anchor?>(null)
    }
    var zoomed by remember { mutableStateOf<String?>(null) }
    var showLayouts by remember { mutableStateOf(false) }
    var scrolling by remember { mutableStateOf(false) }
    var metadataKey by rememberSaveable { mutableStateOf<String?>(null) }
    var metadataUri by rememberSaveable { mutableStateOf<String?>(null) }
    var pane by rememberSaveable{mutableStateOf(NexusViewerPane.Details)}
    val at=items.indexOfFirst{it.key==selectedKey}
    LaunchedEffect(selectedKey,scrolling,metadataKey){if(!scrolling&&metadataKey==null)onCurrent(selectedKey)}
    if(at<0){
        // Rotation can restore a swiped-to image many pages beyond the
        // opening tile. Reload metadata until its exact key is found. Don't
        // silently close at the first page or substitute a nearby image.
        LaunchedEffect(selectedKey,loading,failed,hasMore,items.size,pageProgress){
            if(!loading&&!failed&&hasMore)onMore()
        }
        androidx.compose.material3.AlertDialog(onDismissRequest=onClose,
            title={Text(if(failed)"Gallery interrupted" else if(loading||hasMore)"Finding saved image" else "Image unavailable")},
            text={
                Text(when{
                    failed->"The gallery could not be read. Retry to return to your original."
                    loading||hasMore->"Checking saved locations without opening a different image."
                    else->"The selected original was removed, changed, or is no longer available."
                })
            },confirmButton={
                when{
                    loading->CircularProgressIndicator(Modifier.size(22.dp),strokeWidth=2.dp)
                    failed->TextButton(onClick=onRetry){Text("Retry")}
                    hasMore->TextButton(onClick=onMore){Text("Continue")}
                    else->TextButton(onClick=onClose){Text("Back to gallery")}
                }
            },dismissButton={if(loading||failed||hasMore)TextButton(onClick=onClose){Text("Cancel")}})
        return
    }
    // A donor slot contains no authority. Only the settled selection can
    // supply a checked URI, and it is never saved or shared across swipes.
    val target=items[at]
    val checked=remember(target.key,target.uri){mutableStateOf<Uri?>(null)}
    val current=if(checkReceipt==null)target else checked.value?.let{target.copy(uri=it)}
    // A folder row may know the object and clock but not its checksum.
    // Review actions must use the exact qualification learned by the active
    // decoder, not reopen the listing's weaker address.
    val cloudOriginal=remember(target.key,target.uri){mutableStateOf<Uri?>(null)}
    val latestTarget by rememberUpdatedState(current)
    val latestCloudOriginal by rememberUpdatedState(cloudOriginal)
    fun sameSlot(left:NexusGalleryItem?,right:NexusGalleryItem)=left!=null&&left.key==right.key&&left.uri==right.uri
    fun cloudOriginalFor(slot:NexusGalleryItem):Uri?=
        cloudOriginal.value.takeIf{selectedKey==slot.key&&sameSlot(current,slot)}
    fun cloudHandoff(slot:NexusGalleryItem):((Uri)->Unit)?{
        if(slot.uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY)return null
        return publish@{exact->
            if(latestCloudOriginal!==cloudOriginal||selectedKey!=slot.key||!sameSlot(latestTarget,slot))
                return@publish
            if(cloudOriginal.value==null)cloudOriginal.value=exact
        }
    }
    fun admitted(slot:NexusGalleryItem)=if(checkReceipt==null)slot else current?.takeIf{it.key==slot.key}
    fun witness(item:NexusGalleryItem)=if(checkReceipt==null)galleryWitness(item.uri.toString())
        else NexusOriginalStore.sourceKey(item.uri.toString())
    val focusKey=remember(current?.key,current?.uri,current?.geometryKey){
        current?.let{row->NexusOriginalStore.sourceKey(
            org.json.JSONArray().put(row.key).put(row.uri.toString()).put(row.geometryKey).toString())}
    }
    val latestFocusKey by rememberUpdatedState(focusKey)
    LaunchedEffect(focusKey){
        if(focusKey!=null&&latestFocusKey==focusKey&&retainedFocus?.witness()!=focusKey)retainedFocus=null
    }
    val retainedLink=remember(focusKey,current){
        val slot=current
        if(focusKey==null||slot==null)null else NexusGalleryFocusLink(focusKey,
            read={retainedFocus?.takeIf{it.witness()==focusKey&&selectedKey==slot.key&&sameSlot(latestTarget,slot)}},
            write={anchor->if(selectedKey==slot.key&&latestFocusKey==focusKey&&sameSlot(latestTarget,slot))retainedFocus=anchor})
    }
    fun focusLink(slot:NexusGalleryItem)=retainedLink.takeIf{sameSlot(current,slot)}
    fun inspect(item:NexusGalleryItem,section:NexusViewerPane){
        if(scrolling||selectedKey!=item.key||current==null||current.key!=item.key||current.uri!=item.uri)return
        selectedKey=item.key;metadataKey=item.key;metadataUri=witness(item)
        pane=section;chrome=false;showLayouts=false
    }
    val horizontalContinuous=LocalConfiguration.current.orientation==android.content.res.Configuration.ORIENTATION_LANDSCAPE
    val navigationScope=rememberCoroutineScope()
    val activity=LocalContext.current.let{context->
        var owner=context
        while(owner is android.content.ContextWrapper&&owner !is Activity)owner=owner.baseContext
        owner as? Activity
    }
    fun observe(item:NexusGalleryItem,action:String){
        val owner=activity?:return
        // The active exact pin, not the offscreen donor/listing page.
        val uri=cloudOriginalFor(item)?:item.uri
        NexusUsageEvidence.observe(owner.applicationContext,uri,null,"image",action,usageSession,-1L,-1L,false)
    }
    var initialChoiceRecorded by rememberSaveable(initialKey){mutableStateOf(false)}
    LaunchedEffect(current?.key,current?.uri,cloudOriginal.value,scrolling,metadataKey){
        val slot=current?:return@LaunchedEffect
        if(!initialChoiceRecorded&&slot.key==initialKey&&!scrolling&&metadataKey==null&&
            (slot.uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY||cloudOriginal.value!=null)){
            observe(slot,"choose");initialChoiceRecorded=true
        }
    }
    // A settled card reached by swiping is an explicitly viewed original,
    // not an offscreen tile. Inspect it once per visit and leave the exact
    // image sequence composed under the native character viewer.
    var cardChecked by remember(current?.key,current?.uri){mutableStateOf(false)}
    val cardLifetime=remember{java.util.concurrent.atomic.AtomicBoolean(true)}
    DisposableEffect(cardLifetime){onDispose{cardLifetime.set(false)}}
    LaunchedEffect(current?.key,current?.uri,scrolling,metadataKey){
        val slot=current?:return@LaunchedEffect
        val owner=activity?:return@LaunchedEffect
        if(scrolling||metadataKey!=null||cardChecked||slot.key==initialKey||
            !NexusCardMarker.possible(slot.mime,slot.title))return@LaunchedEffect
        kotlinx.coroutines.delay(300L) // Skip fast scroll-through, never inspect an offscreen item.
        fun currentCard()=cardLifetime.get()&&!scrolling&&metadataKey==null&&selectedKey==slot.key&&sameSlot(latestTarget,slot)
        if(currentCard()){
            cardChecked=true
            NexusCardOpen.openIfCard(owner,slot.uri,slot.title,Runnable{},::currentCard)
        }
    }
    val latestItems by rememberUpdatedState(items)
    val inspected=metadataKey?.let{wanted->items.firstOrNull{it.key==wanted}}?.let(::admitted)?.takeIf{witness(it)==metadataUri}
    LaunchedEffect(metadataKey,metadataUri,inspected,current,target.key){
        if(metadataKey!=null&&inspected==null&&(current!=null||metadataKey!=target.key)){
            metadataKey=null;metadataUri=null
        }
    }
    LaunchedEffect(at,items.size,hasMore,loading,failed,pageProgress){
        if(!loading&&!failed&&hasMore&&at>=items.lastIndex-3)onMore()
    }
    Dialog(onDismissRequest={if(metadataKey!=null)metadataKey=null else onClose()},properties=DialogProperties(usePlatformDefaultWidth=false,decorFitsSystemWindows=false)){
        val view=LocalView.current
        val viewerWindow=(view.parent as? DialogWindowProvider)?.window
        DisposableEffect(viewerWindow){
            viewerWindow?.let(::configureNexusViewerWindow)
            onDispose{}
        }
        // A viewport callback or refresh cannot redirect an open action pane
        // to a different file. Require both the inspected key and scoped URI.
        val metadataItem=inspected
        val horizontal=mode=="Pages"||horizontalContinuous
        BoxWithConstraints(Modifier.fillMaxSize().background(Color.Black).safeDrawingPadding()){
            // Never mount a list of zero-sized items during window changes:
            // otherwise the lazy layout can request every thumbnail at once.
            if(!constraints.hasBoundedWidth||!constraints.hasBoundedHeight||
                constraints.maxWidth<=0||constraints.maxHeight<=0)return@BoxWithConstraints
            val cross=if(horizontal)constraints.maxHeight else constraints.maxWidth
            val wide=maxWidth>=600.dp&&maxWidth>maxHeight
            val panelWidth=(maxWidth*.48f).coerceAtLeast(184.dp).coerceAtMost(maxWidth)
            val panelHeight=(maxHeight*(if(wide)0.48f else 0.45f)).coerceAtLeast(136.dp).coerceAtMost(maxHeight)
            val feedbackVisible=metadataItem==null&&!(chrome&&(loading||failed)&&at>=items.lastIndex-1)
            fun Modifier.activeTarget(item:NexusGalleryItem):Modifier=
                if(metadataItem!=null&&metadataItem.key==item.key&&metadataItem.uri==item.uri)
                    border(3.dp,NexusVisual.silver).semantics{
                        selected=true
                        stateDescription="Showing details for "+item.title
                    }
                else if(mode=="Continuous"&&chrome&&!scrolling&&current!=null&&current.key==item.key&&current.uri==item.uri)
                    border(1.dp,NexusVisual.silver).semantics{selected=true}
                else this
            // Navigation and metadata are temporary overlays; neither
            // changes the actual image viewport, page or zoom transform.
            Box(Modifier.fillMaxSize().background(Color.Black)
                .nexusMetadataGesture(horizontal,NexusReaderPagePolicy.galleryPagingAllowed(zoomed!=null,metadataKey!=null)&&!scrolling&&current!=null){
                    current?.let{inspect(it,NexusViewerPane.Details)}
                }){
            if(mode=="Pages"){
                val pager=rememberPagerState(initialPage=at.coerceIn(items.indices),pageCount={items.size})
                // A saved numerical page can now belong to another original.
                // Anchor by the selected revision before attaching any decoder.
                var located by remember(pager,indexOffset){mutableStateOf(false)}
                LaunchedEffect(pager,indexOffset){
                    pager.scrollToPage(at.coerceIn(items.indices))
                    located=true
                }
                LaunchedEffect(pager,metadataKey,located){
                    if(!located||metadataKey!=null)return@LaunchedEffect
                    snapshotFlow{
                        pager.layoutInfo.visiblePagesInfo.firstOrNull{it.index==pager.settledPage}?.key as? String
                    }.collect{key->if(key!=null&&latestItems.any{it.key==key})selectedKey=key}
                }
                LaunchedEffect(pager.isScrollInProgress){
                    scrolling=pager.isScrollInProgress
                    if(scrolling){chrome=false;showLayouts=false}
                }
                HorizontalPager(state=pager,modifier=Modifier.fillMaxSize(),
                    userScrollEnabled=NexusReaderPagePolicy.galleryPagingAllowed(zoomed!=null,metadataKey!=null),key={items[it].key}){index->
                    val original=admitted(items[index])
                    val item=original?:items[index]
                    val thumbnail=if(located)preview(item)else null
                    if(located&&index==pager.settledPage&&original!=null)key(item.key){
                        // Preserve the first pin on a remount (e.g. a viewing
                        // mode change), without reopening the current decode
                        // merely because it just published its own pin.
                        val source=remember(item.key,item.uri){cloudOriginalFor(item)?:item.uri}
                        NexusFocusedImageSurface(item.copy(uri=source),Modifier.fillMaxSize().activeTarget(item),preview=thumbnail,
                            feedbackVisible=feedbackVisible,onCloudOriginal=cloudHandoff(item),retainedFocus=focusLink(item),
                            onTap={if(metadataKey!=null)metadataKey=null else {observe(item,"view-interaction");chrome=!chrome}},
                            onPageTap={fraction->
                                if(metadataKey!=null)metadataKey=null
                                else{
                                    val delta=NexusReaderPagePolicy.tapDelta(fraction,1f)
                                    observe(item,if(delta==0)"view-interaction" else "advance")
                                    if(delta==0)chrome=!chrome else {
                                        chrome=false
                                        navigationScope.launch{
                                            val count=latestItems.size
                                            if(count>0)pager.scrollToPage((pager.currentPage+delta).coerceIn(0,count-1))
                                        }
                                    }
                                }
                            },
                            onZoom={value->if(value)zoomed=item.key else if(zoomed==item.key)zoomed=null},
                            onLongPress=if(activity==null)null else ({inspect(item,NexusViewerPane.Rating)}))
                    }else if(thumbnail!=null){
                        Image(thumbnail.asImageBitmap(),item.title,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                    }else if(original==null&&item.key==target.key){
                        Box(Modifier.fillMaxSize().background(NexusVisual.imageBackdrop))
                    }else{
                        NexusPendingImage(item,Modifier.fillMaxSize())
                    }
                }
            }else{
                // Never reuse a raw pixel offset from the old orientation. The
                // exact selected original remains the anchor across axis changes.
                val list=remember(horizontal){androidx.compose.foundation.lazy.LazyListState(at.coerceIn(items.indices),0)}
                val rtl=LocalLayoutDirection.current==LayoutDirection.Rtl
                var tapped by remember(list){mutableStateOf<String?>(target.key)}
                var transferred by remember(list){mutableStateOf<Any?>(null)}
                val releaseTap=remember(list){object:NestedScrollConnection{
                    override fun onPostScroll(consumed:Offset,available:Offset,source:NestedScrollSource):Offset{
                        if((if(horizontal)consumed.x else consumed.y)!=0f)tapped=null
                        return Offset.Zero
                    }
                }}
                // The first visible item may be a tiny remnant of the
                // previous image. Track the item occupying the largest
                // part of the viewport, including the metadata/rating target.
                LaunchedEffect(list,metadataKey,zoomed,transferred){
                    // During a rotation keep the explicitly highlighted image;
                    // a taller neighbour is not a new selection. Closing the
                    // sheet resumes live viewport tracking.
                    if(metadataKey!=null||zoomed!=null||transferred!=null)return@LaunchedEffect
                    snapshotFlow{
                        val info=list.layoutInfo
                        info.visibleItemsInfo.maxByOrNull{info.priority(it,tapped)}
                            ?.takeIf{info.priority(it,tapped)>0}?.key as? String
                    }.collect{key->if(key!=null&&latestItems.any{it.key==key})selectedKey=key}
                }
                LaunchedEffect(list.isScrollInProgress,transferred){
                    scrolling=list.isScrollInProgress||transferred!=null
                    if(scrolling){chrome=false;showLayouts=false}
                }
                // During a continuous fling do not repeatedly open complete
                // originals for every image that briefly crosses the viewport.
                // Keep the existing selected source until the next item settles.
                var loadedKey by remember(mode){mutableStateOf(items.getOrNull(at)?.key)}
                LaunchedEffect(at,list.isScrollInProgress,mode,items.getOrNull(at)?.key){
                    if(list.isScrollInProgress)return@LaunchedEffect
                    delay(150L)
                    loadedKey=items.getOrNull(at)?.key
                }
                val itemContent:@Composable (Int)->Unit={index->
                    val slot=items[index]
                    val original=admitted(slot)
                    val item=original?:slot
                    // A preview tap selects that exact visible slot, not
                    // the largest image. Donor slots still need a separately
                    // checked URI before any original, actions or rating.
                    val select:()->Unit=select@{
                        if(metadataKey!=null){metadataKey=null;return@select}
                        if(list.isScrollInProgress||zoomed!=null&&zoomed!=slot.key)return@select
                        val info=list.layoutInfo
                        val row=info.visibleItemsInfo.firstOrNull{it.key==slot.key&&info.priority(it,null)>0}
                            ?:return@select
                        val live=latestItems.getOrNull(row.index)?:return@select
                        if(live.key!=slot.key||live.uri!=slot.uri)return@select
                        if(original!=null)observe(item,if(selectedKey!=slot.key)"choose" else "view-interaction")
                        chrome=selectedKey!=slot.key||!chrome
                        showLayouts=false
                        tapped=slot.key
                        selectedKey=slot.key
                        loadedKey=slot.key
                    }
                    val thumbnail=preview(item)
                    // A late thumbnail cannot resize a page under the
                    // owner's finger. Use its already-known revision geometry
                    // or the first available thumbnail for this composition.
                    val measured=thumbnail?.let{it.width.toFloat()/it.height.coerceAtLeast(1)}
                    val ratio=remember(item.key,item.geometryKey,horizontal){
                        val fallback=measured?:.82f
                        item.geometryKey?.let{NexusGalleryRows.known(it,fallback)}?:fallback
                    }
                    val frame=remember(cross,ratio,horizontal){NexusGalleryRows.viewerFrame(cross,ratio,horizontal)}
                    val dimensions=Modifier.nexusStripFrame(frame).activeTarget(item)
                    if(original!=null&&(loadedKey==item.key||zoomed==item.key)){
                        // A detail crop belongs to the selected revision, not
                        // whatever now occupies an old numerical list slot.
                        val visible by remember(list,item.key,horizontal,rtl){derivedStateOf{
                            if(list.isScrollInProgress)return@derivedStateOf NexusImageRegion.hidden
                            val info=list.layoutInfo
                            val entry=info.visibleItemsInfo.firstOrNull{it.key==item.key}
                                ?:return@derivedStateOf NexusImageRegion.hidden
                            NexusImageRegion.slice(horizontal,rtl,entry.offset,entry.size,
                                info.viewportStartOffset,info.viewportEndOffset)
                        }}
                        val source=remember(item.key,item.uri){cloudOriginalFor(item)?:item.uri}
                        NexusFocusedImageSurface(item.copy(uri=source),dimensions,preview=thumbnail,feedbackVisible=feedbackVisible,
                            onCloudOriginal=cloudHandoff(item),retainedFocus=focusLink(item),
                            visibleSlice=if(item.key==target.key)visible else NexusImageRegion.hidden,
                            onTap=select,
                            continuousPan=NexusContinuousImagePan(horizontal,navigationScope,
                                allowed={metadataKey==null},transferred={contact,active->
                                    if(active){
                                        transferred=contact
                                        tapped=null;scrolling=true;chrome=false;showLayouts=false
                                    }else if(transferred===contact){
                                        transferred=null
                                        // Target only after release/fling; switching a checked
                                        // donor slot mid-contact would dispose its input node.
                                        if(metadataKey==null){
                                            val layout=list.layoutInfo
                                            val key=layout.visibleItemsInfo.maxByOrNull{layout.priority(it,null)}
                                                ?.takeIf{layout.priority(it,null)>0}?.key as? String
                                            if(key!=null&&key!=item.key&&latestItems.any{it.key==key})selectedKey=key
                                        }
                                    }
                                }),
                            onZoom={value->if(value)zoomed=item.key else if(zoomed==item.key)zoomed=null},
                            onLongPress=if(activity==null)null else ({inspect(item,NexusViewerPane.Rating)}))
                    }else if(thumbnail!=null){
                        Image(thumbnail.asImageBitmap(),item.title,dimensions.clickable(onClickLabel="View original",onClick=select),
                            contentScale=ContentScale.Fit)
                    }else if(original==null&&item.key==target.key)Box(dimensions.background(NexusVisual.imageBackdrop))
                    else NexusPendingImage(item,dimensions.clickable(onClickLabel="View original",onClick=select))
                }
                val scrollingImage=Modifier.fillMaxSize().nestedScroll(releaseTap)
                if(horizontal)LazyRow(state=list,modifier=scrollingImage,verticalAlignment=Alignment.CenterVertically,
                    userScrollEnabled=metadataKey==null){
                    items(items.size,key={items[it].key}){itemContent(it)}
                }else LazyColumn(state=list,modifier=scrollingImage,horizontalAlignment=Alignment.CenterHorizontally,
                    userScrollEnabled=metadataKey==null){
                    items(items.size,key={items[it].key}){itemContent(it)}
                }
            }
            }
            if(checkReceipt!=null&&current==null&&!scrolling)key(target.key,target.uri){
                Box(Modifier.align(Alignment.Center).widthIn(max=480.dp).padding(18.dp)){
                    checkReceipt(target){uri->checked.value=uri}
                }
            }
            if(chrome&&!scrolling&&current!=null&&metadataItem==null){
                Surface(Modifier.align(Alignment.TopCenter).fillMaxWidth(),color=NexusVisual.panel){
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Text("${indexOffset+(at+1).coerceIn(1,items.size)} / ${indexOffset+items.size}"+if(hasMore)"+" else "",
                        Modifier.weight(1f).padding(start=12.dp),color=NexusVisual.text,fontSize=15.sp,maxLines=1)
                    NexusFloatingAction("Back","Close viewer",onClose)
                    Box{
                        NexusFloatingAction("Filter","Viewing mode"){showLayouts=true}
                        DropdownMenu(expanded=showLayouts,onDismissRequest={showLayouts=false}){
                            listOf("Pages","Continuous").forEach{layout->
                                DropdownMenuItem(text={Text(layout)},onClick={
                                    mode=layout;zoomed=null;showLayouts=false
                                })
                            }
                        }
                    }
                    if(activity!=null){
                        NexusFloatingAction("Info","Current file details"){inspect(current,NexusViewerPane.Details)}
                        NexusFloatingAction("More","File actions"){inspect(current,NexusViewerPane.Actions)}
                    }
                }
                }
            }
            if(metadataItem!=null&&activity!=null){
                val bottom=if(pane==NexusViewerPane.Details)horizontal else !wide
                val width=if(pane==NexusViewerPane.Details)panelWidth
                    else (maxWidth*.58f).coerceAtMost(380.dp)
                val position=if(bottom)Modifier.align(Alignment.BottomCenter).fillMaxWidth().heightIn(max=panelHeight)
                    else Modifier.align(Alignment.CenterEnd).fillMaxHeight().width(width)
                val exact=if(metadataItem.uri.authority==FgTeraboxDocumentsProvider.AUTHORITY)
                    cloudOriginalFor(metadataItem) else metadataItem.uri
                if(exact!=null){
                    NexusViewerMetadata(activity,metadataItem.copy(uri=exact),position,
                        bottom,"${indexOffset+items.indexOfFirst{it.key==metadataItem.key}+1} / ${indexOffset+items.size}"+if(hasMore)"+" else "",
                        pane=pane,onPane={pane=it}){metadataKey=null}
                }else Surface(position,color=NexusVisual.panel){
                    Column(Modifier.padding(12.dp)){
                        Text("File actions need the exact original. Close to finish opening or retry.")
                        TextButton(onClick={metadataKey=null}){Text("Close")}
                    }
                }
            }
            if(chrome&&(loading||failed)&&(at>=items.lastIndex-1||indexOffset>0&&at<=1)){
                Surface(modifier=Modifier.align(Alignment.BottomCenter).fillMaxWidth().padding(6.dp),
                    color=NexusVisual.panel,shape=RoundedCornerShape(20.dp)){
                    if(failed)TextButton(onClick=onRetry){Text("Retry gallery")}
                    else Row(Modifier.padding(12.dp),verticalAlignment=Alignment.CenterVertically){
                        CircularProgressIndicator(Modifier.size(18.dp),strokeWidth=2.dp)
                        Spacer(Modifier.width(10.dp));Text("Loading more")
                    }
                }
            }
        }
    }
}

/** A single-pointer cross-axis gesture reveals metadata without taking the
 * reading-axis scroll or a zoom gesture. System gesture edges remain free. */
internal fun Modifier.nexusMetadataGesture(horizontalBrowsing:Boolean,enabled:Boolean,onReveal:()->Unit):Modifier = composed {
    val reveal by rememberUpdatedState(onReveal)
    val canReveal by rememberUpdatedState(enabled)
    // Keep this ancestor input node attached when the list starts moving.
    // Detaching it mid-contact can cancel the descendant's active scroll.
    this.semantics{
        if(canReveal)customActions=listOf(CustomAccessibilityAction("Show file metadata"){
            if(!canReveal)false else{reveal();true}
        })
    }.pointerInput(horizontalBrowsing){
            awaitEachGesture{
                val down=awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
                if(!canReveal)return@awaitEachGesture
                val edge=24.dp.toPx()
                if(down.position.x<edge||down.position.x>size.width-edge||
                    down.position.y<edge||down.position.y>size.height-edge)return@awaitEachGesture
                // Clickables may claim DOWN before they know whether this
                // is a tap. Observe later moves after the child Main pass.
                val initial=awaitPointerEvent(PointerEventPass.Final)
                if(initial.changes.size!=1)return@awaitEachGesture
                val contact=NexusMetadataContact(horizontalBrowsing,24.dp.toPx(),64.dp.toPx())
                while(true){
                    val event=awaitPointerEvent(PointerEventPass.Final)
                    if(!canReveal)break
                    val change=event.changes.firstOrNull{it.id==down.id}?:break
                    val offset=change.position-down.position
                    when(contact.observe(offset.x,offset.y,event.changes.size,change.pressed,change.isConsumed)){
                        NexusMetadataContact.Action.WAIT->Unit
                        NexusMetadataContact.Action.STOP->break
                        NexusMetadataContact.Action.REVEAL->{change.consume();reveal();break}
                    }
                }
            }
        }
}

@Composable
internal fun NexusViewerMetadata(activity:Activity,item:NexusGalleryItem,modifier:Modifier,horizontalBrowsing:Boolean,
                                 position:String?=null,pane:NexusViewerPane=NexusViewerPane.Details,
                                 onPane:(NexusViewerPane)->Unit={},onClose:()->Unit){
    val expected=item.deviceImage
    if(expected!=null){
        var attempt by remember(item.key,pane){mutableIntStateOf(0)}
        val accessible by key(item.key,pane,attempt){
            produceState<Boolean?>(null){
                value=try{
                    runInterruptible(Dispatchers.IO){
                        val current=NexusDeviceRevision.observe(activity.applicationContext,item.uri)
                        current!=null&&expected.matches(current.size(),current.modified())
                    }
                }catch(cancelled:CancellationException){throw cancelled}
                catch(_:Exception){false}
            }
        }
        if(accessible!=true){
            Surface(modifier,color=NexusVisual.panel){
                Column(Modifier.padding(12.dp)){
                    Text(if(accessible==null)"Checking the selected file…" else "File changed or access expired. Reopen the device folder.")
                    Row{
                        if(accessible==false)TextButton(onClick={attempt++}){Text("Retry")}
                        TextButton(onClick=onClose){Text("Close")}
                    }
                }
            }
            return
        }
    }
    if(pane==NexusViewerPane.Actions){
        // The exact current item owns the operation. Open the existing
        // verified action dialog directly instead of showing an empty
        // secondary panel containing only another "File actions" button.
        val close by rememberUpdatedState(onClose)
        var unavailable by remember(item.key,item.uri){mutableStateOf(false)}
        LaunchedEffect(item.key,item.uri){
            if(NexusFileDetails.showOrdinaryActions(activity,item))close() else unavailable=true
        }
        if(unavailable)Surface(modifier,color=NexusVisual.panel){
            Column(Modifier.padding(12.dp)){
                Text("File operations require an exact authorized original location.")
                TextButton(onClick=onClose){Text("Close")}
            }
        }
        return
    }
    // Replace, rather than cover, the metadata contents. The selected
    // original stays mounted with its current zoom, transform and lease.
    if(pane!=NexusViewerPane.Details){
        val close by rememberUpdatedState(onClose)
        key(item.key,item.uri,pane,item.deviceDocument){
            val host=remember{NexusFileDetails.ViewerPanel(pane==NexusViewerPane.Rating){close()}}
            DisposableEffect(host){onDispose{host.dispose()}}
            Surface(modifier,color=NexusVisual.panel){
                Column(Modifier.fillMaxSize()){
                    Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                        NexusFloatingAction("Back","Back to file details"){onPane(NexusViewerPane.Details)}
                        Text(item.title,Modifier.weight(1f),maxLines=1,overflow=TextOverflow.Ellipsis,
                            color=NexusVisual.text,fontSize=14.sp)
                        TextButton(onClick=onClose){Text("Close")}
                    }
                    AndroidView(factory={NexusFileDetails.show(activity,item.uri,item.mime,item.title,host,
                        item.deviceImage,item.deviceDocument,item.refreshDeviceFolder,item.cloudChanged)},
                        modifier=Modifier.fillMaxWidth().weight(1f))
                }
            }
        }
        return
    }
    var retry by remember(item.key,item.uri){mutableIntStateOf(0)}
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle,item.uri){
        var left=false
        val observer=LifecycleEventObserver{_,event->
            if(event==Lifecycle.Event.ON_PAUSE)left=true
            if(left&&event==Lifecycle.Event.ON_RESUME){left=false;retry++}
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer)}
    }
    val description by key(item.key,item.uri,retry){produceState<String?>(null){
        value=try{com.ailm.android.runtime.NexusMetadataRead.read{NexusFileDetails.describe(activity,item.uri,item.mime)}}
        catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){"Metadata unavailable"}
    }}
    val rating by key(item.key,item.uri,retry,NexusFileDetails.ratingRevision.intValue){produceState<String?>(null){
        value=try{com.ailm.android.runtime.NexusMetadataRead.read{
            NexusFileDetails.ratingSummary(activity,item.uri,item.mime,includeEvidence=true)
        }}
        catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){"Personal rating unavailable"}
    }}
    val extent=if(horizontalBrowsing)Modifier.fillMaxWidth()
        else Modifier.fillMaxHeight()
    Surface(modifier.then(extent),color=NexusVisual.panel){
        val location=remember(item.uri){
            runCatching{com.ailm.android.runtime.FolderUriUtils.artworkFolder(item.uri.toString())}
                .getOrDefault("Folder unavailable")
        }
        val summary:@Composable ()->Unit={
            Row(verticalAlignment=Alignment.CenterVertically){
                Text((position?.let{"$it · "}?:"")+item.title,
                    Modifier.weight(1f),color=NexusVisual.text,maxLines=2,fontSize=16.sp,overflow=TextOverflow.Ellipsis)
                TextButton(onClick=onClose){Text("Close")}
            }
            Text(location,color=NexusVisual.muted,fontSize=14.sp)
            Text(description?:"Reading source metadata…",color=NexusVisual.muted,fontSize=14.sp)
            if(description=="Metadata unavailable"||rating=="Personal rating unavailable")
                TextButton(onClick={retry++}){Text("Retry metadata")}
        }
        val evidence:@Composable ()->Unit={
            val lines=(rating?:"Reading personal rating…").lineSequence().filter{it.isNotBlank()}.toList()
            Column(verticalArrangement=Arrangement.spacedBy(6.dp)){
                lines.forEachIndexed{index,line->
                    val label=line.substringBefore(':',"")
                    val value=line.substringAfter(':',line).trim()
                    if(label.isNotBlank()&&value!=line){
                        Text(label,color=NexusVisual.muted,fontSize=12.sp)
                        Text(value,color=NexusVisual.text,fontSize=if(index==0)22.sp else 14.sp,
                            fontWeight=if(index==0)FontWeight.SemiBold else FontWeight.Normal)
                    }else Text(line,color=NexusVisual.text,fontSize=14.sp)
                }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(4.dp)){
                TextButton(onClick={onPane(NexusViewerPane.Rating)}){Text("Rate")}
                TextButton(onClick={onPane(NexusViewerPane.Actions)}){Text("Actions")}
            }
        }
        key(item.key,item.uri){
            BoxWithConstraints(Modifier.fillMaxWidth()){
                if(horizontalBrowsing&&maxWidth>=600.dp){
                    Row(Modifier.fillMaxWidth().padding(horizontal=12.dp,vertical=6.dp),horizontalArrangement=Arrangement.spacedBy(16.dp)){
                        Column(Modifier.weight(1f).verticalScroll(androidx.compose.foundation.rememberScrollState())){summary()}
                        Column(Modifier.weight(1f).verticalScroll(androidx.compose.foundation.rememberScrollState())){evidence()}
                    }
                }else Column(Modifier.verticalScroll(androidx.compose.foundation.rememberScrollState()).padding(12.dp)){
                    summary();evidence()
                }
            }
        }
    }
}

/** Adjacent pages are not yet original viewers. A missing preview must still
 * identify the file, rather than looking like an empty or black image. */
@Composable
private fun NexusPendingImage(item:NexusGalleryItem,modifier:Modifier){
    Box(modifier.background(NexusVisual.imageBackdrop),contentAlignment=Alignment.Center){
        Column(Modifier.padding(12.dp),horizontalAlignment=Alignment.CenterHorizontally){
            Text(item.title,color=NexusVisual.text,maxLines=2,overflow=TextOverflow.Ellipsis)
            Text("Preview not ready",color=NexusVisual.muted,fontSize=12.sp)
        }
    }
}

@Composable
internal fun NexusImageChrome(item:NexusGalleryItem,index:Int,total:Int,hasMore:Boolean,modifier:Modifier,
                              metadata:(()->Unit)?=null,onClose:()->Unit){
    Row(modifier,verticalAlignment=Alignment.CenterVertically){
        NexusFloatingAction("Back","Close viewer",onClose)
        var details by remember{mutableStateOf(false)}
        Box{
            NexusFloatingAction("Info","Current file details"){if(metadata!=null)metadata() else details=true}
            DropdownMenu(expanded=details,onDismissRequest={details=false}){
                DropdownMenuItem(text={Text(item.title,maxLines=2,overflow=TextOverflow.Ellipsis)},enabled=false,onClick={})
                if(total>1||hasMore)DropdownMenuItem(text={Text("$index / $total"+if(hasMore)"+" else "")},enabled=false,onClick={})
            }
        }
    }
}

/** Contextual controls float over the original without consuming its viewing area.
 * Both the collection and individual viewer use the same metadata/rating actions. */
@Composable
internal fun NexusImageActions(item:NexusGalleryItem,modifier:Modifier=Modifier,onActions:(()->Unit)?=null){
    if(onActions!=null){
        Row(modifier){NexusFloatingAction("More","File actions",onActions)}
        return
    }
    val activity=LocalContext.current.let { ctx ->
        var candidate=ctx
        while(candidate is android.content.ContextWrapper && candidate !is Activity)candidate=candidate.baseContext
        candidate as? Activity
    } ?: return
    Row(modifier,verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.End){
        NexusFloatingAction("Info","File and rating"){
            // The opened original offers its contextual rating/metadata
            // rather than a second specialist or administrative menu.
            NexusFileDetails.show(activity,item.uri,item.mime,item.title)
        }
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
internal fun NexusImageSurface(item:NexusGalleryItem,modifier:Modifier=Modifier,preview:Bitmap?=null,onTap:()->Unit,onZoom:(Boolean)->Unit={},onLongPress:(()->Unit)?=null,onPageTap:((Float)->Unit)?=null,feedbackVisible:Boolean=true,
                              visibleSlice:NexusImageRegion.Slice?=null,onCloudOriginal:((Uri)->Unit)?=null){
    NexusFocusedImageSurface(item,modifier,preview,onTap,onZoom,onLongPress,onPageTap,
        feedbackVisible,visibleSlice,onCloudOriginal,null)
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun NexusFocusedImageSurface(item:NexusGalleryItem,modifier:Modifier,preview:Bitmap?,onTap:()->Unit,
    onZoom:(Boolean)->Unit,onLongPress:(()->Unit)?,onPageTap:((Float)->Unit)?=null,feedbackVisible:Boolean,
    visibleSlice:NexusImageRegion.Slice?=null,onCloudOriginal:((Uri)->Unit)?,retainedFocus:NexusGalleryFocusLink?,
    continuousPan:NexusContinuousImagePan?=null){
    BoxWithConstraints(modifier.clipToBounds().background(Color.Black)){
        val viewport=IntSize(constraints.maxWidth.coerceAtLeast(1),constraints.maxHeight.coerceAtLeast(1))
        NexusImageSurfaceContent(item,Modifier.fillMaxSize(),viewport,preview,onTap,onZoom,onLongPress,onPageTap,
            feedbackVisible&&!NexusFileDetails.sheetOpen(item.uri),visibleSlice,onCloudOriginal,retainedFocus,continuousPan)
    }
}

@OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class)
@Composable
private fun NexusImageSurfaceContent(item:NexusGalleryItem,modifier:Modifier,viewport:IntSize,
    preview:Bitmap?,onTap:()->Unit,onZoom:(Boolean)->Unit,onLongPress:(()->Unit)?,onPageTap:((Float)->Unit)?,
    feedbackVisible:Boolean,visibleSlice:NexusImageRegion.Slice?,onCloudOriginal:((Uri)->Unit)?,
    retainedFocus:NexusGalleryFocusLink?,continuousPan:NexusContinuousImagePan?){
    val context=LocalContext.current.applicationContext
    var reload by remember(item.key,item.uri){mutableIntStateOf(0)}
    var recovery by remember(item.key,item.uri){mutableStateOf(false)}
    // Keep the first authorized revision across Retry and viewport changes.
    val originalPin=remember(item.key,item.uri){NexusViewerOriginalPin()}
    val needsHandoff=onCloudOriginal!=null
    val handoff=remember(item.key,item.uri,needsHandoff){if(needsHandoff)MutableStateFlow<Uri?>(null) else null}
    val receiveCloudOriginal by rememberUpdatedState(onCloudOriginal)
    LaunchedEffect(handoff){
        handoff?.collect{exact->if(exact!=null)receiveCloudOriginal?.invoke(exact)}
    }
    // Showing a contextual row or metadata must not reopen the remote
    // original. Decode once for the device viewport; layout and region
    // zoom operate on that same verified source.
    val configuration=LocalConfiguration.current
    val density=LocalDensity.current
    val decodeViewport=with(density){IntSize(
        configuration.screenWidthDp.dp.roundToPx().coerceAtLeast(1),
        configuration.screenHeightDp.dp.roundToPx().coerceAtLeast(1))}
    val opened by key(item.key,item.uri,reload,decodeViewport){produceState<ImageOpen>(ImageOpen.Loading,item.key,item.uri,reload,decodeViewport){
        value=ImageOpen.Loading
        var active:NexusOriginalImage.Decoded?=null
        try{
            value=ImageOpen.Ready(runInterruptible(Dispatchers.IO){
                NexusOriginalImage.decode(context,item.uri,decodeViewport,originalPin,item.deviceImage,recovery,
                    pngCandidate=item.mime.equals("image/png",true)||item.mime.equals("image/apng",true)||item.title.endsWith(".png",true)||item.title.endsWith(".apng",true),
                    apngExpected=item.mime.equals("image/apng",true)||item.title.endsWith(".apng",true),
                    ugoiraExpected=item.mime.equals("image/x-ugoira",true)||NexusUgoiraDrawable.supports(item.title)){
                    handoff?.value=it
                }.also{active=it}
            })
            awaitDispose{}
        }catch(cancelled:CancellationException){throw cancelled}
        catch(failure:Exception){
            val canRecover=originalPin.hasBoundChecksum() &&
                (failure is NexusCloudReadback.ChecksumMismatch || failure is NexusCloudReadback.Incomplete)
            val message=when {
                recovery && canRecover -> "Still unverified. Reopen the folder to check for changes."
                canRecover -> "The original could not be verified. Retry in parts."
                failure is ImageDecoder.DecodeException -> "Original image format could not be opened"
                else -> failure.message.orEmpty().ifBlank{"Original image is unavailable"}
            }
            value=ImageOpen.Failed(message,canRecover && !recovery)
        }
        catch(_:OutOfMemoryError){value=ImageOpen.Failed("Image could not be decoded with available memory")}
        finally{
            kotlinx.coroutines.withContext(kotlinx.coroutines.NonCancellable+Dispatchers.IO){
                try{active?.close()}catch(problem:IOException){
                    android.util.Log.w("NexusViewer","Original cleanup failed: "+problem.javaClass.simpleName)
                }
            }
        }
    }}
    val decoded=(opened as? ImageOpen.Ready)?.decoded
    val drawable=decoded?.drawable
    val moving=drawable?.takeIf{it is Animatable}
    val bitmap=(drawable as? BitmapDrawable)?.bitmap
    val expectsAnimation=item.mime.equals("image/gif",ignoreCase=true)||item.title.endsWith(".gif",ignoreCase=true)||
        item.mime.equals("image/apng",true)||item.title.endsWith(".apng",true)||
        item.mime.equals("image/x-ugoira",true)||NexusUgoiraDrawable.supports(item.title)
    var localScale by remember(item.key,item.uri,reload){mutableFloatStateOf(1f)}
    var localPan by remember(item.key,item.uri,reload){mutableStateOf(Offset.Zero)}
    // Once list movement starts, the image should move with its slot
    // instead of repeatedly restoring its focal point to the viewport.
    var overflowContact by remember(item.key,item.uri,reload){mutableStateOf<Any?>(null)}
    val listParent=remember{NestedScrollDispatcher()}
    val pinContainer=LocalPinnableContainer.current
    val currentContinuous by rememberUpdatedState(continuousPan)
    val maximumFling=remember(context){android.view.ViewConfiguration.get(context).scaledMaximumFlingVelocity.toFloat()}
    DisposableEffect(item.key){onDispose{onZoom(false)}}
    BoxWithConstraints(modifier.clipToBounds().background(Color.Black),contentAlignment=Alignment.Center){
        val width=constraints.maxWidth.toFloat()
        val height=constraints.maxHeight.toFloat()
        val intrinsicW=(decoded?.width?:preview?.width)?.coerceAtLeast(1)?.toFloat()?:width.coerceAtLeast(1f)
        val intrinsicH=(decoded?.height?:preview?.height)?.coerceAtLeast(1)?.toFloat()?:height.coerceAtLeast(1f)
        val fit=min(width.coerceAtLeast(1f)/intrinsicW,height.coerceAtLeast(1f)/intrinsicH)
        val fittedW=intrinsicW*fit
        val fittedH=intrinsicH*fit
        val maxZoom=max(6f,1f/fit)
        // Do not infer the original's coordinate system from a thumbnail.
        val focusFrame=if(decoded==null||visibleSlice?.matches(width,height)==false)null else {
            val x=visibleSlice?.takeIf{it.horizontal}
            val y=visibleSlice?.takeUnless{it.horizontal}
            NexusGalleryFocus.Frame(fittedW,fittedH,x?.pixels?.toFloat()?:width,y?.pixels?.toFloat()?:height,
                x?.centerShift?:0f,y?.centerShift?:0f)
        }
        fun currentTransform():NexusImageTransform.Value{
            val focus=retainedFocus
            val restored=if(overflowContact==null&&focus!=null&&focusFrame!=null)
                NexusGalleryFocus.restore(focus.read(),focus.witness,focusFrame,maxZoom) else null
            return if(restored!=null)NexusImageTransform.Value(restored.zoom(),restored.x(),restored.y())
                else NexusImageTransform.Value(localScale,localPan.x,localPan.y)
        }
        val position=currentTransform()
        val scale=position.scale
        val pan=Offset(position.x,position.y)
        val currentScale by rememberUpdatedState(newValue={currentTransform().scale})
        LaunchedEffect(scale>1.01f){onZoom(scale>1.01f)}
        LaunchedEffect(viewport,intrinsicW,intrinsicH,visibleSlice,overflowContact){
            if(overflowContact!=null)return@LaunchedEffect
            val next=NexusImageTransform.apply(NexusImageTransform.Value(localScale,localPan.x,localPan.y),
                1f,0f,0f,width/2,height/2,width,height,fittedW,fittedH,maxZoom,visibleSlice)
            localScale=next.scale;localPan=Offset(next.x,next.y)
        }
        val applyTransform by rememberUpdatedState(newValue={zoom:Float,delta:Offset,anchor:Offset->
            val previous=currentTransform()
            val next=NexusImageTransform.apply(previous,
                zoom,delta.x,delta.y,anchor.x,anchor.y,width,height,fittedW,fittedH,maxZoom,visibleSlice)
            if(next!=previous){
                localScale=next.scale;localPan=Offset(next.x,next.y)
                if(retainedFocus!=null&&focusFrame!=null)
                    retainedFocus.write(NexusGalleryFocus.capture(retainedFocus.witness,focusFrame,next.scale,next.x,next.y))
            }
            Offset(next.x-previous.x,next.y-previous.y)
        })
        val freezeTransform by rememberUpdatedState(newValue={
            val current=currentTransform()
            localScale=current.scale;localPan=Offset(current.x,current.y)
        })
        val latestTap by rememberUpdatedState(onTap)
        val latestPageTap by rememberUpdatedState(onPageTap)
        val latestLongPress by rememberUpdatedState(onLongPress)
        val readingZoom by rememberUpdatedState(
            NexusReaderPagePolicy.readingZoom(fittedW,fittedH,viewport.width,viewport.height))
        val childModifier=if(continuousPan!=null)
            Modifier.nestedScroll(galleryImageNestedScroll,listParent) else Modifier
        val gestures=Modifier.fillMaxSize().then(childModifier)
            .pointerInput(item.key,item.uri,continuousPan?.horizontal,pinContainer){
                var fling:Job?=null
                awaitEachGesture{
                    val down=awaitFirstDown(requireUnconsumed=false,pass=PointerEventPass.Initial)
                    fling?.cancel()
                    val config=currentContinuous
                    val contact=NexusImageContact(viewConfiguration.touchSlop)
                    val token=Any()
                    val velocity=if(config!=null)VelocityTracker().apply{addPosition(down.uptimeMillis,Offset.Zero)} else null
                    var distance=Offset.Zero
                    var multiTouch=false
                    var transferred=false
                    var normalRelease=false
                    var pin:androidx.compose.ui.layout.PinnableContainer.PinnedHandle?=null
                    fun endTransfer(){
                        if(overflowContact===token)overflowContact=null
                        if(transferred)config?.transferred?.invoke(token,false)
                        pin?.release()
                    }
                    try{
                        do{
                            val event=awaitPointerEvent(PointerEventPass.Initial)
                            val pressed=event.changes.count{it.pressed}
                            val tracked=event.changes.firstOrNull{it.id==down.id}
                            val deltaFromDown=tracked?.let{it.position-down.position}?:Offset.Zero
                            if(pressed>=2)multiTouch=true
                            // Compose sends an already-consumed synthetic up
                            // on cancellation. Read this before claiming it.
                            if(pressed==0)normalRelease=event.type==PointerEventType.Release&&
                                tracked!=null&&tracked.previousPressed&&!tracked.isConsumed
                            if(!multiTouch&&tracked!=null){
                                // Track the finger's changes, not its absolute
                                // coordinates in a row that is itself moving.
                                distance+=tracked.position-tracked.previousPosition
                                velocity?.addPosition(tracked.uptimeMillis,distance)
                            }
                            if(contact.ownsMotion(pressed,currentScale(),deltaFromDown.x,deltaFromDown.y)){
                                if(pressed>=1){
                                    val delta=event.calculatePan()
                                    if(!multiTouch&&pressed==1&&config!=null&&config.allowed()&&transferred){
                                        val remaining=if(config.horizontal)Offset(delta.x,0f)else Offset(0f,delta.y)
                                        listParent.dispatchPostScroll(Offset.Zero,remaining,NestedScrollSource.UserInput)
                                    }else{
                                        val zoom=if(pressed>=2)event.calculateZoom() else 1f
                                        val anchor=event.calculateCentroid(useCurrent=false)
                                        if(zoom.isFinite()&&zoom>0f&&anchor.x.isFinite()&&anchor.y.isFinite()){
                                            val used=applyTransform(zoom,delta,anchor)
                                            if(!multiTouch&&pressed==1&&config!=null&&config.allowed()){
                                                val along=abs(if(config.horizontal)distance.x else distance.y)
                                                val across=abs(if(config.horizontal)distance.y else distance.x)
                                                val remaining=if(config.horizontal)Offset(galleryScrollRemainder(delta.x,used.x),0f)
                                                    else Offset(0f,galleryScrollRemainder(delta.y,used.y))
                                                if(along>=viewConfiguration.touchSlop&&along>across*1.5f&&remaining.getDistance()>0.01f){
                                                    // Pin before dispatch: the first delta can
                                                    // already move the input row offscreen.
                                                    pin=pinContainer?.pin()
                                                    freezeTransform()
                                                    if(listParent.dispatchPostScroll(
                                                            Offset.Zero,remaining,NestedScrollSource.UserInput).getDistance()>0.01f){
                                                        overflowContact=token
                                                        transferred=true
                                                        config.transferred(token,true)
                                                    }else{
                                                        pin?.release()
                                                        pin=null
                                                    }
                                                }
                                            }
                                        }
                                    }
                                }
                                // A true pinch, including its surviving finger,
                                // never drives a gallery scroll or release fling.
                                event.changes.forEach{it.consume()}
                            }
                        }while(pressed>0)
                    }finally{
                        if(transferred&&normalRelease&&!multiTouch&&config!=null&&config.allowed()){
                            val measured=velocity?.calculateVelocity()?:Velocity.Zero
                            val component=(if(config.horizontal)measured.x else measured.y)
                                .takeIf(Float::isFinite)?.coerceIn(-maximumFling,maximumFling)?:0f
                            val remaining=if(config.horizontal)Velocity(component,0f)else Velocity(0f,component)
                            fling=config.scope.launch(start=CoroutineStart.UNDISPATCHED){
                                try{
                                    if(remaining!=Velocity.Zero){
                                        val used=listParent.dispatchPreFling(remaining)
                                        listParent.dispatchPostFling(Velocity.Zero,remaining-used)
                                    }
                                }finally{endTransfer()}
                            }
                        }else endTransfer()
                    }
                }
            }
            .pointerInput(item.key){detectTapGestures(onTap={point->
                val pageTap=latestPageTap
                if(currentScale()<=1.01f&&pageTap!=null)pageTap(point.x/size.width.coerceAtLeast(1)) else latestTap()
            },
                onLongPress=if(onLongPress!=null){{latestLongPress?.invoke()}}else null,
                onDoubleTap={anchor->
                val zoom=currentScale()
                applyTransform(if(zoom>1.01f)1f/zoom else readingZoom/zoom,Offset.Zero,anchor)
            })}
        val imageModifier=Modifier.fillMaxSize().graphicsLayer(scaleX=scale,scaleY=scale,translationX=pan.x,translationY=pan.y)
        when{
            moving!=null->Box(gestures){
                NexusAnimatedPixels(moving,item.title,imageModifier)
            }
            bitmap!=null&&decoded!=null->Box(gestures){
                val imageWidth=fittedW*scale
                val imageHeight=fittedH*scale
                val left=(width-imageWidth)/2+pan.x
                val top=(height-imageHeight)/2+pan.y
                // The fitted image remains responsive during a gesture. After a
                // short quiet period, decode only the visible original region at
                // its required native pixel density; never upscale a thumbnail
                // and call it a full-resolution view.
                val request=if((bitmap.width<decoded.width||bitmap.height<decoded.height)&&
                    fit*scale>min(bitmap.width.toFloat()/decoded.width,bitmap.height.toFloat()/decoded.height))
                    NexusImageRegion.request(decoded.width,decoded.height,width,height,left,top,imageWidth,imageHeight,visibleSlice)
                    else null
                var detail by remember(decoded){mutableStateOf<NexusImageRegion.Window?>(null)}
                var retry by remember(decoded,request){mutableIntStateOf(0)}
                var detailFailure by remember(decoded,request){mutableStateOf<String?>(null)}
                LaunchedEffect(decoded,request,retry){
                    if(request==null){detail=null;return@LaunchedEffect}
                    if(detail?.requested==request&&detail?.reduced==false)return@LaunchedEffect
                    delay(140)
                    detailFailure=null
                    var pending:NexusImageRegion.Window?=null
                    try{
                        runInterruptible(Dispatchers.IO){pending=NexusImageRegion.window(decoded,request)}
                        currentCoroutineContext().ensureActive()
                        detail=pending
                        pending=null
                    }catch(cancelled:CancellationException){throw cancelled}
                    catch(failure:Exception){detailFailure=failure.message?:"Original detail unavailable";detail=null}
                    catch(_:OutOfMemoryError){detailFailure="Not enough memory for original detail";detail=null}
                    finally{pending?.discardUnpublished()}
                }
                // The last confirmed overlapping area stays sharp during a
                // short pan. Reproject by its own exact target raster, never
                // by the new zoom factor's requested crop coordinates.
                val visible=detail?.takeIf{request!=null&&it.effective.targetWidth>=bitmap.width&&
                    it.effective.targetHeight>=bitmap.height}
                // Alpha belongs to one copy of each original pixel. Exclude
                // the whole verified window outside the overview transform;
                // the uncovered part of a moving image stays visible.
                val coverage=visible?.effective?.project(left,top,imageWidth,imageHeight)
                val underlay=if(coverage==null||!coverage.visible)Modifier else Modifier.drawWithContent{
                    val canvas=drawContext.canvas.nativeCanvas
                    val saved=canvas.save()
                    try{
                        canvas.clipOutRect(coverage.left,coverage.top,coverage.right,coverage.bottom)
                        drawContent()
                    }finally{canvas.restoreToCount(saved)}
                }
                Image(bitmap.asImageBitmap(),item.title,underlay.then(imageModifier),contentScale=ContentScale.Fit)
                if(visible!=null){
                    val parts=remember(visible){visible.crops.map{it.request to it.bitmap.asImageBitmap()}}
                    Canvas(Modifier.fillMaxSize()){
                        for((crop,image) in parts){
                            val area=crop.project(left,top,imageWidth,imageHeight)
                            if(area.visible&&area.right>0&&area.bottom>0&&area.left<size.width&&area.top<size.height)
                                drawImage(image,dstOffset=IntOffset(area.left,area.top),
                                    dstSize=IntSize(area.right-area.left,area.bottom-area.top))
                        }
                    }
                }
                val reduced=detail?.let{it.requested==request&&it.reduced}==true
                if((detailFailure!=null||reduced)&&feedbackVisible)VisibleFeedback(viewport,visibleSlice){
                    TextButton(onClick={detail=null;detailFailure=null;retry++},
                        modifier=Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom=64.dp)
                            .background(NexusVisual.panel,RoundedCornerShape(8.dp))){
                        Text(if(reduced)"Reduced detail · Retry" else "Original detail unavailable · Retry",color=NexusVisual.text)
                    }
                }
            }
            opened is ImageOpen.Failed->Box(gestures,contentAlignment=Alignment.Center){
                // Original retrieval failure must not discard an attributable
                // preview or imply that thumbnail pixels are full resolution.
                if(preview!=null)Image(preview.asImageBitmap(),item.title,imageModifier,contentScale=ContentScale.Fit)
                VisibleFeedback(viewport,visibleSlice){
                    if(feedbackVisible)Surface(
                        modifier=Modifier.align(if(preview!=null)Alignment.BottomCenter else Alignment.Center)
                            .navigationBarsPadding().padding(8.dp).widthIn(max=440.dp),
                        color=NexusVisual.panel,shape=RoundedCornerShape(14.dp)
                    ){
                        Row(Modifier.padding(horizontal=10.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically){
                            Column(Modifier.weight(1f)){
                                Text(if(preview!=null)"Original unavailable · preview shown" else "Image unavailable",
                                    color=NexusVisual.text,style=MaterialTheme.typography.titleSmall,maxLines=2,
                                    overflow=TextOverflow.Ellipsis)
                                Text((opened as ImageOpen.Failed).message,color=NexusVisual.muted,fontSize=13.sp)
                            }
                            val parts=(opened as ImageOpen.Failed).byParts
                            TextButton(onClick={recovery=parts;reload++}){
                                Text(if(parts)"Retry in parts" else "Retry original")
                            }
                        }
                    }else if(preview!=null&&!NexusFileDetails.sheetOpen(item.uri)){
                        Text("Preview only",Modifier.align(Alignment.TopStart).background(NexusVisual.panel).padding(6.dp),
                            color=NexusVisual.text,fontSize=13.sp)
                    }
                }
            }
            else->Box(gestures,contentAlignment=Alignment.Center){
                // Opening an animated original must not masquerade as a
                // successfully opened static PNG. Loading/failure remain distinct.
                if(preview!=null&&!expectsAnimation)Image(preview.asImageBitmap(),item.title,imageModifier,contentScale=ContentScale.Fit)
                VisibleFeedback(viewport,visibleSlice){
                    if(preview!=null&&!expectsAnimation){
                        if(feedbackVisible)Surface(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(12.dp),
                            color=NexusVisual.panel,shape=RoundedCornerShape(20.dp)){
                            Text("Preview shown · loading original",modifier=Modifier.padding(horizontal=12.dp,vertical=8.dp),
                                color=NexusVisual.text,fontSize=12.sp)
                        }
                    }else{
                        Column(Modifier.padding(16.dp),horizontalAlignment=Alignment.CenterHorizontally,
                            verticalArrangement=Arrangement.spacedBy(8.dp)){
                            CircularProgressIndicator(Modifier.size(28.dp),color=NexusVisual.silver,strokeWidth=2.dp)
                            Text(if(expectsAnimation)"Opening animation" else "Opening original",color=NexusVisual.text,fontSize=14.sp)
                            Text(item.title,color=NexusVisual.muted,fontSize=12.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                        }
                    }
                }
            }
        }
    }
}

/** Controls belong to the part of the continuous image the owner can
 * actually see. Do not shrink the image or change gesture coordinates. */
@Composable
private fun BoxScope.VisibleFeedback(viewport:IntSize,slice:NexusImageRegion.Slice?,content:@Composable BoxScope.()->Unit){
    if(slice==null){content();return}
    if(!slice.matches(viewport.width.toFloat(),viewport.height.toFloat()))return
    Box(Modifier.layout{measurable,_->
        val width=if(slice.horizontal)slice.pixels else viewport.width
        val height=if(slice.horizontal)viewport.height else slice.pixels
        val feedback=measurable.measure(Constraints.fixed(width,height))
        layout(viewport.width,viewport.height){
            // The slice already accounts for physical RTL placement.
            feedback.place(if(slice.horizontal)slice.start else 0,if(slice.horizontal)0 else slice.start)
        }
    }.clipToBounds(),contentAlignment=Alignment.Center,content=content)
}

private sealed interface ImageOpen {
    data object Loading:ImageOpen
    data class Ready(val decoded:NexusOriginalImage.Decoded):ImageOpen
    data class Failed(val message:String,val byParts:Boolean=false):ImageOpen
}

internal object NexusOriginalImage {
    class Decoded(val drawable:Drawable,val width:Int,val height:Int,val source:ImageDecoder.Source,
                  private val lease:FgRounderOriginalPreviews.OriginalSourceLease?=null,
                  private val authorized:()->Unit={}) : java.io.Closeable{
        private var closed=false
        @Synchronized fun <T> withSource(read:(ImageDecoder.Source)->T):T{
            check(!closed){"Original viewer is closed"}
            authorized()
            val result=read(source)
            authorized()
            return result
        }
        @Synchronized override fun close(){
            if(closed)return
            closed=true
            try{
                (drawable as? Animatable)?.stop()
                (drawable as? java.io.Closeable)?.close()
            }finally{lease?.close()}
        }
    }
    private val openDecoders=java.util.concurrent.Semaphore(2,true)
    fun decode(context:android.content.Context,uri:Uri,viewport:IntSize,
               pin:NexusViewerOriginalPin=NexusViewerOriginalPin(),deviceImage:NexusObservedDeviceImage?=null,
               recovery:Boolean=false,pngCandidate:Boolean=false,apngExpected:Boolean=false,ugoiraExpected:Boolean=false,onCloudOriginal:(Uri)->Unit={}):Decoded{
        openDecoders.acquire()
        try{return open(context,uri,viewport,pin,deviceImage,recovery,pngCandidate,apngExpected,ugoiraExpected,onCloudOriginal)}finally{openDecoders.release()}
    }
    private fun open(context:android.content.Context,requestedUri:Uri,viewport:IntSize,pin:NexusViewerOriginalPin,
                     deviceImage:NexusObservedDeviceImage?,recovery:Boolean,pngCandidate:Boolean,apngExpected:Boolean,ugoiraExpected:Boolean,onCloudOriginal:(Uri)->Unit):Decoded{
        val uri=FgTeraboxDocumentsProvider.currentExactReadUri(context,requestedUri)
        if(uri.authority!=FgTeraboxDocumentsProvider.AUTHORITY){
            val source=ImageDecoder.createSource(context.contentResolver,uri)
            fun confirm(){
                val observation=NexusDeviceRevision.observe(context,uri)
                if(deviceImage!=null&&observation==null)throw IOException("Reopen the folder to restore device access")
                pin.confirmDevice(uri.toString(),deviceImage,observation?.size(),observation?.modified())
            }
            confirm()
            val decoded=decodeMaybeApng(context,source,viewport,pngCandidate,apngExpected,ugoiraExpected,
                descriptor={context.contentResolver.openFileDescriptor(uri,"r")},authorized=::confirm)
            confirm()
            return Decoded(decoded.drawable,decoded.width,decoded.height,decoded.source,authorized={confirm()})
        }
        // Pin both modern scoped and retained legacy documents to the real
        // provider account, object ID, size, revision and checksum (if exposed).
        val client=FgTeraboxDocumentsProvider.clientForUri(context,uri)
        val scope=client.metadataScope()
        val path=FgTeraboxDocumentsProvider.cloudPath(uri)
        val hint=FgTeraboxDocumentsProvider.sizeHint(uri)
        // Only the original tb:/ grant can legitimately omit a file length.
        // A scoped -1 denotes a folder, never a request to bind a replacement.
        if(hint<0L&&!android.provider.DocumentsContract.getDocumentId(uri).startsWith("tb:/"))
            throw IOException("Selected cloud document is not a file")
        val requested=FgTeraboxDocumentsProvider.revisionForUri(uri)
        fun current():NexusViewerOriginalPin.Bound{
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()
            client.requireScope(scope)
            val row=client.selectedFileMetadata(path)
            client.requireScope(scope)
            return pin.bind(scope,path,hint,requested,row,readRelocation=uri!=requestedUri)
        }
        val selected=current()
        val revision=selected.qualifiedRevision()
        val pinnedUri=FgTeraboxDocumentsProvider.uriForAccountSelection(selected.account,revision)
        if(FgTeraboxDocumentsProvider.revisionForUri(pinnedUri)?.suffix()!=revision.suffix())
            throw IOException("Selected original has no matching file revision")
        // View and file actions share the exact same admitted account and
        // revision, including a checksum first learned by this viewer.
        onCloudOriginal(pinnedUri)
        fun confirm(){current()}
        val sourceReader=NexusVerifiedImageSource(context,client,selected)
        fun stage(complete:Boolean=false,parts:Boolean=false):Decoded{
            var acquired:FgRounderOriginalPreviews.OriginalSourceLease?=null
            try{
                val lease=sourceReader.open(complete,byParts=parts,confirm=::confirm).use{checked->
                    FgRounderOriginalPreviews.stageSelectedOriginal(context,checked,revision.size).also{acquired=it}
                }
                val decoded=decodeMaybeApng(context,lease.source(),viewport,pngCandidate,apngExpected,ugoiraExpected,
                    descriptor={lease.readDescriptor()},authorized={client.requireScope(scope)})
                client.requireScope(scope)
                // The retained bounded private source is now independent of
                // subsequent provider changes, but never of account revocation.
                // Ugoira already verified and leased the nested original.
                // Its outer encrypted-source staging is no longer needed.
                val retainedLease=if(decoded.drawable is NexusUgoiraDrawable){lease.close();null}else lease
                return Decoded(decoded.drawable,decoded.width,decoded.height,decoded.source,retainedLease){
                    client.requireScope(scope)
                }
            }catch(problem:Throwable){
                // Even a transport close failure can occur after staging.
                try{acquired?.close()}catch(cleanup:Throwable){problem.addSuppressed(cleanup)}
                throw problem
            }
        }
        val bounded=revision.size<=FgRounderOriginalPreviews.MAX_ORIGINAL_PREVIEW_BYTES
        // A manual segmented pass never triggers another automatic full read.
        if(recovery && selected.hasChecksum)return stage(parts=true)
        // An explicitly animated PNG needs its original frame byte stream
        // throughout playback. Reuse one verified temporary lease rather
        // than redownloading the same compressed frames every loop.
        if(apngExpected||ugoiraExpected)return if(selected.hasChecksum)NexusCloudReadback.recoverBoundedOriginal(
            stop={Thread.currentThread().isInterrupted},confirm=::confirm,attempt=::stage) else stage()
        if(bounded&&selected.hasChecksum)return NexusCloudReadback.recoverBoundedOriginal(
            stop={Thread.currentThread().isInterrupted},confirm=::confirm,attempt=::stage)
        // The proxy reader must not use a length-only URI for the first decode
        // or later zoom requests. Legacy grants were bound by clientForUri.
        val source=ImageDecoder.createSource(context.contentResolver,pinnedUri)
        val decoded=try{decodeMaybeApng(context,source,viewport,pngCandidate,apngExpected,ugoiraExpected,
            descriptor={context.contentResolver.openFileDescriptor(pinnedUri,"r")},authorized={client.requireScope(scope)})}
        catch(failure:IOException){
            if(Thread.currentThread().isInterrupted)throw failure
            confirm()
            if(selected.hasChecksum)return NexusCloudReadback.recoverStagedOriginal(null,
                {Thread.currentThread().isInterrupted},::confirm,::stage)
            if(!bounded)throw failure
            return stage()
        }
        confirm()
        // Each live ranged zoom checks before AND after reading. A changed
        // original must never contribute pixels to the previous selection.
        return Decoded(decoded.drawable,decoded.width,decoded.height,decoded.source,authorized={confirm()})
    }

    private fun decodeMaybeApng(context:android.content.Context,source:ImageDecoder.Source,viewport:IntSize,
                                candidate:Boolean,required:Boolean,ugoira:Boolean,descriptor:()->android.os.ParcelFileDescriptor?,
                                authorized:()->Unit):Decoded{
        if(ugoira){
            val fd=descriptor()?:throw IOException("Ugoira original archive unavailable")
            val animation=NexusUgoiraDrawable.open(context,fd,viewport,authorized)
            return Decoded(animation,animation.intrinsicWidth,animation.intrinsicHeight,source)
        }
        if(candidate||required){
            val fd=descriptor()
            if(fd!=null){
                val animated=NexusApngDrawable.open(fd,context.cacheDir,viewport,authorized)
                if(animated!=null)return Decoded(animated,animated.intrinsicWidth,animated.intrinsicHeight,source)
            }
            if(required)throw IOException("The selected APNG animation could not be decoded")
        }
        return decode(source,viewport)
    }
    private fun decode(input:ImageDecoder.Source,viewport:IntSize):Decoded{
        var originalWidth=0
        var originalHeight=0
        val drawable=ImageDecoder.decodeDrawable(input) { decoder, info, _ ->
            val width = info.size.width
            val height = info.size.height
            originalWidth=width
            originalHeight=height
            // A drawable decoder can hold multiple frame buffers. The
            // process also hosts catalogue and specialist model data.
            val maxPixels = NexusDecodeBudget.pixels(info.isAnimated,false)
            val maxDimension = if (info.isAnimated) 2304.0 else 6000.0
            val ratio = minOf(1.0, maxDimension / maxOf(width, height),
                sqrt(maxPixels / (width.toDouble() * height)),
                viewport.width.toDouble()/width, viewport.height.toDouble()/height)
            if (ratio < 1.0) decoder.setTargetSize(maxOf(1,(width*ratio).roundToInt()), maxOf(1,(height*ratio).roundToInt()))
        }
        check(originalWidth>0&&originalHeight>0){"Invalid image dimensions"}
        return Decoded(drawable,originalWidth,originalHeight,input)
    }
}
