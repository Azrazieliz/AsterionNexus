package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.graphics.Bitmap
import android.net.Uri
import android.os.Bundle
import android.os.CancellationSignal
import android.view.ViewGroup
import androidx.activity.ComponentDialog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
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
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.ailm.android.runtime.NexusVisualCursor
import com.ailm.android.runtime.NexusVisualFilters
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
                        verifiedVisualUri(activity.applicationContext,item,true)
                    }
                    check(dialog.isShowing&&!activity.isDestroyed&&!activity.isFinishing)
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
        setContent {
            NexusSkin {
                Surface(Modifier.fillMaxSize().safeDrawingPadding()) {
                    Column(Modifier.padding(12.dp)) {
                        Row(verticalAlignment=Alignment.CenterVertically) {
                            Text("Similar artwork",Modifier.weight(1f),style=MaterialTheme.typography.titleLarge)
                            TextButton(onClick={dialog.dismiss()}) { Text("Close") }
                        }
                        NexusVisualComparison(id,source)
                    }
                }
            }
        }
    })
    dialog.show()
    dialog.window?.setLayout(ViewGroup.LayoutParams.MATCH_PARENT,ViewGroup.LayoutParams.MATCH_PARENT)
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

private val visualFilterSaver=Saver<NexusVisualFilters,Bundle>(
    save={f->Bundle().apply{
        putString("all",f.required);putString("any",f.alternatives);putString("none",f.excluded)
        putBoolean("one",f.oneSubject);putBoolean("copies",f.hideCopies)
    }},
    restore={b->NexusVisualFilters(b.getString("all").orEmpty(),b.getString("any").orEmpty(),
        b.getString("none").orEmpty(),b.getBoolean("one"),b.getBoolean("copies"))}
)

