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
import kotlinx.coroutines.launch
import com.openlocal.office.core.FgCloudRevision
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

/** Never downgrade a search result to a path + size URI. Complete
 * observations need no extra network lookup. A legacy partial observation
 * may be completed only when the remaining revision evidence still agrees. */
internal object NexusSearchSelection {
    fun pin(path:String,size:Long,objectId:String,modified:Long,observe:()->JSONObject):FgCloudRevision.Selection{
        val expectedId=if(objectId.isBlank()||objectId=="0")null else
            objectId.toLongOrNull()?.takeIf{it>0}?:error("Invalid object identity")
        val expectedTime=FgCloudRevision.canonicalMillis(modified)
        if(expectedId!=null&&expectedTime>0)return FgCloudRevision.Selection(path,expectedId,size,expectedTime)
        check(expectedId!=null||expectedTime>0){"No retained revision. Refresh this source."}
        val row=observe()
        val id=row.optLong("fs_id",-1)
        val time=FgCloudRevision.fromProviderSeconds(row.optLong("server_mtime",0))
        check((expectedId==null||expectedId==id)&&(expectedTime<=0||expectedTime==time)){"Selected revision changed"}
        return FgCloudRevision.Selection(path,id,size,time).also{it.requireDetails(row)}
    }
}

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
    val uri get() = FgTeraboxDocumentsProvider.uriForAccountVersion(account.scope,path,size,objectId,modified)
    fun selectedUri(context:Context):android.net.Uri{
        check(!directory)
        val client=FgTeraboxClient.forScope(context,account.scope)
        client.requireScope(account.scope)
        val pin=NexusSearchSelection.pin(path,size,objectId,modified){client.fileDetails(path)}
        client.requireScope(account.scope)
        return FgTeraboxDocumentsProvider.uriForAccountVersion(account.scope,pin.path,pin.size,pin.objectId.toString(),pin.modified)
    }
    val book get() = !directory&&NexusFolderPolicy.visible("Books",path,mime,false)
}

