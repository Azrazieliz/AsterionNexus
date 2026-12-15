package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.net.Uri
import android.view.ViewGroup
import androidx.activity.ComponentDialog
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.Image
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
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
import com.ailm.android.runtime.NexusVisualCursor
import com.ailm.android.runtime.NexusVisualItem
import com.ailm.android.runtime.NexusVisualPage
import com.ailm.android.runtime.StandaloneRuntime
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.util.Locale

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

/** A similarity score belongs to the analysed bytes. A gallery label, the
 * presence of an old thumbnail or a path match cannot authorize a new copy. */
private fun verifiedVisualUri(context:Context,item:NexusVisualItem,open:Boolean):Uri {
    val source=item.source
    check(StandaloneRuntime.nexusRatingSource(item.id)==source)
    val uri=Uri.parse(source.uri)
    check(uri.scheme=="content")
    val selectedUri=when(uri.authority){
        context.packageName+".library" -> {
            check(source.account==null && NexusLibraryProvider.selectedOriginal(context,uri).sha256==source.sha256)
            uri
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
            val key=NexusCloudPreviewKey.select(selected.path,FgTeraboxDocumentsProvider.revisionForUri(uri),
                selected.size,selected.size,source.modified?:0L,id.toString())
            val indexed=key.modified.takeIf{it>0L}?.let{FgCloudRevision.Selection(selected.path,id,key.size,it)}
            val revision=if(open || indexed==null){
                val bound=NexusViewerOriginalPin().bind(account,selected.path,selected.size,indexed,
                    client.fileDetails(selected.path))
                client.requireScope(account)
                bound.requireRetained(account,selected.path,id,selected.size,checksum)
                bound.revision
            }else indexed
            FgTeraboxDocumentsProvider.uriForAccountVersion(account,selected.path,revision.size,
                revision.objectId.toString(),revision.modified)
        }
        else -> {
            check(source.account==null)
            val observed=NexusDeviceRevision.observe(context,uri)
            if(observed?.size()!=null && source.bytes!=null)check(source.bytes==observed.size())
            val modified=source.modified
            if(observed?.modified()!=null && modified!=null && modified>0)check(modified==observed.modified())
            if(open) {
                val digest=NexusLocalRatingSource.digest(observed?.revision(uri),
                    { NexusDeviceRevision.read(context,uri) }) { context.contentResolver.openInputStream(uri) }
                check(source.sha256==digest && observed==NexusDeviceRevision.observe(context,uri))
            }
            uri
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
            val uri=runInterruptible(Dispatchers.IO){verifiedVisualUri(app,item,false)}
            val thumbnail=NexusMediaPreviews.thumbnailOnly(app,uri)
            if(thumbnail!=null)runInterruptible(Dispatchers.IO){check(uri==verifiedVisualUri(app,item,false))}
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
    var typed by remember{mutableStateOf(initialName)}
    var filename by remember{mutableStateOf(initialName)}
    var reference by remember{mutableStateOf(original)}
    var expected by remember{mutableStateOf(source)}
    var pickerCursor by remember{mutableStateOf<NexusVisualCursor?>(null)}
    var rankingCursor by remember{mutableStateOf<NexusVisualCursor?>(null)}
    var retry by remember{mutableIntStateOf(0)}
    val cursor=if(reference==null)pickerCursor else rankingCursor
    var page by remember(reference,filename,cursor,retry){mutableStateOf<NexusVisualPage?>(null)}
    var problem by remember(reference,filename,cursor,retry){mutableStateOf<String?>(null)}
    var opening by remember{mutableStateOf<Int?>(null)}
    fun backToPicker(){
        reference=null;expected=null;rankingCursor=null
    }
    BackHandler(original==null && reference!=null) { backToPicker() }
    fun submit(){
        focus.clearFocus()
        filename=typed.trim();pickerCursor=null;retry++
    }
    LaunchedEffect(reference,filename,cursor,retry) {
        val id=reference
        val search=if(id==null)filename else ""
        val selected=expected
        try {
            page=runInterruptible(Dispatchers.IO) {
                StandaloneRuntime.initialize(app)
                StandaloneRuntime.nexusVisualPage(id,search,cursor,selected)
            }
        }catch(e:CancellationException){throw e}
        catch(_:InterruptedException){throw CancellationException("Visual search cancelled")}
        catch(e:Exception){problem=e.message?.take(150)?:"The visual index is unavailable."}
    }
    Column(Modifier.fillMaxSize().padding(horizontal=8.dp),verticalArrangement=Arrangement.spacedBy(6.dp)){
        if(reference==null){
            OutlinedTextField(value=typed,onValueChange={typed=it.take(180)},singleLine=true,enabled=opening==null,
                modifier=Modifier.fillMaxWidth(),label={Text("Find an analysed image by name")},
                keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
                keyboardActions=KeyboardActions(onSearch={submit()}),
                trailingIcon={TextButton(onClick={submit()},enabled=opening==null){Text("Find")}})
            Text("Choose an image to compare whole-image features, not descriptions or exact duplicates.",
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
                    Text(result.compared.toString()+" compatible images · cosine score",
                        style=MaterialTheme.typography.bodySmall)
                }
            }
        }
        if(result.items.isEmpty()){
            Text(when {
                result.reference!=null->"No other authorised image has a descriptor from the same encoder."
                filename.isNotBlank()->"No analysed filename matches. Clear the name to browse."
                else->"No eligible descriptors yet. Open an image and choose Analyse artwork first."
            })
        } else {
            key(result.first,reference,filename){
                LazyVerticalGrid(columns=GridCells.Adaptive(134.dp),modifier=Modifier.weight(1f),
                    verticalArrangement=Arrangement.spacedBy(10.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                    items(result.items,key={it.id}){item->
                        Column(Modifier.fillMaxWidth().clickable(enabled=opening==null) {
                            val compare=reference==null
                            opening=item.id;problem=null
                            scope.launch{
                                try{
                                    val uri=runInterruptible(Dispatchers.IO){verifiedVisualUri(app,item,true)}
                                    if(compare){expected=item.source;reference=item.id;rankingCursor=null}
                                    else check(NexusFileOpen.openNative(requireNotNull(activity),uri,item.mime,item.name,-1L))
                                }catch(e:CancellationException){throw e}
                                catch(_:Exception){problem="The original changed or access was lost. Reconnect or refresh the catalogue."}
                                finally{opening=null}
                            }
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
