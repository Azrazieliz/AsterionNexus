package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.view.ViewGroup
import androidx.activity.ComponentDialog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.ViewCompositionStrategy
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ailm.android.runtime.NexusVisualCursor
import com.ailm.android.runtime.NexusVisualItem
import com.ailm.android.runtime.NexusVisualPage
import com.ailm.android.runtime.StandaloneRuntime
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.util.Locale

/** Use the very same paged Review picker and decision sheet as Organising.
 * It owns its modal sheet. The host exists only to supply the lifecycle and
 * the verified viewer for this activity, including in-panel file details. */
internal fun showNexusExactComparison(activity:Activity,id:Int,source:StandaloneRuntime.NexusRatingSource){
    if(activity.isDestroyed||activity.isFinishing)return
    val dialog=ComponentDialog(activity)
    dialog.setOwnerActivity(activity)
    dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(android.graphics.Color.TRANSPARENT))
    dialog.setContentView(ComposeView(activity).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        setContent{
            com.ailm.android.ui.theme.AsterionTheme{
                com.ailm.android.ui.screens.NexusSelectedExactCopies(id,source,{number,name,expected->
                    val item=NexusVisualItem(number,name,"image/*",expected,null)
                    val original=runInterruptible(Dispatchers.IO){
                        verifiedVisualUri(activity.applicationContext,item,NexusVisualSourceUse.Open)
                    }
                    kotlinx.coroutines.currentCoroutineContext().ensureActive()
                    check(dialog.isShowing&&!activity.isDestroyed&&!activity.isFinishing)
                    check((activity as? LifecycleOwner)?.lifecycle?.currentState
                        ?.isAtLeast(Lifecycle.State.RESUMED)!=false)
                    original.open(activity,item)
                }){dialog.dismiss()}
            }
        }
    })
    dialog.show()
}

internal fun showNexusVisualComparison(activity: Activity,id: Int,source: StandaloneRuntime.NexusRatingSource) {
    val dialog=ComponentDialog(activity)
    dialog.setOwnerActivity(activity)
    dialog.setContentView(ComposeView(activity).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        setContent{
            NexusSkin {
                NexusSimilarArtworkResults(activity,id,source){dialog.dismiss()}
            }
        }
    })
    dialog.show()
    dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT)
}

private data class SimilarGalleryRow(val item:NexusVisualItem,val page:NexusVisualPage)

/** Opened-file discovery uses the same revision-pinned ranking mechanism
 * as the existing specialist picker, with a continuous Gallery projection.
 * A returned viewer stays above the same grid and scroll anchor. */