internal class ScopedFolderSearch(
    context: Context,
    val account: FgTeraboxClient.Account,
    private val category: String,
    private val order:String="Relevance",
    private val filter:NexusFolderMetadataFilter=NexusFolderMetadataFilter()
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
    private var catalogueRevision = -1L
    private var queryFailure by mutableStateOf("")
    private val queryFailed get()=queryFailure.isNotEmpty()
    var observedScope by mutableStateOf<String?>(null)
        private set
    var accessLost by mutableStateOf(false)
        private set
    var blockedPages by mutableLongStateOf(0L)
        private set
    var pendingPages by mutableLongStateOf(0L)
        private set
    private var scannerWarning by mutableStateOf("")
    var coverage by mutableStateOf(BrowseCoverage())
        private set
    private var snapshotRetry=false
    val needsSession get()=!accessLost&&BrowseCoverage.needsSession(scannerWarning)
    val problem get()=queryFailure.ifBlank{
        if(needsSession)"Could not verify this TeraBox session. Retry or sign in separately."
        else scannerWarning
    }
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
        if(closed||!stillAuthorized())return
        snapshotRetry=false
        if (value != term) { rows = emptyList(); observedScope = null }
        term = value
        next = 0
        hasMore = false
        catalogueChanged = false
        emptyPages = 0
        refreshPending = false
        queryFailure=""
        unavailable = false
        request(0)
    }

    private fun request(offset: Int) {
        if(closed||!stillAuthorized())return
        loading = true
        if (offset == 0) lastRefreshMs = android.os.SystemClock.elapsedRealtime()
        val indexedKind=when(category){
            "Videos"->"nexus_video"
            "Gallery","Images"->"nexus_image"
            "Audio"->"nexus_audio"
            else->"all"
        }
        index.search(term, indexedKind, offset, ++generation,order,filter.name,filter.minimum,filter.maximum)
    }

    fun more() {
        if (catalogueChanged && !loading) search(term)
        else if (hasMore && !loading) request(next)
    }

    fun refreshCatalogue() {
        if (closed || !stillAuthorized()) return
        index.ensure(true)
        search(term)
    }

    // The index verifies the binding on its worker. Recheck at publication:
    // account removal can race a response already queued on the main looper.
    fun recheckAccess():Boolean = !closed&&stillAuthorized()

    private fun stillAuthorized():Boolean {
        try {
            client.requireScope(account.scope)
            accessLost=false
            return true
        } catch (_:java.io.IOException) {
            ++generation
            accessLost=true
            observedScope=null
            rows=emptyList()
            next=0
            hasMore=false
            loading=false
            building=false
            catalogueChanged=false
            refreshPending=false
            pendingPages=0L
            blockedPages=0L
            coverage=BrowseCoverage()
            scannerWarning=""
            unavailable=true
            queryFailure="Account changed or disconnected. Check this TeraBox connection."
            return false
        }
    }

    override fun onSearch(response: String) {
        val result = runCatching { JSONObject(response) }.getOrNull() ?: return
        main.post {
            if (closed || result.optInt("token") != generation || result.optString("scope") != account.scope) return@post
            if (!stillAuthorized()) return@post
            loading = false
            // A query exception is not evidence that the background scan
            // finished. Preserve the last known catalogue state.
            coverage=coverage.update(result)
            if(result.optBoolean("catalogue_changed")){
                if(!snapshotRetry){
                    snapshotRetry=true
                    request(0)
                    return@post
                }
                catalogueChanged=true
                hasMore=false
            }
            if (result.has("building")) building = result.optBoolean("building")
            observedCount = result.optLong("indexed", observedCount)
            val validPage=result.has("hasMore")&&result.optJSONArray("items")!=null
            queryFailure=if(validPage)"" else result.optString("error").ifBlank{"Index query failed. Retry this source."}
            if(validPage)scannerWarning=result.optString("error") else observedScope=null
            if(result.has("blocked_pages"))blockedPages=result.optLong("blocked_pages")
            if(result.has("pending_pages"))pendingPages=result.optLong("pending_pages")
            unavailable=queryFailed||(problem.isNotBlank()&&!(blockedPages>0&&problem.contains("folder page(s) awaiting retry")))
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
            if (queryFailed) {
                // A failed query must not erase usable results. If the
                // scanner failed but this query succeeded, the active snapshot
                // is still usable and must be displayed with the warning.
                refreshPending = false
                return@post
            }
            val page = result.optInt("offset")
            val revision = result.optInt("generation")
            val metadataRevision=result.optLong("intake_revision",-1L)
            snapshotRetry=false
            if (page > 0 && (catalogueGeneration != revision||
                    (metadataRevision>=0&&catalogueRevision>=0&&metadataRevision!=catalogueRevision))) {
                catalogueChanged = false
                next = 0
                emptyPages = 0
                request(0)
                return@post
            }
            if (page == 0) {
                catalogueGeneration = revision
                catalogueRevision=metadataRevision
                catalogueChanged = false
            }
            observedScope=account.scope
            rows = if (page == 0) incoming.distinctBy { it.key } else (rows + incoming).distinctBy { it.key }
            next = page + items.length()
            hasMore = result.optBoolean("hasMore") && items.length() > 0
            // A filtered provider page can contain no visible rows even when
            // later pages match. Advance bounded empty pages without user taps.
            if (incoming.isEmpty() && hasMore && emptyPages < 4) {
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
            if (!stillAuthorized()) return@post
            coverage=coverage.update(status)
            scannerWarning=status.optString("error")
            blockedPages=status.optLong("blocked_pages",blockedPages)
            pendingPages=status.optLong("pending_pages",pendingPages)
            val state = status.optBoolean("building")
            val count = status.optLong("indexed", observedCount)
            val revision=status.optInt("generation")
            val metadataRevision=status.optLong("intake_revision",-1L)
            // Scans update the active generation in place, even while building.
            val mutableVisible=status.optInt("active_generation")==revision||!state
            val changed = building != state || revision!=catalogueGeneration ||
                (mutableVisible&&(observedCount!=count||catalogueRevision!=metadataRevision))
            building = state
            observedCount = count
            unavailable=queryFailed||(problem.isNotBlank()&&!(blockedPages>0&&problem.contains("folder page(s) awaiting retry")))
            if (changed && next > 96 && revision > 0 &&
                (revision!=catalogueGeneration||mutableVisible)) catalogueChanged = true
            if (changed && term.isNotBlank() && !queryFailed && next <= 96) {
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
    var reconnect by remember{mutableStateOf<ScopedFolderSearch?>(null)}
    var additional by remember(accounts.map{it.scope}){mutableStateOf(emptyList<FgTeraboxClient.Account>())}
    val selectedAccounts=(accounts+additional).distinctBy{it.scope}
    val scopes=selectedAccounts.map{it.scope}
    val viewPrefs=remember(context){context.getSharedPreferences("nexus_library_search_views",Context.MODE_PRIVATE)}
    var order by androidx.compose.runtime.saveable.rememberSaveable{mutableStateOf(viewPrefs.getString("order","Relevance")?.takeIf{it=="Relevance"||it in NexusFolderViewPolicy.orders.drop(1)}?:"Relevance")}
    var filterName by androidx.compose.runtime.saveable.rememberSaveable{mutableStateOf(viewPrefs.getString("name","").orEmpty())}
    var filterMinimum by androidx.compose.runtime.saveable.rememberSaveable{mutableStateOf(viewPrefs.getString("minimum","").orEmpty())}
    var filterMaximum by androidx.compose.runtime.saveable.rememberSaveable{mutableStateOf(viewPrefs.getString("maximum","").orEmpty())}
    val filter=NexusFolderMetadataFilter(filterName,filterMinimum.toLongOrNull(),filterMaximum.toLongOrNull())
    var filterDialog by remember{mutableStateOf(false)}
    if(filterDialog)NexusFolderMetadataFilterDialog(filter,{filterDialog=false}){value->
        filterName=value.name;filterMinimum=value.minimum?.toString().orEmpty();filterMaximum=value.maximum?.toString().orEmpty()
    }
    LaunchedEffect(order,filter){viewPrefs.edit().putString("order",order).putString("name",filterName)
        .putString("minimum",filterMinimum).putString("maximum",filterMaximum).apply()}
    var connectionRetry by remember(context,scopes,category){mutableIntStateOf(0)}
    val searches = remember(context, scopes, category,connectionRetry,order,filter) {
        selectedAccounts.mapNotNull { account ->
            runCatching { ScopedFolderSearch(context, account, category,order,filter) }.getOrNull()
        }
    }
    DisposableEffect(searches) { onDispose { searches.forEach(ScopedFolderSearch::close) } }
    RecheckBrowseAccess(searches)
    reconnect?.let{selected->
        BrowseReconnect(selected.account,{reconnect=null}){account->
            reconnect=null
            if(account.scope !in scopes)additional=additional+account
            else searches.firstOrNull{it.account.scope==account.scope}?.refreshCatalogue()
        }
    }
    LaunchedEffect(searches, query) {
        delay(240)
        searches.forEach { it.search(query.trim()) }
    }
    val readableScopes=searches.filterNot{it.accessLost}.map{it.account.scope}.toSet()
    val available=((if(order=="Relevance")knownMatches else emptyList())+searches.flatMap { it.rows }).distinctBy{it.key}
        .filter{it.account.scope in readableScopes&&com.openlocal.office.core.FgFilenameSearch.rank(it.name,query)>=0&&filter.accepts(it.name,it.size,it.directory)}
    val globalOrderReady=searches.size==1||searches.all{
        !it.loading&&(!it.building||it.unavailable)&&(!it.hasMore||it.observedScope==null||it.catalogueChanged)
    }
    val results=if(order=="Relevance")available.sortedWith(compareBy<FolderMatch>{com.openlocal.office.core.FgFilenameSearch.rank(it.name,query)}
        .thenBy{it.name.lowercase(java.util.Locale.ROOT)}.thenBy{it.key})
        else if(searches.size==1)available else NexusFolderViewPolicy.ordered(available,order,globalOrderReady,
            {it.name},{it.modified},{it.size},{it.key},{it.directory})
    LaunchedEffect(order,searches.flatMap{listOf(it.loading,it.hasMore,it.rows.size,it.observedScope,it.catalogueChanged)}){
        if(order!="Relevance"&&searches.size>1)searches.filter{it.hasMore&&!it.loading&&it.observedScope==it.account.scope&&!it.catalogueChanged}.forEach(ScopedFolderSearch::more)
    }
    val selectionTasks=key(query,searches){rememberCoroutineScope()}
    val latestRows by rememberUpdatedState(results)
    var opening by remember(query,searches){mutableStateOf(false)}
    var selectionError by remember(query,searches){mutableStateOf("")}
    var failedSelection by remember(query,searches){mutableStateOf<ScopedFolderSearch?>(null)}
    val building = searches.any { it.building }
    val indexing = searches.any { it.building && !it.unavailable }
    val searching = searches.any { it.loading }
    val failed = searches.size != selectedAccounts.size || searches.any { it.unavailable }
    val blocked=searches.sumOf{it.blockedPages}
    val pending=searches.sumOf{it.pendingPages}
    fun retry(){
        if(searches.size!=selectedAccounts.size)connectionRetry++
        else {
            val affected=searches.filter{it.problem.isNotBlank()||it.catalogueChanged||it.blockedPages>0}
            affected.ifEmpty{searches}.forEach(ScopedFolderSearch::refreshCatalogue)
        }
    }
    var options by remember { mutableStateOf(false) }
    Box(Modifier.fillMaxSize()){
    Column(Modifier.fillMaxSize().padding(horizontal = 4.dp)) {
        if(opening)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
        if(selectionError.isNotBlank())Row(verticalAlignment=Alignment.CenterVertically){
            Text(selectionError,Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
            TextButton(onClick={selectionError="";failedSelection?.refreshCatalogue();failedSelection=null}){Text("Refresh")}
        }
        if(order!="Relevance"&&!globalOrderReady)Text("Ordering across selected sources…",modifier=Modifier.padding(8.dp),color=NexusVisual.muted)
        if (indexing || searching) {
            LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            Text(if(indexing)"Searching available files · cloud catalogue still indexing"+
                    if(pending>0)" · $pending folder pages pending" else ""
                else "Searching library",color=NexusVisual.muted,
                style=MaterialTheme.typography.bodySmall,modifier=Modifier.padding(8.dp))
        }
        if(selectedAccounts.isEmpty())Text("No connected account in this search scope",
            color=NexusVisual.muted,modifier=Modifier.padding(12.dp))
        if (failed) Text(
            if (results.isEmpty()) "Search coverage incomplete · some accounts are unavailable"
            else "Showing available results · some accounts are unavailable",
            color = NexusVisual.muted, style = MaterialTheme.typography.bodySmall,
            modifier = Modifier.padding(8.dp))
        if(blocked>0)Text("$blocked folder page(s) awaiting retry · committed results remain available",
            color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall,modifier=Modifier.padding(8.dp))
        for(search in searches.filter{it.problem.isNotBlank()||it.catalogueChanged||it.blockedPages>0}){
            Text(search.account.label+" · "+search.problem.ifBlank{if(search.blockedPages>0)"Waiting to retry" else "Catalogue changed · refresh results"},
                color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall,
                modifier=Modifier.padding(horizontal=8.dp,vertical=2.dp))
            Text(search.coverage.caption(),color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall,
                modifier=Modifier.padding(horizontal=8.dp))
            Row{
                TextButton(enabled=!search.loading,onClick={search.refreshCatalogue()}){Text("Retry "+search.account.label)}
                if(search.needsSession)TextButton(onClick={reconnect=search}){Text("Sign in")}
            }
        }
        if (searches.size!=selectedAccounts.size && !searching) TextButton(onClick = {connectionRetry++}) {
            Text("Retry unavailable TeraBox accounts")
        }
        if (selectedAccounts.isNotEmpty() && results.isEmpty() && !searching && !building && !failed && blocked==0L && searches.none { it.hasMore }) {
            Text("No matching files", color = NexusVisual.muted, modifier = Modifier.padding(12.dp))
        }
        val more:@Composable ()->Unit={
            if(searches.any{it.hasMore&&!it.loading})TextButton(onClick={searches.forEach(ScopedFolderSearch::more)}){
                Text("Load more results")
            }
            Spacer(Modifier.height(64.dp))
        }
        fun open(match:FolderMatch){
            val source=searches.firstOrNull{it.account.scope==match.account.scope}?:return
            if(opening||!source.recheckAccess())return
            if(match.directory){onFolder(match.path,match.account.scope);return}
            opening=true;selectionError="";failedSelection=null
            selectionTasks.launch{
                try{
                    val exact=runInterruptible(Dispatchers.IO){match.selectedUri(context)}
                    check(source.recheckAccess()&&latestRows.any{it.version==match.version})
                    onOpen(exact,match.mime,match.name,-1)
                }catch(cancelled:CancellationException){throw cancelled}
                catch(_:Exception){failedSelection=source;selectionError="Original changed or unavailable. Refresh this source."}
                finally{opening=false}
            }
        }
        val onVisible:(Int)->Unit={position->
            if(position>=0&&position>=results.size-6)searches.filter{it.hasMore&&!it.loading}.forEach(ScopedFolderSearch::more)
        }
        if(category=="Videos"&&results.none{it.directory}){
            NexusTwoColumnVideoGrid(results,Modifier.weight(1f),keyOf={it.version},onVisible=onVisible,footer=more){match,_->
                NexusCloudVideoTile(match.name,match.uri,match.version,match.size,match.modified,
                    match.parent,match.page,match.objectId,false,{open(match)},{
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
            NexusFloatingAction("More","Sort and filter search"){options=true}
            androidx.compose.material3.DropdownMenu(expanded=options,onDismissRequest={options=false}){
                androidx.compose.material3.DropdownMenuItem(text={Text(if(filter.active)"Edit active filter" else "Filter results")},onClick={options=false;filterDialog=true})
                if(filter.active)androidx.compose.material3.DropdownMenuItem(text={Text("Clear filter")},onClick={options=false;filterName="";filterMinimum="";filterMaximum=""})
                (listOf("Relevance")+NexusFolderViewPolicy.orders.drop(1)).forEach{choice->
                    androidx.compose.material3.DropdownMenuItem(text={Text(choice)},
                        trailingIcon=if(order==choice){{NexusActionMark("Review",NexusVisual.silver,18)}}else null,
                        onClick={order=choice;options=false})
                }
                if(searches.any{it.catalogueChanged})androidx.compose.material3.DropdownMenuItem(
                    text={Text("Update results")},onClick={options=false;searches.forEach{it.search(query.trim())}})
                androidx.compose.material3.DropdownMenuItem(text={Text(if(failed||blocked>0)"Retry" else "Refresh catalogue")},
                    enabled=!searching&&(!building||failed||blocked>0),onClick={options=false;retry()})
            }
        }
    }
    }
}


/** Search results use the same exact source revision as folder browsing. */
@Composable
internal fun searchPreview(match:FolderMatch):Bitmap?{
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
                    NexusBookCovers.load(context,match.uri,match.name,match.size,match.modified,match.objectId)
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
