package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.background
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items as listItems
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.combinedClickable
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.GridItemSpan
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.layout.ContentScale
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.isActive
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.launch
import com.openlocal.office.core.FgCloudRevision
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
import org.json.JSONObject

/** Never downgrade a search result to a path + size URI. Complete
 * observations need no extra network lookup. A legacy partial observation
 * may be completed only when the remaining revision evidence still agrees. */
internal object NexusSearchSelection {
    data class Row(val scope:String,val path:String,val parent:String,val name:String,val mime:String,
                   val bytes:Long,val directory:Boolean,val objectId:String,val modified:Long,val checksum:String?)

    enum class Action {
        OPEN, FILE_ACTIONS;
        fun accepts(row:Row,visible:Set<Row>):Boolean=(this==OPEN||!row.directory)&&row in visible
    }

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
    val key get() = account.scope + ":" + path
    val version get() = key + ":" + objectId + ":" + size + ":" + modified + (checksum?.let{":$it"}?:"")
    val uri get() = FgTeraboxDocumentsProvider.uriForAccountVersion(account.scope,path,size,objectId,modified,checksum)
    val selectionRow get() = NexusSearchSelection.Row(account.scope,path,parent,name,mime,size,directory,objectId,modified,checksum)
    fun selection(context:Context):NexusSearchTarget{
        check(NexusFolderPolicy.directChild(parent,path))
        val client=FgTeraboxClient.forScope(context,account.scope)
        client.requireScope(account.scope)
        if(directory){
            check(NexusFolderVisits.valid(NexusFolderTarget(account.scope,path)))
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
    private var term by mutableStateOf("")
    private var generation = 0
    private var next = 0
    private var observedCount = -1L
    private var catalogueGeneration = 0
    private var catalogueRevision = -1L
    private val pageFence=NexusCloudSearchPageFence(account.scope)
    private fun snapshot()=NexusCloudSearchPageFence.Snapshot(catalogueGeneration,catalogueRevision)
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
    val needsSession get()=!accessLost&&com.openlocal.office.core.FgSavedBrowseAccess.snapshot().disconnected(account.scope)
    val problem get()=queryFailure.ifBlank{
        if(needsSession)"Storage access has expired."
        else if(BrowseCoverage.needsSession(scannerWarning))"Showing saved matches while the folder is unavailable."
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
    // Do not call an idle, partial index "still indexing". Conversely a
    // retained page cannot make the coverage complete just by succeeding.
    val coverageGap get()=if(loading||building||accessLost)null else coverage.searchGap()
    var rows by mutableStateOf<List<FolderMatch>>(emptyList())
        private set

    fun serves(query:NexusCloudFilenameQuery)=query.accepts(term)

    // Retire the earlier token before waiting for the typing debounce. A
    // queued reply or scanner progress cannot publish/continue the old rows.
    fun awaitQuery(query:NexusCloudFilenameQuery){
        if(!closed&&!accessLost&&term.isNotEmpty()&&!serves(query)){
            resetQuery("")
            loading=true
        }
    }

    private fun resetQuery(value:String){
        snapshotRetry=false
        pageFence.clear()
        if (value != term) { rows = emptyList(); observedScope = null }
        term = value
        next = 0
        hasMore = false
        catalogueChanged = false
        emptyPages = 0
        refreshPending = false
        queryFailure=""
        unavailable = false
    }

    fun search(value: String) {
        if(closed||!stillAuthorized())return
        resetQuery(value)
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
        val ticket=pageFence.begin(++generation,offset,snapshot())
        try{index.search(term,indexedKind,offset,ticket.token,order,filter.name,filter.minimum,filter.maximum)}
        catch(_:Exception){
            pageFence.receive(account.scope,ticket.token,offset)?.let{failPage(it,"Index query could not start. Retry this page.")}
        }
    }

    val canPage get()=hasMore&&!loading&&!catalogueChanged&&!queryFailed

    fun more() {
        if(canPage)request(next)
    }

    fun retryResults(){
        if(closed||loading||!stillAuthorized())return
        val offset=pageFence.retryOffset(snapshot())
        when{
            catalogueChanged->search(term)
            offset!=null->request(offset)
            queryFailed->search(term) // The old offset can no longer be proved.
            else->refreshCatalogue()
        }
    }

    private fun failPage(ticket:NexusCloudSearchPageFence.Ticket,reason:String){
        pageFence.fail(ticket)
        loading=false
        queryFailure=reason
        unavailable=true
        refreshPending=false
        // Earlier pages remain useful in relevance view, but a failed page
        // cannot certify a complete ordered frontier.
        observedScope=null
    }

    private fun catalogueReplaced(){
        pageFence.clear()
        loading=false
        catalogueChanged=true
        hasMore=false
        refreshPending=false
        queryFailure="Catalogue changed · update results"
        unavailable=true
    }

    fun refreshCatalogue(force:Boolean=true) {
        if (closed || !stillAuthorized()) return
        index.ensure(force)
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
            pageFence.clear()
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
            if(closed)return@post
            val ticket=pageFence.receive(result.optString("scope"),result.optInt("token",-1),
                result.optInt("offset",-1))?:return@post
            if(!stillAuthorized())return@post
            loading = false
            // A query exception is not evidence that the background scan
            // finished. Preserve the last known catalogue state.
            coverage=coverage.update(result)
            if(result.optBoolean("catalogue_changed")){
                if(ticket.offset==0&&!snapshotRetry){snapshotRetry=true;request(0);return@post}
                catalogueReplaced()
                return@post
            }
            if (result.has("building")) building = result.optBoolean("building")
            observedCount = result.optLong("indexed", observedCount)
            if(result.has("blocked_pages"))blockedPages=result.optLong("blocked_pages")
            if(result.has("pending_pages"))pendingPages=result.optLong("pending_pages")
            val items=result.optJSONArray("items")
            if(!result.has("hasMore")||items==null||items.length()==0&&result.optBoolean("hasMore")){
                failPage(ticket,result.optString("error").ifBlank{"Index query failed. Retry this page."})
                return@post
            }
            val page=ticket.offset
            val actual=NexusCloudSearchPageFence.Snapshot(result.optInt("generation",-1),result.optLong("intake_revision",-1L))
            if(!ticket.acceptsSnapshot(actual)||catalogueChanged&&page>0){
                catalogueReplaced()
                return@post
            }
            queryFailure=""
            scannerWarning=result.optString("error")
            unavailable=problem.isNotBlank()&&!(blockedPages>0&&problem.contains("folder page(s) awaiting retry"))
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
            snapshotRetry=false
            if (page == 0) {
                catalogueGeneration=actual.generation
                catalogueRevision=actual.revision
                catalogueChanged = false
            }
            observedScope=account.scope
            rows = if (page == 0) incoming.distinctBy { it.key } else (rows + incoming).distinctBy { it.key }
            next = page + items.length()
            hasMore = result.optBoolean("hasMore") && items.length() > 0
            // A filtered provider page can contain no visible rows even when
            // later pages match. Advance bounded empty pages without user taps.
            if(refreshPending&&!pageFence.hasContinuation){
                emptyPages=0
                refreshPending=false
                request(0)
            }else if(incoming.isEmpty()&&hasMore&&emptyPages<4){
                emptyPages++
                request(next)
            }else emptyPages=0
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
            val replaced=revision!=catalogueGeneration||mutableVisible&&metadataRevision!=catalogueRevision
            if(revision>0&&replaced&&pageFence.hasContinuation){
                // Even the first continuation is pinned. Retire its token
                // before an already queued page can extend the old catalogue.
                catalogueReplaced()
                return@post
            }
            if(changed&&term.isNotBlank()&&!catalogueChanged&&!queryFailed&&!pageFence.hasContinuation){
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
        pageFence.clear()
        index.close()
    }
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
internal fun NexusFolderSearch(
    accounts: List<FgTeraboxClient.Account>,
    category: String,
    query: NexusCloudFilenameQuery,
    knownMatches:List<FolderMatch> = emptyList(),
    onBackToFolder: () -> Unit,
    onBrowseAccount: (String) -> Unit,
    onFolder: (String, String, Long) -> Unit,
    onOpen: (android.net.Uri, String, String, Int) -> Unit
) {
    val context = LocalContext.current
    if(!query.eligible){Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){Text("Search filenames",color=NexusVisual.muted)};return}
    val selectedAccounts=accounts.distinctBy{it.scope}
    val scopes=selectedAccounts.map{it.scope}
    // Filename search is a separate, single-purpose operation. Its old
    // size/name-range and date/source menus no longer belong to Gallery.
    val order="Relevance"
    val filter=remember{NexusFolderMetadataFilter()}
    var connectionRetry by remember(context,scopes,category){mutableIntStateOf(0)}
    val searches = remember(context, scopes, category,connectionRetry,order,filter) {
        selectedAccounts.mapNotNull { account ->
            runCatching { ScopedFolderSearch(context, account, category,order,filter) }.getOrNull()
        }
    }
    DisposableEffect(searches) { onDispose { searches.forEach(ScopedFolderSearch::close) } }
    RecheckBrowseAccess(searches)
    LaunchedEffect(searches,query.term) {
        searches.forEach{it.awaitQuery(query)}
        delay(240)
        searches.forEach{it.search(query.term)}
    }
    val latestQuery by rememberUpdatedState(query)
    val latestSearches by rememberUpdatedState(searches)
    val current=searches.filter{it.serves(query)}
    fun isCurrent()=latestQuery.term==query.term&&latestSearches===searches
    val readableScopes=searches.filterNot{it.accessLost}.map{it.account.scope}.toSet()
    // Successful rename/delete already updates that account's catalogue.
    // Its current-folder hints can still hold the departed observation.
    var departed by remember(searches,query.term){mutableStateOf(emptySet<NexusSearchSelection.Row>())}
    val indexPages=current.map{it.rows}
    val merged=remember(order,knownMatches,indexPages,readableScopes,departed){
        NexusCloudSearchMerge.reconcile(
            knownMatches.filter{order=="Relevance"&&it.account.scope in readableScopes&&it.selectionRow !in departed},
            indexPages.flatten().filter{it.account.scope in readableScopes&&it.selectionRow !in departed},
            {NexusCloudSearchMerge.Key(it.account.scope,it.path)},
            {NexusCloudSearchMerge.Revision(it.objectId,FgCloudRevision.canonicalMillis(it.modified),
                it.size,it.checksum,it.directory)})
    }
    // Apply display filters to the chosen whole observation, not to an
    // older hint for one of the returned rows. Normalize each hit once.
    val ranked=remember(merged.rows,query.term,filter){
        merged.rows.mapNotNull{match->
            if(match.directory||match.size<0||!filter.accepts(match.name,match.size,false))null
            else query.rank(match.name).takeIf{it>=0}?.let{rank->rank to match}
        }
    }
    val batchedOrder=order!="Relevance"&&searches.size>1
    val batchSize=96
    var wanted by remember(searches,query.term){mutableIntStateOf(batchSize)}
    val rowsByScope=remember(ranked){ranked.groupBy({it.second.account.scope},{it.second})}
    val streams=if(!batchedOrder)emptyList() else searches.map{source->
        if(!source.serves(query)&&!source.accessLost)
            NexusSearchOrder.Stream<FolderMatch>(emptyList(),true)
        else NexusSearchOrder.cloudStream(source.account.scope,source.observedScope,
            rowsByScope[source.account.scope].orEmpty(),source.hasMore,source.loading,source.catalogueChanged)
    }
    // Each account's SQL has already produced the same total order with
    // this account's binary path as its tie-break. Fetch only the missing
    // frontier while proving the requested prefix, never all account tails.
    val mergedOrder=remember(order,batchedOrder,streams,wanted){
        if(!batchedOrder)null else runCatching{
            NexusSearchOrder.prefix(order,streams,wanted){match->
                NexusSearchOrder.Value(match.name,match.size,FgCloudRevision.canonicalMillis(match.modified),
                    match.directory,match.key)
            }
        }
    }
    val ordered=mergedOrder?.getOrNull()
    val orderProblem=mergedOrder?.exceptionOrNull()!=null
    val results=remember(order,batchedOrder,ranked,ordered){
        if(order=="Relevance")ranked.sortedWith(compareBy<Pair<Int,FolderMatch>>{it.first}
            .thenBy{it.second.name.lowercase(java.util.Locale.ROOT)}.thenBy{it.second.key}).map{it.second}
        else if(batchedOrder)ordered?.rows.orEmpty() else ranked.map{it.second}
    }
    val orderCanExpand=ordered?.let{it.more&&it.rows.size==wanted}==true
    fun page(){
        if(!isCurrent())return
        if(batchedOrder){
            if(orderCanExpand&&wanted<=Int.MAX_VALUE-batchSize)wanted+=batchSize
        }else current.filter{it.canPage}.forEach(ScopedFolderSearch::more)
    }
    LaunchedEffect(searches,query.term,order,wanted,ordered?.hungry,
        searches.map{listOf(it.loading,it.hasMore,it.rows.size,it.observedScope,it.catalogueChanged)}){
        if(!batchedOrder||!isCurrent())return@LaunchedEffect
        ordered?.hungry.orEmpty().forEach{offset->
            val source=searches.getOrNull(offset)?:return@forEach
            if(source.serves(query)&&source.canPage&&source.observedScope==source.account.scope)source.more()
        }
    }
    val selectionTasks=key(query.term,searches){rememberCoroutineScope()}
    val lifecycle=androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle
    DisposableEffect(selectionTasks,lifecycle){
        val observer=androidx.lifecycle.LifecycleEventObserver{_,event->
            if(event==androidx.lifecycle.Lifecycle.Event.ON_PAUSE)selectionTasks.coroutineContext.cancelChildren()
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer)}
    }
    val displayedRows=remember(results){results.mapTo(HashSet()){it.selectionRow}}
    val latestRows by rememberUpdatedState(displayedRows)
    var opening by remember(query.term,searches){mutableStateOf(false)}
    var selectedImage by androidx.compose.runtime.saveable.rememberSaveable(query.term){mutableStateOf<String?>(null)}
    val cardHandoff=remember(query.term,searches){NexusHomeHandoff()}
    DisposableEffect(cardHandoff){onDispose{cardHandoff.cancel()}}
    val imageSequence=remember(query.term,searches){mutableStateListOf<FolderMatch>()}
    androidx.activity.compose.BackHandler(enabled=opening){selectionTasks.coroutineContext.cancelChildren()}
    fun returnToFolder(){
        selectionTasks.coroutineContext.cancelChildren()
        cardHandoff.cancel()
        onBackToFolder()
    }
    var selectionError by remember(query.term,searches){mutableStateOf("")}
    var failedSelection by remember(query.term,searches){mutableStateOf<ScopedFolderSearch?>(null)}
    val building = searches.any { it.building }
    val indexing = searches.any { it.building && !it.unavailable }
    val searching = searches.any{!it.accessLost&&(!it.serves(query)||it.loading)}
    val relevant=current+searches.filter{it.accessLost&&!it.serves(query)}
    val failed = searches.size != selectedAccounts.size || relevant.any{it.unavailable}
    val blocked=searches.sumOf{it.blockedPages}
    val pending=searches.sumOf{it.pendingPages}
    val affected=relevant.filter{
        it.problem.isNotBlank()||it.catalogueChanged||it.blockedPages>0||it.coverageGap!=null
    }
    val partial=relevant.any{it.coverageGap!=null}
    fun retry(){
        if(!isCurrent())return
        if(searches.size!=selectedAccounts.size)connectionRetry++
        else{
            affected.ifEmpty{relevant}.forEach{
                if(it.serves(query))it.retryResults() else if(it.accessLost)it.search(query.term)
            }
        }
    }
    val selectionKey="filename:"+org.json.JSONArray(listOf(scopes,category,query.term)).toString()
    var selectedVersions by rememberSaveable(selectionKey){mutableStateOf(arrayListOf<String>())}
    var selectedBulk by remember(selectionKey){mutableStateOf<NexusGalleryBulkSelection.Ref?>(null)}
    var selectionBusy by remember(selectionKey){mutableStateOf(false)}
    var selectionRestoring by remember(selectionKey){mutableStateOf(true)}
    var selectionNote by remember(selectionKey){mutableStateOf<String?>(null)}
    val operations=key(selectionKey){rememberCoroutineScope()}
    val selectionActive=selectedVersions.isNotEmpty()||selectedBulk!=null||selectionBusy
    val selectionChrome=LocalNexusContextualChrome.current
    DisposableEffect(selectionActive,selectionChrome){selectionChrome(selectionActive);onDispose{selectionChrome(false)}}
    LaunchedEffect(selectionKey){
        try{
            selectedBulk=runInterruptible(Dispatchers.IO){
                val owner=scopes.singleOrNull()?:return@runInterruptible null
                NexusGalleryBulkSelection.activeId(context,selectionKey)?.let{
                    NexusGalleryBulkSelection.resume(context,it,owner,"/",selectionKey)?.let{ref->
                        if(ref.state=="COMPLETE"){NexusGalleryBulkSelection.clear(context,ref);null}else ref
                    }
                }
            }
        }finally{selectionRestoring=false}
    }
    fun clearSelection(){
        if(selectionBusy||selectionRestoring)return
        val issued=selectedBulk
        if(issued?.state in setOf("AUTHORIZED","RUNNING","PAUSED"))return
        selectedVersions=arrayListOf();selectedBulk=null;selectionNote=null
        if(issued!=null)operations.launch{runInterruptible(Dispatchers.IO){NexusGalleryBulkSelection.clear(context,issued)}}
    }
    androidx.activity.compose.BackHandler(enabled=selectionActive){clearSelection()}
    var bulkVisible by remember(selectionKey){mutableStateOf(emptySet<String>())}
    LaunchedEffect(selectedBulk,results){
        val issued=selectedBulk
        bulkVisible=if(issued==null)emptySet() else runInterruptible(Dispatchers.IO){
            NexusGalleryBulkSelection.selectedVisible(context,issued,results.map{it.version})
        }
    }
    fun toggle(match:FolderMatch){
        if(selectionBusy||selectionRestoring||opening||match.directory||!isCurrent()||match.selectionRow !in latestRows)return
        val issued=selectedBulk
        if(issued==null){
            val owner=results.firstOrNull{it.version in selectedVersions}?.account?.scope
            if(owner!=null&&owner!=match.account.scope){selectionNote="Select files within one storage account";return}
            selectedVersions=ArrayList(if(match.version in selectedVersions)selectedVersions-match.version else selectedVersions+match.version)
            selectionNote=null
        }else if(issued.state=="SELECTED"&&match.account.scope==issued.scope){
            // A new or changed result can appear after issuing the frozen
            // selection. Never silently add it or another same-path revision.
            selectionBusy=true
            operations.launch{
                try{selectedBulk=runInterruptible(Dispatchers.IO){NexusGalleryBulkSelection.toggle(context,issued,match.version)}}
                catch(cancelled:CancellationException){throw cancelled}
                catch(_:Exception){selectionNote="File was not in the issued exact selection"}
                finally{selectionBusy=false}
            }
        }
    }
    fun selectAll(){
        val owner=scopes.singleOrNull()?:return
        if(selectionBusy||selectionRestoring||selectedBulk!=null||!isCurrent()||merged.conflicts.isNotEmpty())return
        if(category!="All")return // Ordinary Gallery's global filename route is "All".
        selectionBusy=true;selectionNote=null
        val visible=results.map{it.version}
        val excluded=departed.map{row->"${row.scope}:${row.path}:${row.objectId}:${row.bytes}:${row.modified}"+(row.checksum?.let{":$it"}?:"")}
        operations.launch{
            try{
                val issued=runInterruptible(Dispatchers.IO){
                    FgTeraboxSearchIndex(context,FgTeraboxClient.forScope(context,owner),owner,null).use{index->
                        val frontier=index.previewFrontier()
                        check(frontier.generation>0&&frontier.revision>=0){"No indexed inventory"}
                        // The immutable metadata selection streams the complete
                        // retained filename result using a stable keyset and
                        // revision fence, never the currently loaded UI pages.
                        val witness=org.json.JSONArray(listOf("filename",query.term,frontier.generation,frontier.revision)).toString()
                        val exact=NexusGalleryBulkSelection.create(context,owner,"/",selectionKey,witness,query.term,readPage={cursor->
                            val after=if(cursor==witness)"" else cursor
                            val part=index.retainedGalleryRows("/",after,256,frontier.generation,frontier.revision,true,query.term)
                            part.rows to part.nextAfter
                        })
                        try{
                            // Current-folder hints must not quietly disappear
                            // from Select all. Refuse an inconsistent view
                            // until the retained catalogue catches up.
                            check(NexusGalleryBulkSelection.selectedVisible(context,exact,visible).size==visible.size){"Visible match revision is not indexed"}
                            check(NexusGalleryBulkSelection.selectedVisible(context,exact,excluded).isEmpty()){"A departed result is still indexed"}
                            NexusGalleryBulkSelection.activate(context,exact)
                            exact
                        }catch(error:Throwable){NexusGalleryBulkSelection.clear(context,exact);throw error}
                    }
                }
                selectedBulk=issued;selectedVersions=arrayListOf()
            }catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){selectionNote="Results changed or are not indexed yet. Refresh and retry."}
            finally{selectionBusy=false}
        }
    }
    val picked=results.filter{it.version in selectedVersions}
    val canOperate=!selectionBusy&&!selectionRestoring&&((selectedBulk?.count?:0)>0||picked.isNotEmpty()&&picked.size==selectedVersions.size)
    LaunchedEffect(selectedVersions,results.size,current.map{it.canPage}){
        if(selectedVersions.isNotEmpty()&&picked.size<selectedVersions.size)page()
    }
    fun finishSelection(changedRows:List<FolderMatch>){
        if(!isCurrent())return
        departed=departed+changedRows.map{it.selectionRow}
        clearSelection()
        searches.filter{it.serves(query)&&it.recheckAccess()}.forEach{it.search(query.term)}
    }
    fun act(mode:String){
        val activity=context as? android.app.Activity?:return
        if(!canOperate||!isCurrent())return
        val issued=selectedBulk
        if(issued!=null){
            NexusCloudTreeActions.showBulk(activity,issued,requestedMode=mode,updated={selectedBulk=it},changed={
                finishSelection(if(mode=="Copy")emptyList()else results.filter{it.version in bulkVisible})
            });return
        }
        val exact=picked.mapNotNull{row->row.objectId.toLongOrNull()?.takeIf{it>0&&row.modified>0&&row.size>=0}?.let{
            NexusCloudTreeOrganization.Pick(row.account.scope,row.path,it,false,row.size,row.modified,row.checksum)
        }}
        if(exact.size!=picked.size||exact.map{it.scope}.distinct().size!=1){selectionNote="Exact selected originals unavailable. Refresh and retry.";return}
        NexusCloudTreeActions.performSelected(activity,exact,picked.map{it.uri},mode){finishSelection(if(mode=="Copy")emptyList()else picked)}
    }
    var options by remember { mutableStateOf(false) }
    var showCoverage by remember(scopes,query.term){mutableStateOf(false)}
    Box(Modifier.fillMaxSize()){
    Column(Modifier.fillMaxSize().padding(horizontal = 4.dp)) {
        if(opening)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
        if(selectionError.isNotBlank())Row(verticalAlignment=Alignment.CenterVertically){
            Text(selectionError,Modifier.weight(1f),style=MaterialTheme.typography.bodySmall)
            TextButton(onClick={if(isCurrent()){selectionError="";failedSelection?.takeIf{it.serves(query)}?.refreshCatalogue();failedSelection=null}}){Text("Refresh")}
        }
        val single=affected.singleOrNull()
        val incomplete=failed||blocked>0||affected.isNotEmpty()||merged.conflicts.isNotEmpty()||orderProblem
        val detail=when{
            selectedAccounts.isEmpty()->"No connected account in this scope"
            single?.needsSession==true->single.account.label+" · verify access"
            merged.conflicts.isNotEmpty()->"Some results changed · refresh their folder"
            blocked>0->"Partial catalogue · $blocked pages blocked"
            failed||affected.any{it.problem.isNotBlank()||it.catalogueChanged}->"Some accounts are unavailable"
            partial->"Partial catalogue · showing indexed matches"
            orderProblem->"Result order changed · refresh"
            batchedOrder&&ordered?.hungry?.isNotEmpty()==true->"Checking the next ordered matches"
            indexing->if(pending>0)"Indexing · $pending folder pages pending" else "Indexing available folders"
            searching->"Searching connected accounts"
            selectedAccounts.size==1->selectedAccounts.first().label
            else->selectedAccounts.size.toString()+" connected accounts"
        }
        Text("GALLERY",Modifier.padding(start=16.dp,top=12.dp,bottom=8.dp),color=NexusVisual.muted,fontSize=11.sp)
        if(incomplete||searching||indexing)Row(Modifier.fillMaxWidth().padding(horizontal=16.dp),verticalAlignment=Alignment.CenterVertically){
            Text(detail,Modifier.weight(1f),style=MaterialTheme.typography.labelSmall,color=NexusVisual.muted)
            if(incomplete)TextButton(onClick=::retry,enabled=!searching){Text("Retry")}
        }
        BrowseReconnectAction(selectedAccounts){previous,verified->
            if(isCurrent()){
                if(verified.scope!=previous)onBrowseAccount(verified.scope)
                else searches.firstOrNull{it.account.scope==previous&&it.serves(query)}?.refreshCatalogue(false)?:run{connectionRetry++}
            }
        }
        if(selectedAccounts.isNotEmpty()&&results.isEmpty()&&!searching&&!building&&!failed&&!orderProblem&&
            merged.conflicts.isEmpty()&&current.none{it.hasMore}&&affected.none{it.problem.isNotBlank()}){
            Text(if(incomplete)"No matches in the indexed portion." else "No matching filenames",
                color=NexusVisual.muted,modifier=Modifier.padding(12.dp))
        }
        val more:@Composable ()->Unit={
            val canPage=if(batchedOrder)orderCanExpand else current.any{it.canPage}
            LaunchedEffect(query.term,canPage,current.map{it.rows.size},wanted){if(canPage)page()}
            if(canPage||searching)LinearProgressIndicator(Modifier.fillMaxWidth().padding(8.dp))
            Spacer(Modifier.height(64.dp))
        }
        val activity=context as? android.app.Activity
        // The image viewer owns a frozen exact sequence. Further indexed
        // search pages extend it without reordering already visited results.
        LaunchedEffect(selectedImage,results){
            if(selectedImage!=null){
                val known=imageSequence.mapTo(hashSetOf()){it.version}
                imageSequence.addAll(results.filter{it.mime.startsWith("image/")&&!it.directory&&known.add(it.version)})
            }
        }
        selectedImage?.let{chosen->
            val items=imageSequence.map{m->NexusGalleryItem(m.version,m.uri,m.mime,m.name,m.version,cloudChanged={
                if(isCurrent())searches.firstOrNull{it.account.scope==m.account.scope&&it.serves(query)}?.search(query.term)
            })}
            val entries=remember(imageSequence.toList()){imageSequence.associateBy{it.version}}
            NexusGalleryDialog(items,chosen,current.any{it.hasMore},searching,failed,
                onMore=::page,onRetry=::retry,onClose={selectedImage=null},pageProgress=current.map{it.rows.size},
                preview={entry->entries[entry.key]?.let{searchPreview(it)}})
        }
        fun open(match:FolderMatch,action:NexusSearchSelection.Action=NexusSearchSelection.Action.OPEN){
            if(selectionRestoring)return
            if(selectionActive||action==NexusSearchSelection.Action.FILE_ACTIONS){toggle(match);return}
            val source=searches.firstOrNull{it.account.scope==match.account.scope}?:return
            val row=match.selectionRow
            if(!isCurrent()||opening||!action.accepts(row,latestRows)||
                !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)||!source.recheckAccess())return
            if(action==NexusSearchSelection.Action.FILE_ACTIONS&&activity==null)return
            cardHandoff.cancel()
            selectionTasks.launch(start=kotlinx.coroutines.CoroutineStart.UNDISPATCHED){
                opening=true;selectionError="";failedSelection=null
                try{
                    val exact=runInterruptible(Dispatchers.IO){match.selection(context)}
                    if(!isCurrent()||!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))return@launch
                    check(source.recheckAccess()&&action.accepts(row,latestRows))
                    when(exact){
                        is NexusSearchTarget.Folder->onFolder(match.path,match.account.scope,exact.objectId)
                        is NexusSearchTarget.Original->if(action==NexusSearchSelection.Action.OPEN){
                            if(match.mime.startsWith("image/")){
                                fun beginImage(){
                                    imageSequence.clear();imageSequence.addAll(results.filter{!it.directory&&it.mime.startsWith("image/")})
                                    selectedImage=match.version
                                }
                                if(activity!=null&&NexusCardMarker.possible(match.mime,match.name)){
                                    val ticket=cardHandoff.begin()
                                    fun current()=cardHandoff.accepts(ticket)&&isCurrent()&&selectedImage==null&&
                                        action.accepts(row,latestRows)&&lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)
                                    NexusCardOpen.openIfCard(activity,exact.uri,match.name,Runnable{if(current())beginImage()},::current)
                                }else beginImage()
                            }else if(activity!=null&&(match.mime.startsWith("audio/")||match.mime.startsWith("video/"))){
                                val prepared=runInterruptible(Dispatchers.IO){NexusSearchPlayback.prepare(context,match,exact.uri,query,results)}
                                check(isCurrent()&&source.recheckAccess()&&action.accepts(row,latestRows)&&
                                    lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))
                                NexusFileOpen.openDeviceSnapshot(activity,prepared.item,prepared.token,-1L)
                            }else onOpen(exact.uri,match.mime,match.name,-1)
                        }else if(activity!=null&&!activity.isFinishing&&!activity.isDestroyed){
                            NexusFileDetails.showCloud(activity,exact.uri,match.mime,match.name){
                                if(isCurrent()){
                                    departed=departed+row
                                    // Read the updated catalogue for this account,
                                    // without restarting a provider-wide scan.
                                    if(source.serves(query)&&source.recheckAccess())source.search(query.term)
                                }
                            }
                        }
                    }
                }catch(cancelled:CancellationException){throw cancelled}
                catch(_:Exception){failedSelection=source;selectionError="Original changed or unavailable. Refresh this source."}
                finally{opening=false}
            }
        }
        var lastPrefetchedCount by remember(searches,query.term){mutableIntStateOf(-1)}
        val onVisible:(Int)->Unit={position->
            if(position>=0&&position>=results.size-6&&(!batchedOrder||
                    orderCanExpand&&lastPrefetchedCount!=results.size)){
                if(batchedOrder)lastPrefetchedCount=results.size
                page()
            }
        }
        if(category=="Videos"&&results.none{it.directory}){
            NexusTwoColumnVideoGrid(results,Modifier.weight(1f),keyOf={it.version},onVisible=onVisible,footer=more){match,_->
                NexusCloudVideoTile(match.name,match.uri,match.version,match.size,match.modified,
                    match.parent,match.page,match.objectId,match.version in selectedVersions||match.version in bulkVisible,{open(match)},{
                        open(match,NexusSearchSelection.Action.FILE_ACTIONS)
                    })
            }
        }else if(category=="Images"&&results.none{it.directory}){
            var density by remember{mutableIntStateOf(3)}
            NexusAdaptiveGallery(results,density,{density=it},Modifier.weight(1f),keyOf={it.version},
                onVisible=onVisible,footer=more,
                animationCandidate={match->NexusAnimatedTile.isGif(match.mime,match.name)&&
                    match.size>0&&match.modified>0&&(match.objectId.toLongOrNull()?:0L)>0L},
                allowAnimation=!opening&&!options&&!showCoverage&&!selectionActive){match,cell,ratio->
                val animate=LocalNexusAnimatedTile.current
                val preview=if(animate)null else searchPreview(match)
                preview?.let{bitmap->SideEffect{ratio(bitmap.width.toFloat()/bitmap.height)}}
                Box(cell.background(NexusVisual.imageBackdrop).combinedClickable(onClick={open(match)},onLongClick={toggle(match)}),contentAlignment=Alignment.Center){
                    if(animate)NexusAnimatedTile.Render(match.uri,match.name,Modifier.fillMaxSize(),ratio)
                    else if(preview!=null)Image(preview.asImageBitmap(),match.name,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                    else Text(match.name,color=NexusVisual.muted,maxLines=2,modifier=Modifier.padding(6.dp))
                    if(match.version in selectedVersions||match.version in bulkVisible)Text("✓",Modifier.align(Alignment.TopEnd).padding(10.dp),color=NexusVisual.text)
                }
            }
        }else{
            val list=rememberLazyListState()
            NexusRestoreListAnchor(list,results.map{it.version},"gallery-persistent:filename:"+query.term,
                current.none{it.hasMore||it.loading},current.any{it.canPage},::page)
            val last by remember{derivedStateOf{list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1}}
            LaunchedEffect(last,results.size){onVisible(last)}
            LazyColumn(state=list,modifier=Modifier.weight(1f),contentPadding=PaddingValues(horizontal=16.dp)){
                listItems(results,key={it.version}){match->
                    val preview=searchPreview(match)
                    Row(Modifier.fillMaxWidth().combinedClickable(onClick={open(match)},
                        onLongClick={toggle(match)}).padding(vertical=4.dp),
                        verticalAlignment=Alignment.CenterVertically){
                        Box(Modifier.width(72.dp).height(84.dp).background(NexusVisual.imageBackdrop),contentAlignment=Alignment.Center){
                            if(preview!=null)Image(preview.asImageBitmap(),null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
                            else NexusMediaGlyph(match.mime.substringBefore('/'),NexusVisual.muted,Modifier.size(24.dp))
                        }
                        Column(Modifier.weight(1f).padding(start=12.dp)){
                            Text(match.name,color=NexusVisual.text,maxLines=2,overflow=TextOverflow.Ellipsis)
                            Text(match.parent.trim('/').replace("/"," / "),color=NexusVisual.muted,fontSize=11.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                        }
                        if(match.version in selectedVersions||match.version in bulkVisible)Text("✓",Modifier.padding(8.dp),color=NexusVisual.text)
                    }
                }
                item{more()}
            }
        }
    }
    if(selectionActive){
        Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Black.copy(alpha=.88f),Color.Transparent)))
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top+WindowInsetsSides.Horizontal)).padding(6.dp),verticalAlignment=Alignment.CenterVertically){
            TextButton(onClick=::clearSelection,enabled=!selectionBusy){Text("×")}
            Text(selectionNote?:if(selectionBusy)"Preparing selection…" else if(selectedBulk!=null)"${selectedBulk?.count} indexed matches selected" else "${selectedVersions.size} selected",Modifier.weight(1f),color=NexusVisual.text)
            if(selectedBulk==null&&scopes.size==1&&category=="All")TextButton(onClick=::selectAll,enabled=!selectionBusy&&merged.conflicts.isEmpty()){Text("Select all")}
        }
        Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent,Color.Black.copy(alpha=.85f))))
            .navigationBarsPadding().padding(16.dp),horizontalArrangement=Arrangement.SpaceBetween){
            val issued=selectedBulk
            if(issued?.state in setOf("AUTHORIZED","RUNNING","PAUSED"))TextButton(onClick={act(issued?.mode?:"Copy")},enabled=canOperate){Text("Resume ${issued?.mode}")}
            else listOf("Copy","Move","Delete").forEach{mode->TextButton(onClick={act(mode)},enabled=canOperate){Text(mode,color=if(mode=="Delete")Color(0xffCF9FA3) else NexusVisual.text)}}
        }
    }
    }
}


/** Search results use the same exact source revision as folder browsing. */
@Composable
internal fun searchPreview(match:FolderMatch):Bitmap?{
    if(match.directory||(!match.book&&!match.mime.startsWith("image/")&&!match.mime.startsWith("video/")&&!match.mime.startsWith("audio/")&&!NexusMediaPreviews.optionalVisual(match.name)))return null
    val context=LocalContext.current.applicationContext
    val restored=NexusPreviewRestoration.version(match.uri).toString()+":"+NexusMediaPreviews.modelEpoch(match.path)
    val warm=remember(match.version,restored){
        NexusMediaPreviews.cachedCloud(context,match.account.scope,match.path,match.size,
            match.modified,match.objectId,match.book,match.checksum)
    }
    val preview by key(match.version,restored){produceState<Bitmap?>(warm,match.version,restored){
        if(match.book){
            if(warm==null)NexusMediaPreviews.awaitPrepared(context,match.uri,true,match.size,match.modified,match.objectId){value=it}
        }else{
            NexusMediaPreviews.progressive(context,match.uri,match.version,match.size,match.modified,
                match.parent,match.page,match.objectId,warm,allowOriginal=false){value=it}
        }
    }}
    return preview
}