@Composable
private fun NexusSimilarArtworkResults(activity:Activity,id:Int,source:StandaloneRuntime.NexusRatingSource,onClose:()->Unit){
    val app=activity.applicationContext
    val scope=rememberCoroutineScope()
    val grid=rememberLazyGridState()
    val expected=remember(id,source){NexusVisualSelection.witness(id,source)}
    var rows by remember(id,source){mutableStateOf(emptyList<SimilarGalleryRow>())}
    var cursor by remember(id,source){mutableStateOf<NexusVisualCursor?>(null)}
    var more by remember(id,source){mutableStateOf(true)}
    var busy by remember(id,source){mutableStateOf(false)}
    var retry by remember{mutableIntStateOf(0)}
    var problem by remember{mutableStateOf<String?>(null)}
    var opening by remember{mutableStateOf<Int?>(null)}
    val nearEnd by remember{derivedStateOf{
        rows.isEmpty()||(grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:0)>=rows.size-10
    }}
    LaunchedEffect(nearEnd,cursor,retry,more){
        if(!nearEnd||!more||problem!=null)return@LaunchedEffect
        busy=true
        try{
            val page=runInterruptible(Dispatchers.IO){
                StandaloneRuntime.initialize(app)
                val bound=checkNotNull(StandaloneRuntime.nexusRatingSource(id))
                check(NexusVisualSelection.witness(id,bound)==expected){"The original changed. Reopen it to find similar artwork."}
                StandaloneRuntime.nexusVisualPage(id,"",cursor,bound).also{
                    check(StandaloneRuntime.nexusVisualPageCurrent(it))
                }
            }
            check(cursor==null||cursor?.stamp==page.stamp){"The results changed. Retry to refresh."}
            val prior=rows.mapTo(hashSetOf()){it.item.id}
            check(page.items.none{it.id in prior}){"The visual index returned a repeated page"}
            rows=rows+page.items.map{SimilarGalleryRow(it,page)}
            check(page.next==null||page.next!=cursor){"The visual index did not advance"}
            more=page.next!=null
            cursor=page.next
        }catch(cancelled:CancellationException){throw cancelled}
        catch(failed:Exception){problem=failed.message?:"The artwork is unavailable"}
        finally{busy=false}
    }
    fun open(row:SimilarGalleryRow){
        if(opening!=null)return
        opening=row.item.id
        scope.launch{
            try{
                val original=runInterruptible(Dispatchers.IO){
                    check(StandaloneRuntime.nexusVisualPageCurrent(row.page)){"Results changed · Retry"}
                    verifiedVisualUri(app,row.item,NexusVisualSourceUse.Open).also{
                        check(StandaloneRuntime.nexusVisualPageCurrent(row.page))
                    }
                }
                ensureActive()
                if(!activity.isFinishing&&!activity.isDestroyed)original.open(activity,row.item)
            }catch(cancelled:CancellationException){throw cancelled}
            catch(failed:Exception){problem=failed.message?:"Original unavailable"}
            finally{opening=null}
        }
    }
    Column(Modifier.fillMaxSize().safeDrawingPadding()){
        Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically){
            NexusFloatingAction("Back","Back to original artwork",onClose)
            Text("Similar artwork",Modifier.weight(1f),fontSize=18.sp,color=NexusVisual.text)
        }
        LazyVerticalGrid(columns=GridCells.Fixed(NexusGalleryPreferences.density(app)),
            modifier=Modifier.weight(1f).fillMaxWidth(),state=grid,
            verticalArrangement=Arrangement.spacedBy(3.dp),horizontalArrangement=Arrangement.spacedBy(3.dp)){
            items(rows,key={it.item.id}){row->
                Box(Modifier.fillMaxWidth().aspectRatio(.84f).clickable(enabled=opening==null){open(row)}){
                    VisualArt(row.item,Modifier.fillMaxSize())
                    if(opening==row.item.id)Text("Opening…",Modifier.align(Alignment.BottomCenter),
                        color=NexusVisual.text,fontSize=13.sp)
                }
            }
            if(problem!=null||busy||(!more&&rows.isEmpty())){
                item(span={androidx.compose.foundation.lazy.grid.GridItemSpan(maxLineSpan)}){
                    Column(Modifier.fillMaxWidth().padding(20.dp),horizontalAlignment=Alignment.CenterHorizontally){
                        Text(problem?:if(busy)"Finding artwork…" else "No similar artwork found",color=NexusVisual.muted,fontSize=14.sp)
                        if(problem!=null)TextButton(onClick={
                            // A changed visual index cannot be appended to the
                            // old result order. The user explicitly refreshes.
                            rows=emptyList();cursor=null;more=true;problem=null;retry++
                        }){Text("Retry",color=NexusVisual.accent)}
                    }
                }
            }
        }
    }
}

/** Saved state deliberately contains neither an original URI nor a cloud
 * path. A reused row number cannot select different artwork on restoration. */
internal object NexusVisualSelection {
    fun witness(id:Int,source:StandaloneRuntime.NexusRatingSource):String =
        NexusOriginalStore.sourceKey(buildString {
            for(value in listOf("visual-v1",id.toString(),source.uri,source.bytes?.toString(),
                source.modified?.toString(),source.sha256,source.account,source.path,
                source.remoteId?.toString(),source.checksum)){
                append(value?.length?:-1).append(':').append(value.orEmpty())
            }
        })
}

