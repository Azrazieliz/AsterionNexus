package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.launch
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgFilenameSearch
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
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
    fun pin(path:String,size:Long,objectId:String,modified:Long,
            checksum:String?=null,observe:()->JSONObject):FgCloudRevision.Selection{
        val expectedChecksum=checksum?.let{requireNotNull(FgCloudRevision.checksum(it))}
        val expectedId=if(objectId.isBlank()||objectId=="0")null else
            objectId.toLongOrNull()?.takeIf{it>0}?:error("Invalid object identity")
        val expectedTime=FgCloudRevision.canonicalMillis(modified)
        if(expectedId!=null&&expectedTime>0)return FgCloudRevision.Selection(path,expectedId,size,expectedTime,expectedChecksum)
        check(expectedId!=null||expectedTime>0){"No retained revision. Refresh this source."}
        val row=observe()
        // Android optLong can decode a quoted number through Double. Keep
        // adjacent provider identities above 2^53 distinguishable, including
        // on the partial-id lookup made when opening an upload receipt.
        val id=checkNotNull(row.opt("fs_id")?.toString()?.toLongOrNull())
        val seconds=checkNotNull(row.opt("server_mtime")?.toString()?.toLongOrNull())
        val time=FgCloudRevision.fromProviderSeconds(seconds)
        check(id>0&&time>0&&(expectedId==null||expectedId==id)&&
            (expectedTime<=0||expectedTime==time)){"Selected revision changed"}
        // A legacy observation need not have a checksum. A valid checksum
        // obtained while completing it must survive a deferred open.
        val digest=expectedChecksum?:FgCloudRevision.checksum(row.opt("md5") as? String)
        return FgCloudRevision.Selection(path,id,size,time,digest).also{it.requireDetails(row)}
    }
}

internal sealed interface NexusSearchTarget {
    data class Folder(val objectId:Long):NexusSearchTarget
    data class Original(val uri:android.net.Uri):NexusSearchTarget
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
    val page: Int,
    val checksum: String?=null
) {
    val key = account.scope + ":" + path
    val version = key + ":" + objectId + ":" + size + ":" + modified + (checksum?.let{":$it"}?:"")
    val uri get() = FgTeraboxDocumentsProvider.uriForAccountVersion(account.scope,path,size,objectId,modified,checksum)
    fun selection(context:Context):NexusSearchTarget{
        check(NexusFolderPolicy.directChild(parent,path))
        val client=FgTeraboxClient.forScope(context,account.scope)
        client.requireScope(account.scope)
        if(directory){
            val id=checkNotNull(objectId.toLongOrNull()?.takeIf{it>0L}){"Refresh this folder in the catalogue."}
            FgTeraboxSearchIndex(context,client,account.scope,null).use{it.requireCompatibleFolder(path,id)}
            return NexusSearchTarget.Folder(id)
        }
        val pin=NexusSearchSelection.pin(path,size,objectId,modified,checksum){client.selectedFileDetails(path)}
        client.requireScope(account.scope)
        return NexusSearchTarget.Original(FgTeraboxDocumentsProvider.uriForAccountSelection(account.scope,pin))
    }
    val book get() = !directory&&NexusFolderPolicy.visible("Books",path,mime,false)
}

