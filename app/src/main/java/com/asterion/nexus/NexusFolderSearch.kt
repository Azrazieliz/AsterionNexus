package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runInterruptible
import com.openlocal.office.core.ReaderCovers
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.FgTeraboxSearchIndex
import kotlinx.coroutines.delay
import org.json.JSONArray
import org.json.JSONObject

internal data class FolderMatch(
    val account: FgTeraboxClient.Account,
    val path: String,
    val name: String,
    val mime: String,
    val size: Long,
    val directory: Boolean,
    val modified: Long,
    val objectId: String,
    val parent: String,
    val page: Int
) {
    val key get() = account.scope + ":" + path
    val version get() = key + ":" + objectId + ":" + size + ":" + modified
    val uri get() = FgTeraboxDocumentsProvider.uriForAccount(account.scope,path,size)
    val book get() = !directory&&NexusFolderPolicy.visible("Books",path,mime,false)
}

private class ScopedFolderSearch(
    context: Context,
    val account: FgTeraboxClient.Account,
    private val category: String
) : FgTeraboxSearchIndex.Listener, AutoCloseable {
    private val main = Handler(Looper.getMainLooper())
    private var closed = false
    private val client = FgTeraboxClient.forScope(context, account.scope)
    private val index = FgTeraboxSearchIndex(context, client, account.scope, this)
    private var term = ""
    private var generation = 0
    private var next = 0
    private var observedCount = -1L
    private var catalogueGeneration = 0
    var catalogueChanged by mutableStateOf(false)
        private set
    private var refreshPending = false
    private var emptyPages = 0
    private var lastRefreshMs = 0L
    var loading by mutableStateOf(true)
        private set
    var building by mutableStateOf(false)
        private set
    var hasMore by mutableStateOf(false)
        private set
    var unavailable by mutableStateOf(false)
        private set
    var rows by mutableStateOf<List<FolderMatch>>(emptyList())
        private set

    fun search(value: String) {
        if (value != term) rows = emptyList()
        term = value
        next = 0
        hasMore = false
        catalogueChanged = false
        emptyPages = 0
        refreshPending = false
        unavailable = false
        request(0)
    }

    private fun request(offset: Int) {
        loading = true
        if (offset == 0) lastRefreshMs = android.os.SystemClock.elapsedRealtime()
        val indexedKind=when(category){
            "Videos"->"nexus_video"
            "Gallery","Images"->"nexus_image"
            "Audio"->"nexus_audio"
            else->"all"
        }
        index.search(term, indexedKind, offset, ++generation)
    }

    fun more() {
        if (catalogueChanged && !loading) search(term)
        else if (hasMore && !loading) request(next)
    }

    fun refreshCatalogue() {
        index.ensure(true)
        search(term)
    }

    override fun onSearch(response: String) {
        val result = runCatching { JSONObject(response) }.getOrNull() ?: return
        main.post {
            if (closed || result.optInt("token") != generation || result.optString("scope") != account.scope) return@post
            loading = false
            // A query exception is not evidence that the background scan
            // finished. Preserve the last known catalogue state.
            if (result.has("building")) building = result.optBoolean("building")
            observedCount = result.optLong("indexed", observedCount)
            unavailable = result.optString("error").isNotBlank()
            val items = result.optJSONArray("items") ?: JSONArray()
            val incoming = buildList {
                for (i in 0 until items.length()) {
                    val item = items.optJSONObject(i) ?: continue
                    val path = item.optString("path")
                    val name = item.optString("name")
                    val folder = item.optBoolean("folder")
                    val mime = FgTeraboxClient.mime(name)
                    val size = item.optLong("size", -1)
                    if (!path.startsWith("/") || (!folder && size < 0)) continue
                    if (NexusFolderPolicy.visible(category, path, mime, folder))
                        add(FolderMatch(account,path,name,mime,size,folder,item.optLong("modified",0L),
                            item.optString("fs_id",""),item.optString("searchPath",path.substringBeforeLast('/').ifEmpty{"/"}),
                            item.optInt("listingPage",-1)))
                }
            }
            if (unavailable && !result.has("hasMore")) {
                // A failed query must not erase usable results. If the
                // scanner failed but this query succeeded, the active snapshot
                // is still usable and must be displayed with the warning.
                refreshPending = false
                return@post
            }
            val page = result.optInt("offset")
            val revision = result.optInt("generation")
            if (page > 0 && catalogueGeneration != revision) {
                catalogueChanged = false
                next = 0
                emptyPages = 0
                request(0)
                return@post
            }
            if (page == 0) {
                catalogueGeneration = revision
                catalogueChanged = false
            }
            rows = if (page == 0) incoming.distinctBy { it.key } else (rows + incoming).distinctBy { it.key }
            next = page + items.length()
            hasMore = result.optBoolean("hasMore") && items.length() > 0
            // A filtered provider page can contain no visible rows even when
            // later pages match. Advance bounded empty pages without user taps.
            if (incoming.isEmpty() && hasMore && emptyPages < 4 && !unavailable) {
                emptyPages++
                request(next)
            } else {
                emptyPages = 0
                if (refreshPending && next <= 96) {
                    refreshPending = false
                    request(0)
                }
            }
        }
    }

    override fun onProgress(response: String) {
        val status = runCatching { JSONObject(response) }.getOrNull() ?: return
        main.post {
            if (closed || status.optString("scope") != account.scope) return@post
            val problem = status.optString("error").isNotBlank()
            val state = status.optBoolean("building")
            val count = status.optLong("indexed", observedCount)
            val changed = building != state || observedCount != count
            building = state
            observedCount = count
            unavailable = problem
            val revision = status.optInt("generation")
            if (revision > 0 && catalogueGeneration > 0 &&
                revision != catalogueGeneration && next > 96) catalogueChanged = true
            if (changed && term.isNotBlank() && !problem && next <= 96) {
                val now = android.os.SystemClock.elapsedRealtime()
                // Progress events must not supersede each in-flight search token.
                // Coalesce updates while querying and refresh at build completion.
                if (loading) {
                    if (!state || now - lastRefreshMs >= 3000L) refreshPending = true
                } else if (!state || now - lastRefreshMs >= 3000L) request(0)
            }
        }
    }

    override fun close() {
        closed = true
        index.close()
    }
}