@Composable private fun VisualResultFilters(
    current:NexusVisualFilters,close:()->Unit,apply:(NexusVisualFilters)->Unit
){
    var draft by rememberSaveable(current,stateSaver=visualFilterSaver){mutableStateOf(current)}
    var rejected by rememberSaveable{mutableStateOf(listOf<String>())}
    val problem=draft.problem()
    @Composable fun field(label:String,value:String,edit:(String)->Unit) {
        OutlinedTextField(value,{text->
            if(text.length>240 || !NexusNavigationFrame.validQuery(text) ||
                !com.azrael.pixivdumpsync.AsterionSearchHub.publicText(text)){
                if(label !in rejected)rejected=rejected+label
            }else{
                rejected=rejected-label
                edit(text)
            }
        },Modifier.fillMaxWidth(),singleLine=true,label={Text(label)},isError=label in rejected)
    }
    AlertDialog(onDismissRequest=close,title={Text("Filter similar artwork")},text={
        Column(Modifier.verticalScroll(rememberScrollState()),verticalArrangement=Arrangement.spacedBy(8.dp)){
            Text("Filter other images before ranking. Separate exact names, aliases or tag IDs with commas.",
                style=MaterialTheme.typography.bodySmall)
            field("Require all",draft.required){draft=draft.copy(required=it)}
            field("Require at least one",draft.alternatives){draft=draft.copy(alternatives=it)}
            field("Exclude recorded matches",draft.excluded){draft=draft.copy(excluded=it)}
            Row(Modifier.fillMaxWidth().clickable{draft=draft.copy(oneSubject=!draft.oneSubject)},
                verticalAlignment=Alignment.CenterVertically){
                Checkbox(checked=draft.oneSubject,onCheckedChange=null,modifier=Modifier.padding(10.dp))
                Text("Match one observed subject")
            }
            Text(if(draft.oneSubject)"Every group applies to the same person. Other people’s tags do not count."
                else "Tags can appear anywhere in the artwork. An unrecorded trait may still be visible.",
                style=MaterialTheme.typography.bodySmall)
            Row(Modifier.fillMaxWidth().clickable{draft=draft.copy(hideCopies=!draft.hideCopies)},
                verticalAlignment=Alignment.CenterVertically){
                Checkbox(checked=draft.hideCopies,onCheckedChange=null,modifier=Modifier.padding(10.dp))
                Text("Hide exact copies of this image")
            }
            Text("Uses the saved fingerprint and file size, not the similarity score. No copies are changed.",
                style=MaterialTheme.typography.bodySmall)
            if(rejected.isNotEmpty())Text("Use up to 240 plain-text characters per group. No link or shortened text was kept.",
                color=MaterialTheme.colorScheme.error)
            else if(problem!=null)Text(problem,color=MaterialTheme.colorScheme.error)
        }
    },confirmButton={TextButton(enabled=problem==null && rejected.isEmpty(),onClick={apply(draft)}){Text("Apply")}},
        dismissButton={Row{
            TextButton(onClick={draft=NexusVisualFilters();rejected=emptyList()}){Text("Reset")}
            TextButton(onClick=close){Text("Cancel")}
        }})
}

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
private fun verifiedVisualUri(context:Context,item:NexusVisualItem,open:Boolean):VisualOriginal {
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
            val revision=if(open || indexed==null){
                val bound=NexusViewerOriginalPin().bind(account,selected.path,selected.size,indexed,
                    client.selectedFileDetails(selected.path))
                client.requireScope(account)
                bound.requireRetained(account,selected.path,id,selected.size,checksum)
                bound.revision
            }else indexed
            VisualOriginal(FgTeraboxDocumentsProvider.uriForAccountSelection(account,
                FgCloudRevision.Selection(selected.path,id,revision.size,revision.modified,checksum)))
        }
        else -> {
            check(source.account==null)
            val observed=checkNotNull(NexusDeviceRevision.observe(context,uri))
            val listed=NexusObservedDeviceImage(source.bytes?:-1L,source.modified?:0L)
            check(listed.matches(observed.size(),observed.modified()))
            if(open) {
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
            val original=runInterruptible(Dispatchers.IO){verifiedVisualUri(app,item,false)}
            val thumbnail=NexusMediaPreviews.thumbnailOnly(app,original.uri)
            if(thumbnail!=null)runInterruptible(Dispatchers.IO){check(original==verifiedVisualUri(app,item,false))}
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
    var started by remember(lifecycle){mutableStateOf(lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))}
    var foreground by remember(lifecycle){mutableIntStateOf(0)}
    var typed by rememberSaveable{mutableStateOf(initialName)}
    var invalidName by rememberSaveable{mutableStateOf(false)}
    var filters by rememberSaveable(stateSaver=visualFilterSaver){mutableStateOf(NexusVisualFilters())}
    var showFilters by rememberSaveable{mutableStateOf(false)}
    var filename by rememberSaveable{mutableStateOf(initialName)}
    var reference by rememberSaveable{mutableStateOf(original)}
    var expected by rememberSaveable{mutableStateOf(
        if(original!=null && source!=null)NexusVisualSelection.witness(original,source) else null)}
    var pickerCursor by rememberSaveable(stateSaver=visualCursorSaver){mutableStateOf<NexusVisualCursor?>(null)}
    var rankingCursor by rememberSaveable(stateSaver=visualCursorSaver){mutableStateOf<NexusVisualCursor?>(null)}
    // Keep both scroll positions even while one pane, or its loading state,
    // is not composed. A different page or reference starts at its own edge.
    val pickerGrid=key("picker",filename,pickerCursor?.start){rememberLazyGridState()}
    val rankedGrid=key("ranked",reference,filters,rankingCursor?.start){rememberLazyGridState()}
    var retry by remember{mutableIntStateOf(0)}
    val cursor=if(reference==null)pickerCursor else rankingCursor
    val applied=if(reference==null)NexusVisualFilters() else filters
    var stopped by rememberSaveable(reference,filename,applied,cursor,retry){mutableStateOf(false)}
    val signal=remember(reference,expected,filename,applied,cursor,retry,started,foreground,stopped){CancellationSignal()}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    var cached by remember(reference,expected,filename,applied,cursor,retry){mutableStateOf<NexusVisualPage?>(null)}
    var page by remember(signal){mutableStateOf<NexusVisualPage?>(null)}
    var problem by remember(signal){mutableStateOf<String?>(null)}
    var opening by remember{mutableStateOf<Int?>(null)}
    var openWork by remember{mutableStateOf<Job?>(null)}
    fun cancelOpening(){
        val pending=openWork
        openWork=null;opening=null
        pending?.cancel()
    }
    DisposableEffect(lifecycle){
        val observer=LifecycleEventObserver{_,event->
            if(event==Lifecycle.Event.ON_START)started=true
            if(event==Lifecycle.Event.ON_STOP){
                started=false;foreground++
                cancelOpening()
            }
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer);cancelOpening()}
    }
    fun backToPicker(){
        reference=null;expected=null;rankingCursor=null
    }
    BackHandler(original==null && reference!=null) { backToPicker() }
    BackHandler(opening!=null){cancelOpening()}
    fun submit(){
        if(invalidName || opening!=null)return
        focus.clearFocus()
        filename=typed.trim();pickerCursor=null;retry++
    }
    if(showFilters && reference!=null)VisualResultFilters(filters,{showFilters=false}){chosen->
        showFilters=false
        if(filters!=chosen){rankingCursor=null;filters=chosen}
    }
    LaunchedEffect(signal) {
        if(!started || stopped)return@LaunchedEffect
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
                    ?: StandaloneRuntime.nexusVisualPage(id,search,cursor,selected,applied,signal)
            }
            if(!signal.isCanceled && started && foreground==generation){cached=result;page=result}
        }catch(e:CancellationException){throw e}
        catch(_:InterruptedException){if(!signal.isCanceled)problem="Visual search interrupted. Refresh to retry."}
        catch(_:android.database.SQLException){if(!signal.isCanceled)problem="The artwork index is unavailable. Refresh to retry."}
        catch(e:Exception){if(!signal.isCanceled)problem=e.message?.take(150)?:"The visual index is unavailable."}
    }
    fun choose(item:NexusVisualItem,result:NexusVisualPage){
        if(!started||opening!=null)return
        val compare=reference==null
        opening=item.id;problem=null
        val job=scope.launch(start=CoroutineStart.LAZY){
            try{
                val verified=runInterruptible(Dispatchers.IO){
                    check(StandaloneRuntime.nexusVisualPageCurrent(result))
                    verifiedVisualUri(app,item,true).also{
                        check(StandaloneRuntime.nexusVisualPageCurrent(result))
                    }
                }
                ensureActive()
                if(!lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED))return@launch
                if(compare){
                    expected=NexusVisualSelection.witness(item.id,item.source)
                    reference=item.id;rankingCursor=null
                }else verified.open(requireNotNull(activity),item)
            }catch(e:CancellationException){throw e}
            catch(_:Exception){problem="The artwork or its access changed. Reconnect or refresh the catalogue."}
            finally{if(openWork===coroutineContext[Job]){opening=null;openWork=null}}
        }
        openWork=job
        job.start()
    }
    Column(Modifier.fillMaxSize().padding(horizontal=8.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        if(reference==null){
            OutlinedTextField(value=typed,onValueChange={
                invalidName=NexusCatalogScope.queryProblem(it)!=null
                if(!invalidName)typed=it
            },isError=invalidName,singleLine=true,enabled=opening==null,
                modifier=Modifier.fillMaxWidth(),label={Text("Find an analysed image by name")},
                keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
                keyboardActions=KeyboardActions(onSearch={submit()}),
                trailingIcon={TextButton(onClick={submit()},enabled=opening==null&&!invalidName){Text("Find")}})
            if(invalidName)Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                Text("Use a plain filename of up to 180 characters. Nothing was shortened.",Modifier.weight(1f),
                    color=MaterialTheme.colorScheme.error)
                TextButton(onClick={typed="";invalidName=false;submit()}){Text("Clear")}
            }
            Text("Choose an image to compare whole-image features, not descriptions or exact duplicates.",
                style=MaterialTheme.typography.bodySmall)
        } else Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()),
            horizontalArrangement=Arrangement.spacedBy(6.dp),verticalAlignment=Alignment.CenterVertically){
            if(original==null)TextButton(onClick={backToPicker()},enabled=opening==null){Text("Choose another image")}
            FilterChip(selected=filters.active,enabled=opening==null,onClick={showFilters=true},
                label={Text(if(filters.active)"Edit result filters" else "Filter results")})
            if(filters.active)TextButton(enabled=opening==null,onClick={filters=NexusVisualFilters();rankingCursor=null}){Text("Clear filters")}
            val selected=page?.reference
            if(selected!=null && activity!=null)TextButton(enabled=opening==null,onClick={
                showNexusExactComparison(activity,selected.id,selected.source)
            }){Text("Review exact copies")}
        }
        val result=page
        if(problem!=null){
            Text(problem.orEmpty(),color=MaterialTheme.colorScheme.error)
            TextButton(onClick={pickerCursor=null;rankingCursor=null;retry++}) { Text("Refresh index") }
        }
        if(result==null){
            if(stopped)TextButton(onClick={stopped=false}){Text("Restart search")}
            else if(problem==null)Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                LinearProgressIndicator(Modifier.weight(1f))
                TextButton(onClick={stopped=true}){Text("Stop")}
            }
            return@Column
        }
        result.reference?.let { chosen ->
            Row(verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.spacedBy(8.dp)){
                VisualArt(chosen,Modifier.size(64.dp))
                Column(Modifier.weight(1f)){
                    Text(chosen.name,maxLines=2,overflow=TextOverflow.Ellipsis)
                    Text(result.compared.toString()+(if(filters.active)" filtered matches" else " compatible images")+" · cosine score",
                        style=MaterialTheme.typography.bodySmall)
                }
            }
        }
        if(result.items.isEmpty()){
            Text(when {
                result.reference!=null && filters.active->"No compatible image matched these filters. Clear filters to compare all."
                result.reference!=null->"No other authorised image has a descriptor from the same encoder."
                filename.isNotBlank()->"No analysed filename matches. Clear the name to browse."
                else->"No eligible descriptors yet. Open an image and choose Analyse artwork first."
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