private val visualCursorSaver=Saver<NexusVisualCursor?,Bundle>(
    save={cursor->cursor?.let{c->Bundle().apply {
        putString("stamp",c.stamp);putString("key",c.key);putInt("id",c.id)
        c.score?.let{putDouble("score",it)}
        putBoolean("reverse",c.reverse);putInt("start",c.start)
    }}},
    restore=restore@{b->
        val stamp=b.getString("stamp")?:return@restore null
        val key=b.getString("key")?:return@restore null
        val id=b.getInt("id")
        val start=b.getInt("start",-1)
        val score=if(b.containsKey("score"))b.getDouble("score") else null
        if(id<=0||start<0||!b.containsKey("reverse")||
            (score!=null && score !in -1.0..1.0)||
            !(key.startsWith("filename:")&&score==null || key.startsWith("image:")&&score!=null))
            return@restore null
        NexusVisualCursor(stamp,key,id,score,b.getBoolean("reverse"),start)
    })

private data class VisualOriginal(val uri:Uri,val device:NexusObservedDeviceImage?=null){
    fun open(activity:Activity,item:NexusVisualItem){
        if(device==null){
            check(NexusFileOpen.openNative(activity,uri,item.mime,item.name,-1L))
            return
        }
        check(item.mime.startsWith("image/",ignoreCase=true))
        // Same viewer contract as the device-folder grid. Preserve the
        // observation over the gap between SHA verification and decode.
        activity.startActivity(Intent(activity,NexusImageViewerActivity::class.java)
            .setDataAndType(uri,item.mime).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            .putExtra("title",item.name).putExtra("observed_bytes",device.bytes)
            .putExtra("observed_modified",device.modified))
    }
}

/** A similarity score belongs to the analysed bytes. A gallery label, the
 * presence of an old thumbnail or a path match cannot authorize a new copy. */
private fun verifiedVisualUri(context:Context,item:NexusVisualItem,use:NexusVisualSourceUse):VisualOriginal {
    val source=item.source
    check(StandaloneRuntime.nexusRatingSource(item.id)==source)
    val uri=Uri.parse(source.uri)
    check(uri.scheme=="content")
    val selectedUri=when(uri.authority){
        context.packageName+".library" -> {
            check(source.account==null && NexusLibraryProvider.selectedOriginal(context,uri).sha256==source.sha256)
            VisualOriginal(uri)
        }
        FgTeraboxDocumentsProvider.AUTHORITY -> {
            val selected=FgTeraboxDocumentsProvider.scopedFile(uri)
            val account=checkNotNull(source.account)
            val id=checkNotNull(source.remoteId)
            val checksum=checkNotNull(source.checksum).lowercase(Locale.ROOT)
            check(account==selected.scope && source.path==selected.path && source.bytes==selected.size)
            val client=FgTeraboxClient.forScope(context,account)
            client.requireScope(account)
            check(StandaloneRuntime.nexusArtworkCatalogStore().matchesVerifiedBoundOriginal(
                item.id,source.uri,account,selected.path,id,selected.size,checksum))
            // Catalog intake deliberately stores a stable path URI. Never
            // let preview lookup or the deferred viewer pick a newer object
            // there after this descriptor and score have been selected.
            val version=FgTeraboxDocumentsProvider.revisionForUri(uri)
            check(version==null||version.matchesChecksum(checksum))
            val key=NexusCloudPreviewKey.select(selected.path,version,
                selected.size,selected.size,source.modified?:0L,id.toString())
            val indexed=key.modified.takeIf{it>0L}?.let{FgCloudRevision.Selection(selected.path,id,key.size,it,checksum)}
            val revision=use.cloudRevision(indexed){
                val bound=NexusViewerOriginalPin().bind(account,selected.path,selected.size,indexed,
                    client.selectedFileDetails(selected.path))
                client.requireScope(account)
                bound.requireRetained(account,selected.path,id,selected.size,checksum)
                bound.revision
            }
            VisualOriginal(FgTeraboxDocumentsProvider.uriForAccountSelection(account,
                FgCloudRevision.Selection(selected.path,id,revision.size,revision.modified,checksum)))
        }
        else -> {
            check(source.account==null)
            val observed=checkNotNull(NexusDeviceRevision.observe(context,uri))
            val listed=NexusObservedDeviceImage(source.bytes?:-1L,source.modified?:0L)
            check(listed.matches(observed.size(),observed.modified()))
            use.verifyLocalOriginal {
                val digest=NexusLocalRatingSource.digest(observed.revision(uri),
                    { NexusDeviceRevision.read(context,uri) }) { context.contentResolver.openInputStream(uri) }
                check(source.sha256==digest && observed==NexusDeviceRevision.observe(context,uri))
            }
            VisualOriginal(uri,NexusObservedDeviceImage(observed.size()?:listed.bytes,observed.modified()?:listed.modified))
        }
    }
    check(StandaloneRuntime.nexusRatingSource(item.id)==source)
    return selectedUri
}