@Composable
internal fun NexusFolderSearch(
    accounts: List<FgTeraboxClient.Account>,
    category: String,
    query: String,
    knownMatches:List<FolderMatch> = emptyList(),
    onBackToFolder: () -> Unit,
    onFolder: (String, String) -> Unit,
    onOpen: (android.net.Uri, String, String, Int) -> Unit
) {
    val context = LocalContext.current
    val scopes = accounts.map { it.scope }
    val searches = remember(context, scopes, category) {
        accounts.mapNotNull { account ->
            runCatching { ScopedFolderSearch(context, account, category) }.getOrNull()
        }
    }
    DisposableEffect(searches) { onDispose { searches.forEach(ScopedFolderSearch::close) } }
    LaunchedEffect(searches, query) {
        delay(240)
        searches.forEach { it.search(query.trim()) }
    }
    val results = (knownMatches+searches.flatMap { it.rows }).distinctBy{it.key}
        .filter{com.openlocal.office.core.FgFilenameSearch.rank(it.name,query)>=0}
        .sortedWith(compareBy<FolderMatch>{com.openlocal.office.core.FgFilenameSearch.rank(it.name,query)}
            .thenBy{it.name.lowercase(java.util.Locale.ROOT)}.thenBy{it.key})
    val building = searches.any { it.building }
    val indexing = searches.any { it.building && !it.unavailable }
    val searching = searches.any { it.loading }
    val failed = searches.size != accounts.size || searches.any { it.unavailable }
    var options by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()){
    Column(Modifier.fillMaxSize().padding(horizontal = 4.dp)) {
        if (indexing || searching) {
            LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            Text(if(indexing)"Searching available files · cloud catalogue still indexing"
                else "Searching library",color=NexusVisual.muted,
                style=MaterialTheme.typography.bodySmall,modifier=Modifier.padding(8.dp))
        }
        if(accounts.isEmpty())Text("No connected account in this search scope",
            color=NexusVisual.muted,modifier=Modifier.padding(12.dp))
        if (failed) Text(
            if (results.isEmpty()) "Search coverage incomplete · some accounts are unavailable"
            else "Showing available results · some accounts are unavailable",
            color = NexusVisual.muted, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(8.dp))
        if (failed && !searching) TextButton(onClick = {
            searches.filter { it.unavailable }.forEach(ScopedFolderSearch::refreshCatalogue)
        }, enabled = searches.any { it.unavailable }) { Text("Retry unavailable accounts") }
        if (accounts.isNotEmpty() && results.isEmpty() && !searching && !building && !failed && searches.none { it.hasMore }) {
            Text("No matching files", color = NexusVisual.muted, modifier = Modifier.padding(12.dp))
        }
        val more:@Composable ()->Unit={
            if(searches.any{it.hasMore&&!it.loading})TextButton(onClick={searches.forEach(ScopedFolderSearch::more)}){
                Text("Load more results")
            }
            Spacer(Modifier.height(64.dp))
        }
        fun open(match:FolderMatch){
            if(match.directory)onFolder(match.path,match.account.scope)
            else onOpen(match.uri,match.mime,match.name,-1)
        }
        val onVisible:(Int)->Unit={position->
            if(position>=0&&position>=results.size-6)searches.filter{it.hasMore&&!it.loading}.forEach(ScopedFolderSearch::more)
        }
        if(category=="Videos"&&results.none{it.directory}){
            NexusTwoColumnVideoGrid(results,Modifier.weight(1f),keyOf={it.version},onVisible=onVisible,footer=more){match,_->
                NexusVideoTile(match.name,searchPreview(match),false,{open(match)},{
                    (context as? android.app.Activity)?.let{NexusFileDetails.show(it,match.uri,match.mime,match.name)}?:open(match)
                })
            }
        }else if(category=="Images"&&results.none{it.directory}){
            var density by remember{mutableIntStateOf(3)}
            NexusAdaptiveGallery(results,density,{density=it},Modifier.weight(1f),keyOf={it.version},
                onVisible=onVisible,footer=more){match,cell,ratio->
                val preview=searchPreview(match)
                preview?.let{bitmap->SideEffect{ratio(bitmap.width.toFloat()/bitmap.height)}}
                Box(cell.background(NexusVisual.imageBackdrop).clickable{open(match)},contentAlignment=Alignment.Center){
                    if(preview!=null)Image(preview.asImageBitmap(),match.name,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                    else Text(match.name,color=NexusVisual.muted,maxLines=2,modifier=Modifier.padding(6.dp))
                }
            }
        }else{
            LazyVerticalGrid(columns=GridCells.Fixed(2),modifier=Modifier.weight(1f),
                contentPadding=PaddingValues(5.dp),horizontalArrangement=Arrangement.spacedBy(5.dp),
                verticalArrangement=Arrangement.spacedBy(5.dp)){
                items(results,key={it.version}){match->
                    val preview=searchPreview(match)
                    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                        .background(NexusVisual.panel).clickable{open(match)}){
                        // Reserve the same cover/video geometry before and
                        // after asynchronous arrival. Do not resize a row
                        // merely because a cover has become available.
                        val fixedRatio=when {
                            match.book -> .70f
                            !match.directory&&match.mime.startsWith("video/") -> 16f/9f
                            else -> null
                        }
                        val hasPreviewArea=fixedRatio!=null||preview!=null
                        if(hasPreviewArea)Box(Modifier.fillMaxWidth().aspectRatio(
                            fixedRatio ?: (preview!!.width.toFloat()/preview.height.coerceAtLeast(1)).coerceIn(.35f,3.8f)),
                            contentAlignment=Alignment.Center){
                            if(preview!=null)Image(preview.asImageBitmap(),match.name,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                            else Text(if(match.book)"Cover not ready" else "Preview not ready",
                                color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall,
                                modifier=Modifier.padding(8.dp))
                        }
                        Row(Modifier.fillMaxWidth().padding(10.dp),verticalAlignment=Alignment.CenterVertically){
                            if(!hasPreviewArea)NexusMediaGlyph(if(match.directory)"folder" else "file",
                                NexusVisual.muted,Modifier.size(24.dp))
                            Column(Modifier.weight(1f).padding(start=if(!hasPreviewArea)8.dp else 0.dp)){
                                Text(match.name,color=NexusVisual.text,maxLines=2,overflow=TextOverflow.Ellipsis)
                                Text(match.account.label,color=NexusVisual.muted,style=MaterialTheme.typography.labelSmall,
                                    maxLines=1,overflow=TextOverflow.Ellipsis)
                            }
                        }
                    }
                }
                item(span={GridItemSpan(maxLineSpan)}){Column{more()}}
            }
        }
    }
    NexusFloatingPill(Modifier.align(Alignment.BottomStart).padding(6.dp)){
        NexusFloatingAction("Folder","Return to current folder",onBackToFolder)
        Box{
            NexusFloatingAction("More","Catalogue search options"){options=true}
            androidx.compose.material3.DropdownMenu(expanded=options,onDismissRequest={options=false}){
                if(searches.any{it.catalogueChanged})androidx.compose.material3.DropdownMenuItem(
                    text={Text("Update results")},onClick={options=false;searches.forEach{it.search(query.trim())}})
                androidx.compose.material3.DropdownMenuItem(text={Text(if(failed)"Retry" else "Refresh catalogue")},
                    enabled=!searching&&(!building||failed),onClick={options=false;searches.forEach(ScopedFolderSearch::refreshCatalogue)})
            }
        }
    }
    }
}


/** Search results use the same exact source revision as folder browsing. */
@Composable
private fun searchPreview(match:FolderMatch):Bitmap?{
    if(match.directory||(!match.book&&!match.mime.startsWith("image/")&&!match.mime.startsWith("video/")))return null
    val context=LocalContext.current.applicationContext
    val warm=remember(match.version){
        NexusMediaPreviews.cachedCloud(context,match.account.scope,match.path,match.size,
            match.modified,match.objectId,match.book)
    }
    val preview by key(match.version){produceState<Bitmap?>(warm,match.version){
        if(match.book){
            if(warm==null)value=try{
                runInterruptible(Dispatchers.IO){
                    ReaderCovers.load(context,match.uri,match.name,match.size,match.modified,match.objectId)
                }
            }catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){null}
            catch(_:OutOfMemoryError){null}
        }else{
            NexusMediaPreviews.progressive(context,match.uri,match.version,match.size,match.modified,
                match.parent,match.page,match.objectId,warm){value=it}
        }
    }}
    return preview
}