private data class RankedFolderMatch(val match:FolderMatch,val label:String,val rank:Int)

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
                            item.optInt("listingPage",-1),FgCloudRevision.checksum(item.optString("md5"))))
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
    onBrowseAccount: (String) -> Unit,
    onFolder: (String, String, Long) -> Unit,
    onOpen: (android.net.Uri, String, String, Int) -> Unit
) {
    val context = LocalContext.current
    val selectedAccounts=accounts.distinctBy{it.scope}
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
    var issued by remember(searches,query){mutableStateOf(false)}
    var requested by remember(searches,query){mutableIntStateOf(96)}
    LaunchedEffect(searches, query) {
        delay(240)
        searches.forEach { it.search(query.trim()) }
        issued=true
    }
    // The current folder may have been browsed before the scanner reached
    // it. Evaluate the real eligible matches once per metadata change, not
    // once per comparator call on every recomposition or progress tick.
    val ranked by remember(searches,query,filter,knownMatches){
        val matcher=FgFilenameSearch.Prepared(query)
        derivedStateOf{
            val readable=searches.filterNot{it.accessLost}.mapTo(hashSetOf()){it.account.scope}
            val indexed=if(issued)searches.asSequence().flatMap{it.rows.asSequence()} else emptySequence()
            (knownMatches.asSequence()+indexed)
                .filter{it.account.scope in readable&&filter.accepts(it.name,it.size,it.directory)}
                .distinctBy{it.key}
                .mapNotNull{match->
                    val label=FgFilenameSearch.needle(match.name)
                    val rank=matcher.rankFolded(label)
                    if(rank<0)null else RankedFolderMatch(match,label,rank)
                }
                .sortedWith(compareBy<RankedFolderMatch>{it.rank}.thenBy{it.label}.thenBy{it.match.key})
                .map{it.match}.toList()
        }
    }
    // A name/date/size ordering needs only those source prefixes which
    // can contribute to the requested window. Never drain every account
    // before presenting the first screen of ordered results.
    val streams=if(order=="Relevance"||!issued)emptyList() else searches.map{source->
        NexusSearchOrder.cloudStream(source.account.scope,source.observedScope,source.rows,source.hasMore,
            source.loading,source.catalogueChanged)
    }
    val ordered=remember(order,issued,streams,requested){
        if(order=="Relevance"||!issued)null else runCatching{
            NexusSearchOrder.prefix(order,streams,requested){match->
                NexusSearchOrder.Value(match.name,match.size,FgCloudRevision.canonicalMillis(match.modified),
                    match.directory,match.key)
            }
        }
    }
    val prefix=ordered?.getOrNull()
    val globalOrderReady=prefix!=null&&prefix.hungry.isEmpty()
    val results=if(order=="Relevance")ranked else prefix?.rows.orEmpty()
    LaunchedEffect(searches,query,prefix?.hungry,searches.map{listOf(it.loading,it.hasMore,it.rows.size)}){
        prefix?.hungry?.forEach{index->
            val source=searches[index]
            if(!source.loading&&source.hasMore&&!source.catalogueChanged&&source.observedScope==source.account.scope)
                source.more()
        }
    }
    val selectionTasks=key(query,searches){rememberCoroutineScope()}
    val latestRows by rememberUpdatedState(results)
    var opening by remember(query,searches){mutableStateOf(false)}
    var selectionError by remember(query,searches){mutableStateOf("")}
    var failedSelection by remember(query,searches){mutableStateOf<ScopedFolderSearch?>(null)}
    val building = searches.any { it.building }
    val indexing = searches.any { it.building && !it.unavailable }
    val searching = !issued || searches.any { it.loading }
    val failed = searches.size != selectedAccounts.size || searches.any { it.unavailable } || ordered?.isFailure==true
    val canExtend=if(order=="Relevance")issued&&searches.any{it.hasMore&&!it.loading}
        else !searching&&globalOrderReady&&prefix?.more==true
    fun extend(){
        if(!canExtend)return
        if(order=="Relevance")searches.filter{it.hasMore&&!it.loading}.forEach(ScopedFolderSearch::more)
        else requested=(requested.toLong()+96).coerceAtMost(Int.MAX_VALUE.toLong()).toInt()
    }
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
    var showCoverage by remember(scopes,query){mutableStateOf(false)}
    Box(Modifier.fillMaxSize()){
    Column(Modifier.fillMaxSize().padding(horizontal = 4.dp)) {
        if(opening)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
        if(selectionError.isNotBlank())Row(verticalAlignment=Alignment.CenterVertically){
            Text(selectionError,Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
            TextButton(onClick={selectionError="";failedSelection?.refreshCatalogue();failedSelection=null}){Text("Refresh")}
        }
        val affected=searches.filter{it.problem.isNotBlank()||it.catalogueChanged||it.blockedPages>0}
        val single=affected.singleOrNull()
        val incomplete=failed||blocked>0||affected.isNotEmpty()
        val detail=when{
            selectedAccounts.isEmpty()->"No connected account in this scope"
            single?.needsSession==true->single.account.label+" · verify access"
            ordered?.isFailure==true->"Result order changed · refresh the catalogue"
            incomplete->if(blocked>0)"Partial catalogue · $blocked pages blocked" else "Some accounts are unavailable"
            order!="Relevance"&&!globalOrderReady->"Ordering available matches"
            indexing->if(pending>0)"Indexing · $pending folder pages pending" else "Indexing available folders"
            searching->"Searching connected accounts"
            selectedAccounts.size==1->selectedAccounts.first().label
            else->selectedAccounts.size.toString()+" connected accounts"
        }
        NexusSearchReadout(results.size,detail,incomplete,searching||indexing,showCoverage,{showCoverage=!showCoverage}){
            if(!showCoverage&&incomplete)TextButton(enabled=!searching,onClick={retry()}){Text("Retry")}
        }
        // Retry only refreshes a catalogue. Make sign-in independently reachable
        // for prior persisted errors, failed account readers and partial matches.
        BrowseReconnectAction(selectedAccounts){previous,verified->
            if(verified.scope!=previous)onBrowseAccount(verified.scope)
            else searches.firstOrNull{it.account.scope==previous}?.refreshCatalogue()?:run{connectionRetry++}
        }
        if(showCoverage)Column(Modifier.fillMaxWidth().heightIn(max=180.dp).verticalScroll(rememberScrollState())){
            searches.forEach{search->
                Row(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){
                        Text(search.account.label,style=MaterialTheme.typography.titleSmall)
                        Text(search.coverage.caption(),color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall)
                        if(search in affected)Text(search.problem.ifBlank{"Catalogue changed; refresh results"},
                            color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
                    }
                    TextButton(enabled=!search.loading,onClick={search.refreshCatalogue()}){
                        Text(if(search in affected)"Retry" else "Refresh")
                    }
                }
            }
            if(searches.size!=selectedAccounts.size&&!searching)TextButton(onClick={connectionRetry++}){
                Text("Retry unavailable accounts")
            }
        }
        if(selectedAccounts.isNotEmpty()&&results.isEmpty()&&!searching&&!building&&!incomplete&&searches.none{it.hasMore}){
            Text("No matching files", color = NexusVisual.muted, modifier = Modifier.padding(12.dp))
        }
        val more:@Composable ()->Unit={
            if(canExtend)TextButton(onClick={extend()}){
                Text("Load more results")
            }
            Spacer(Modifier.height(64.dp))
        }
        fun open(match:FolderMatch){
            val source=searches.firstOrNull{it.account.scope==match.account.scope}?:return
            if(opening||!source.recheckAccess())return
            opening=true;selectionError="";failedSelection=null
            selectionTasks.launch{
                try{
                    val exact=runInterruptible(Dispatchers.IO){match.selection(context)}
                    check(source.recheckAccess()&&latestRows.any{it.version==match.version})
                    when(exact){
                        is NexusSearchTarget.Folder->onFolder(match.path,match.account.scope,exact.objectId)
                        is NexusSearchTarget.Original->onOpen(exact.uri,match.mime,match.name,-1)
                    }
                }catch(cancelled:CancellationException){throw cancelled}
                catch(_:Exception){failedSelection=source;selectionError="Original changed or unavailable. Refresh this source."}
                finally{opening=false}
            }
        }
        val onVisible:(Int)->Unit={position->
            if(position>=0&&position>=results.size-6)extend()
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
                onVisible=onVisible,footer=more,
                animationCandidate={match->NexusAnimatedTile.isGif(match.mime,match.name)&&
                    match.size>0&&match.modified>0&&(match.objectId.toLongOrNull()?:0L)>0L},
                allowAnimation=!opening&&!filterDialog&&!options&&!showCoverage){match,cell,ratio->
                val animate=LocalNexusAnimatedTile.current
                val preview=if(animate)null else searchPreview(match)
                preview?.let{bitmap->SideEffect{ratio(bitmap.width.toFloat()/bitmap.height)}}
                Box(cell.background(NexusVisual.imageBackdrop).clickable{open(match)},contentAlignment=Alignment.Center){
                    if(animate)NexusAnimatedTile.Render(match.uri,match.name,Modifier.fillMaxSize(),ratio)
                    else if(preview!=null)Image(preview.asImageBitmap(),match.name,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                    else Text(match.name,color=NexusVisual.muted,maxLines=2,modifier=Modifier.padding(6.dp))
                }
            }
        }else{
            LazyVerticalGrid(columns=GridCells.Adaptive(150.dp),modifier=Modifier.weight(1f),
                contentPadding=PaddingValues(start=5.dp,end=5.dp,bottom=14.dp),horizontalArrangement=Arrangement.spacedBy(8.dp),
                verticalArrangement=Arrangement.spacedBy(8.dp)){
                items(results,key={it.version},span={match->GridItemSpan(if(NexusFederationPolicy.contentKind(match.directory,match.mime,match.book) in setOf("Image","Video","Book"))1 else maxLineSpan)}){match->
                    val preview=searchPreview(match)
                    val kind=NexusFederationPolicy.contentKind(match.directory,match.mime,match.book)
                    NexusSearchOriginal(match.name,kind,match.account.label,match.parent,match.mime,match.size,
                        com.openlocal.office.core.FgCloudRevision.canonicalMillis(match.modified),preview,true){open(match)}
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
    val restored=NexusPreviewRestoration.version(match.uri)
    val warm=remember(match.version,restored){
        NexusMediaPreviews.cachedCloud(context,match.account.scope,match.path,match.size,
            match.modified,match.objectId,match.book,match.checksum)
    }
    val preview by key(match.version,restored){produceState<Bitmap?>(warm,match.version,restored){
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