@Composable private fun VisualArt(item:NexusVisualItem,modifier:Modifier) {
    val app=LocalContext.current.applicationContext
    var retry by remember(item.source){mutableIntStateOf(0)}
    var unavailable by remember(item.source,retry){mutableStateOf(false)}
    val image by key(item.source,retry){ produceState<Bitmap?>(null) {
        try {
            val original=runInterruptible(Dispatchers.IO){verifiedVisualUri(app,item,NexusVisualSourceUse.Preview)}
            val thumbnail=NexusMediaPreviews.thumbnailOnly(app,original.uri)
            if(thumbnail!=null)runInterruptible(Dispatchers.IO){check(original==verifiedVisualUri(app,item,NexusVisualSourceUse.Preview))}
            value=thumbnail; unavailable=thumbnail==null
        }catch(e:CancellationException){throw e}
        catch(_:Exception){unavailable=true}
        catch(_:OutOfMemoryError){unavailable=true}
    } }
    Box(modifier,contentAlignment=Alignment.Center){
        val bitmap=image
        when{
            bitmap!=null->Image(bitmap.asImageBitmap(),item.name,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
            unavailable->TextButton(onClick={retry++}){Text("Retry preview")}
            else->CircularProgressIndicator(Modifier.size(22.dp),strokeWidth=2.dp)
        }
    }
}

/** One picker and one result path for Library search and image details. */
@Composable internal fun NexusVisualComparison(
    original:Int?=null, source:StandaloneRuntime.NexusRatingSource?=null, initialName:String=""
){
    val context=LocalContext.current
    val app=context.applicationContext
    val activity=remember(context) {
        generateSequence(context){(it as? android.content.ContextWrapper)?.baseContext}
            .filterIsInstance<Activity>().firstOrNull()
    }
    val focus=LocalFocusManager.current
    val scope=rememberCoroutineScope()
    val lifecycle=(activity as? LifecycleOwner)?.lifecycle?:LocalLifecycleOwner.current.lifecycle
    var started by remember(lifecycle){mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED))}
    var foreground by remember(lifecycle){mutableIntStateOf(0)}
    var typed by rememberSaveable{mutableStateOf(initialName)}
    var filename by rememberSaveable{mutableStateOf(initialName)}
    var reference by rememberSaveable{mutableStateOf(original)}
    var expected by rememberSaveable{mutableStateOf(
        if(original!=null && source!=null)NexusVisualSelection.witness(original,source) else null)}
    var pickerCursor by rememberSaveable(stateSaver=visualCursorSaver){mutableStateOf<NexusVisualCursor?>(null)}
    var rankingCursor by rememberSaveable(stateSaver=visualCursorSaver){mutableStateOf<NexusVisualCursor?>(null)}
    // Keep both scroll positions even while one pane, or its loading state,
    // is not composed. A different page or reference starts at its own edge.
    val pickerGrid=key("picker",filename,pickerCursor?.start){rememberLazyGridState()}
    val rankedGrid=key("ranked",reference,rankingCursor?.start){rememberLazyGridState()}
    var retry by remember{mutableIntStateOf(0)}
    val cursor=if(reference==null)pickerCursor else rankingCursor
    var cached by remember(reference,expected,filename,cursor,retry){mutableStateOf<NexusVisualPage?>(null)}
    var page by remember(reference,expected,filename,cursor,retry,started,foreground){mutableStateOf<NexusVisualPage?>(null)}
    var problem by remember(reference,expected,filename,cursor,retry,started,foreground){mutableStateOf<String?>(null)}
    var opening by remember{mutableStateOf<Int?>(null)}
    var openWork by remember{mutableStateOf<Job?>(null)}
    fun cancelOpening(){
        val pending=openWork
        openWork=null;opening=null
        pending?.cancel()
    }
    DisposableEffect(lifecycle){
        val observer=LifecycleEventObserver{_,event->
            if(event==Lifecycle.Event.ON_RESUME)started=true
            if(event==Lifecycle.Event.ON_PAUSE){
                started=false;foreground++
                cancelOpening()
            }
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer);cancelOpening()}
    }
    fun backToPicker(){
        cancelOpening()
        reference=null;expected=null;rankingCursor=null
    }
    BackHandler(original==null && reference!=null) { backToPicker() }
    BackHandler(opening!=null){cancelOpening()}
    fun submit(){
        if(opening!=null)return
        focus.clearFocus()
        filename=typed.trim();pickerCursor=null;retry++
    }
    LaunchedEffect(reference,expected,filename,cursor,retry,started,foreground) {
        if(!started)return@LaunchedEffect
        val generation=foreground
        val id=reference
        val search=if(id==null)filename else ""
        val witness=expected
        val previous=cached
        try {
            val result=runInterruptible(Dispatchers.IO) {
                StandaloneRuntime.initialize(app)
                val selected=id?.let{
                    val current=StandaloneRuntime.nexusRatingSource(it)
                    check(current!=null && NexusVisualSelection.witness(it,current)==witness){
                        "The reference changed. Reopen the original to compare it."
                    }
                    current
                }
                // A short trip to the viewer should not rerank the entire
                // catalogue, but a permission or analysis change must do so.
                previous?.takeIf{it.reference?.source==selected && StandaloneRuntime.nexusVisualPageCurrent(it)}
                    ?: StandaloneRuntime.nexusVisualPage(id,search,cursor,selected)
            }
            if(started && foreground==generation){cached=result;page=result}
        }catch(e:CancellationException){throw e}
        catch(_:InterruptedException){throw CancellationException("Visual search cancelled")}
        catch(e:Exception){problem=e.message?.take(150)?:"The visual index is unavailable."}
    }
    fun choose(item:NexusVisualItem,result:NexusVisualPage){
        if(!started||opening!=null||page!==result)return
        val compare=reference==null
        opening=item.id;problem=null
        val job=scope.launch(start=CoroutineStart.LAZY){
            try{
                val verified=runInterruptible(Dispatchers.IO){
                    check(StandaloneRuntime.nexusVisualPageCurrent(result))
                    val use=if(compare)NexusVisualSourceUse.Reference else NexusVisualSourceUse.Open
                    verifiedVisualUri(app,item,use).also{
                        check(StandaloneRuntime.nexusVisualPageCurrent(result))
                    }
                }
                ensureActive()
                if(openWork!==coroutineContext[Job] || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED) ||
                    activity?.isDestroyed==true || activity?.isFinishing==true)return@launch
                if(compare){
                    expected=NexusVisualSelection.witness(item.id,item.source)
                    reference=item.id;rankingCursor=null
                }else verified.open(requireNotNull(activity),item)
            }catch(e:CancellationException){throw e}
            catch(e:NexusVisualSourceUse.ReferenceUnavailable){problem=e.message}
            catch(_:Exception){problem="The artwork or its access changed. Reconnect or refresh the catalogue."}
            finally{if(openWork===coroutineContext[Job]){opening=null;openWork=null}}
        }
        openWork=job
        job.start()
    }
    Column(Modifier.fillMaxSize().padding(horizontal=8.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        if(reference==null){
            OutlinedTextField(value=typed,onValueChange={typed=it.take(180)},singleLine=true,enabled=opening==null,
                modifier=Modifier.fillMaxWidth(),label={Text("Find an analysed image by name")},
                keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
                keyboardActions=KeyboardActions(onSearch={submit()}),
                trailingIcon={TextButton(onClick={submit()},enabled=opening==null){Text("Find")}})
            Text("Choose an image to compare its saved appearance analysis. Opening an original is separate.",
                style=MaterialTheme.typography.bodySmall)
        } else if(original==null)TextButton(onClick={backToPicker()},enabled=opening==null){Text("Choose another image")}
        val result=page
        if(problem!=null){
            Text(problem.orEmpty(),color=MaterialTheme.colorScheme.error)
            TextButton(onClick={pickerCursor=null;rankingCursor=null;retry++}) { Text("Refresh index") }
        }
        if(result==null){
            if(problem==null)LinearProgressIndicator(Modifier.fillMaxWidth())
            return@Column
        }
        result.reference?.let { chosen ->
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                VisualArt(chosen,Modifier.size(64.dp))
                Column(Modifier.weight(1f)){
                    Text(chosen.name,maxLines=2,overflow=TextOverflow.Ellipsis)
                    Text(result.compared.toString()+if(result.basis=="fingerprint")" close visual variants" else " comparable images",
                        style=MaterialTheme.typography.bodySmall)
                    if(result.basis=="fingerprint")Text("Pixel fingerprint comparison. Broader recognition is still pending.",
                        style=MaterialTheme.typography.bodySmall)
                }
            }
        }
        if(result.items.isEmpty()){
            Text(when {
                result.reference!=null&&result.basis=="fingerprint"->"No other verified image has a close pixel fingerprint."
                result.reference!=null->"No other available image has compatible saved appearance analysis."
                filename.isNotBlank()->"No analysed filename matches. Clear the name to browse."
                else->"No eligible descriptors yet. Automation will prepare the originals."
            })
        } else {
            key(result.first,reference,filename){
                LazyVerticalGrid(columns=GridCells.Adaptive(134.dp),modifier=Modifier.weight(1f),
                    state=if(reference==null)pickerGrid else rankedGrid,
                    verticalArrangement=Arrangement.spacedBy(10.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    items(result.items,key={it.id}){item->
                        Column(Modifier.fillMaxWidth().clickable(enabled=opening==null) {
                            choose(item,result)
                        }){
                            VisualArt(item,Modifier.fillMaxWidth().aspectRatio(1f))
                            Text(item.name,maxLines=2,overflow=TextOverflow.Ellipsis,style=MaterialTheme.typography.bodyMedium)
                            item.score?.let{Text(String.format(Locale.ROOT,"%.3f",it),style=MaterialTheme.typography.labelMedium)}
                            if(opening==item.id)LinearProgressIndicator(Modifier.fillMaxWidth())
                        }
                    }
                }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                fun turn(next:NexusVisualCursor?){if(reference==null)pickerCursor=next else rankingCursor=next}
                TextButton(enabled=result.previous!=null&&opening==null,onClick={turn(result.previous)}){Text("Previous")}
                Text((result.first+1).toString()+"–"+(result.first+result.items.size))
                TextButton(enabled=result.next!=null&&opening==null,onClick={turn(result.next)}){Text("Next")}
            }
        }
    }
}
