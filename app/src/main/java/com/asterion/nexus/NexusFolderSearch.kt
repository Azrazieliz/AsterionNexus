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
    val selectedAccounts=accounts.distinctBy{it.scope}
    val scopes=selectedAccounts.map{it.scope}
    val viewPrefs=remember(context){context.getSharedPreferences("nexus_library_search_views",Context.MODE_PRIVATE)}
    var order by androidx.compose.runtime.saveable.rememberSaveable{mutableStateOf(viewPrefs.getString("order","Relevance")?.takeIf{it=="Relevance"||it in NexusFolderViewPolicy.orders.drop(1)}?:"Relevance")}
    var filterName by androidx.compose.runtime.saveable.rememberSaveable{mutableStateOf(viewPrefs.getString("name","").orEmpty())}
    var filterMinimum by androidx.compose.runtime.saveable.rememberSaveable{mutableStateOf(viewPrefs.getString("minimum","").orEmpty())}
    var filterMaximum by androidx.compose.runtime.saveable.rememberSaveable{mutableStateOf(viewPrefs.getString("maximum","").orEmpty())}
    val filter=NexusFolderMetadataFilter(filterName,filterMinimum.toLongOrNull(),filterMaximum.toLongOrNull())
    var filterDialog by remember(scopes,category){mutableStateOf(false)}
    if(filterDialog)key(scopes,category){NexusFolderMetadataFilterDialog(filter,{filterDialog=false}){value->
        filterName=value.name;filterMinimum=value.minimum?.toString().orEmpty();filterMaximum=value.maximum?.toString().orEmpty()
    }}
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
            if((!match.directory&&match.size<0)||!filter.accepts(match.name,match.size,match.directory))null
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
    var choosingEpisodes by remember(query.term,searches){mutableStateOf(false)}
    var selectedEpisodes by remember(query.term,searches){mutableStateOf(emptyList<NexusSearchSelection.Row>())}
    var assemblyError by remember(query.term,searches){mutableStateOf("")}
    fun leaveEpisodeSelection(){choosingEpisodes=false;selectedEpisodes=emptyList();assemblyError=""}
    androidx.activity.compose.BackHandler(enabled=opening||choosingEpisodes){
        if(opening)selectionTasks.coroutineContext.cancelChildren() else leaveEpisodeSelection()
    }
    fun returnToFolder(){
        selectionTasks.coroutineContext.cancelChildren()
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
        NexusSearchReadout(results.size,detail,incomplete,searching||indexing,showCoverage,{showCoverage=!showCoverage}){
            if(!showCoverage&&merged.conflicts.isNotEmpty())TextButton(onClick=::returnToFolder){Text("Back to folder")}
            else if(!showCoverage&&orderProblem)TextButton(enabled=!searching,onClick={
                if(isCurrent())current.forEach{it.search(query.term)}
            }){Text("Refresh")}
            else if(!showCoverage&&incomplete)TextButton(enabled=!searching,onClick={retry()}){Text("Retry")}
        }
        if(filter.active||order!="Relevance")Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),
            verticalAlignment=Alignment.CenterVertically){
            val applied=buildList{
                if(filter.name.isNotEmpty())add("Filename")
                if(filter.minimum!=null||filter.maximum!=null)add("File size")
            }
            Text(listOfNotNull(applied.takeIf{it.isNotEmpty()}?.joinToString(" and ")?.let{"Filtered by "+it},
                order.takeUnless{it=="Relevance"}).joinToString(" · "),modifier=Modifier.weight(1f),
                color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall)
            if(filter.active)TextButton(onClick={filterName="";filterMinimum="";filterMaximum=""}){Text("Clear filters")}
        }
        // Retry only refreshes a catalogue. Make sign-in independently reachable
        // for prior persisted errors, failed account readers and partial matches.
        BrowseReconnectAction(selectedAccounts){previous,verified->
            if(isCurrent()){
                if(verified.scope!=previous)onBrowseAccount(verified.scope)
                else searches.firstOrNull{it.account.scope==previous&&it.serves(query)}?.refreshCatalogue(false)?:run{connectionRetry++}
            }
        }
        if(showCoverage)Column(Modifier.fillMaxWidth().heightIn(max=180.dp).verticalScroll(rememberScrollState())){
            if(merged.conflicts.isNotEmpty()){
                Text("${merged.conflicts.size} conflicting paths not shown. Return to the folder and refresh its listing.",
                    color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
                TextButton(onClick=::returnToFolder){Text("Back to folder")}
            }
            searches.forEach{search->
                Row(Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=4.dp),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){
                        Text(search.account.label,style=MaterialTheme.typography.titleSmall)
                        Text(search.coverage.caption(),color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall)
                        if(search in affected)Text(search.problem.ifBlank{
                            search.coverageGap?.explanation?:"Catalogue changed; refresh results"
                        },
                            color=MaterialTheme.colorScheme.error,style=MaterialTheme.typography.bodySmall)
                    }
                    TextButton(enabled=!search.loading&&(search.serves(query)||search.accessLost),onClick={
                        if(isCurrent()){
                            if(!search.serves(query)){if(search.accessLost)search.search(query.term)}
                            else if(search in affected)search.retryResults() else search.refreshCatalogue()
                        }
                    }){
                        Text(if(search in affected)"Retry" else "Refresh")
                    }
                }
            }
            if(searches.size!=selectedAccounts.size&&!searching)TextButton(onClick={connectionRetry++}){
                Text("Retry unavailable accounts")
            }
        }
        if(selectedAccounts.isNotEmpty()&&results.isEmpty()&&!searching&&!building&&!failed&&!orderProblem&&
            merged.conflicts.isEmpty()&&current.none{it.hasMore}&&affected.none{it.problem.isNotBlank()}){
            Text(if(incomplete)"No matches in the indexed portion." else "No matching files",
                color=NexusVisual.muted,modifier=Modifier.padding(12.dp))
        }
        val more:@Composable ()->Unit={
            if(if(batchedOrder)orderCanExpand else current.any{it.canPage})TextButton(onClick=::page){
                Text("Load more results")
            }
            Spacer(Modifier.height(64.dp))
        }
        val activity=context as? android.app.Activity
        fun chooseEpisode(match:FolderMatch){
            if(!isCurrent()||!choosingEpisodes||opening)return
            selectedEpisodes=NexusSearchEpisodes.toggle(selectedEpisodes,match.selectionRow,latestRows)
            assemblyError=""
        }
        fun assemble(){
            val owner=activity?:return
            if(!isCurrent()||!choosingEpisodes||opening)return
            val pinned=NexusSearchEpisodes.capture(selectedEpisodes,latestRows)?:return
            val selectionKeys=pinned.toHashSet()
            val displayed=results.asSequence().filter{it.selectionRow in selectionKeys}.groupBy{it.selectionRow}
            val entries=pinned.map{row->displayed[row]?.singleOrNull()?:return}
            val scopes=pinned.map{it.scope}.toSet()
            val readers=searches.filter{it.account.scope in scopes}
            fun current()=isCurrent()&&choosingEpisodes&&!owner.isFinishing&&!owner.isDestroyed&&
                lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)&&
                NexusSearchEpisodes.stillSelected(pinned,selectedEpisodes,latestRows)&&
                readers.map{it.account.scope}.toSet()==scopes&&readers.all{it.recheckAccess()}
            if(!current())return
            selectionTasks.launch(start=kotlinx.coroutines.CoroutineStart.UNDISPATCHED){
                opening=true;assemblyError=""
                try{
                    val originals=runInterruptible(Dispatchers.IO){
                        entries.map{match->
                            if(Thread.currentThread().isInterrupted)throw InterruptedException()
                            val exact=match.selection(context) as NexusSearchTarget.Original
                            NexusFileOpen.PlaybackItem(exact.uri,match.mime,match.name,exact.uri.toString())
                        }
                    }
                    if(!current()){
                        if(isCurrent()&&choosingEpisodes)assemblyError="Selected originals changed. Review the selection and try again."
                        return@launch
                    }
                    NexusVideoCloudEdit.openAssembly(owner,originals,entries.map{it.account.label+" · "+it.parent}){
                        selectionTasks.isActive&&current()
                    }
                }catch(cancelled:CancellationException){throw cancelled}
                catch(_:Exception){
                    if(isCurrent()&&choosingEpisodes)assemblyError="Could not verify every selected video. Check TeraBox access and try again."
                }finally{opening=false}
            }
        }
        if(choosingEpisodes){
            val missing=selectedEpisodes.count{it !in displayedRows}
            NexusSelectionBar("search-episodes:"+query.term,
                if(missing>0)"$missing selections changed or are unavailable" else "${selectedEpisodes.size} videos selected",
                Modifier.fillMaxWidth().padding(horizontal=8.dp,vertical=4.dp),
                NexusSelectionAction("Assemble episodes",!opening&&NexusSearchEpisodes.capture(selectedEpisodes,displayedRows)!=null,::assemble),
                options=buildList{
                    if(missing>0)add(NexusSelectionAction("Keep only visible selections",!opening){
                        if(isCurrent()&&choosingEpisodes){selectedEpisodes=selectedEpisodes.filter{it in latestRows};assemblyError=""}
                    })
                    if(opening)add(NexusSelectionAction("Cancel checking originals"){
                        selectionTasks.coroutineContext.cancelChildren()
                    })
                },onClear={if(opening)selectionTasks.coroutineContext.cancelChildren() else leaveEpisodeSelection()})
            if(assemblyError.isNotBlank())Text(assemblyError,Modifier.padding(horizontal=8.dp),color=MaterialTheme.colorScheme.error)
        }
        fun open(match:FolderMatch,action:NexusSearchSelection.Action=NexusSearchSelection.Action.OPEN){
            val source=searches.firstOrNull{it.account.scope==match.account.scope}?:return
            val row=match.selectionRow
            if(!isCurrent()||choosingEpisodes||opening||!action.accepts(row,latestRows)||
                !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED)||!source.recheckAccess())return
            if(action==NexusSearchSelection.Action.FILE_ACTIONS&&activity==null)return
            selectionTasks.launch(start=kotlinx.coroutines.CoroutineStart.UNDISPATCHED){
                opening=true;selectionError="";failedSelection=null
                try{
                    val exact=runInterruptible(Dispatchers.IO){match.selection(context)}
                    if(!isCurrent()||!lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.RESUMED))return@launch
                    check(source.recheckAccess()&&action.accepts(row,latestRows))
                    when(exact){
                        is NexusSearchTarget.Folder->onFolder(match.path,match.account.scope,exact.objectId)
                        is NexusSearchTarget.Original->if(action==NexusSearchSelection.Action.OPEN){
                            onOpen(exact.uri,match.mime,match.name,-1)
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
        if(!choosingEpisodes&&category=="Videos"&&results.none{it.directory}){
            NexusTwoColumnVideoGrid(results,Modifier.weight(1f),keyOf={it.version},onVisible=onVisible,footer=more){match,_->
                NexusCloudVideoTile(match.name,match.uri,match.version,match.size,match.modified,
                    match.parent,match.page,match.objectId,false,{open(match)},{
                        open(match,NexusSearchSelection.Action.FILE_ACTIONS)
                    })
            }
        }else if(!choosingEpisodes&&category=="Images"&&results.none{it.directory}){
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
                val displayed=if(choosingEpisodes)results.filter{NexusSearchEpisodes.isEpisode(it.selectionRow)} else results
                items(displayed,key={it.version},span={match->GridItemSpan(if(NexusFederationPolicy.contentKind(match.directory,match.mime,match.book) in setOf("Image","Video","Book"))1 else maxLineSpan)}){match->
                    val preview=searchPreview(match)
                    val kind=NexusFederationPolicy.contentKind(match.directory,match.mime,match.book)
                    NexusSearchOriginal(match.name,kind,match.account.label,match.parent,match.mime,match.size,
                        FgCloudRevision.canonicalMillis(match.modified),preview,true,
                        onOpen={if(choosingEpisodes)chooseEpisode(match) else open(match)},
                        fileActions=if(choosingEpisodes||match.directory||activity==null)null else ({
                            open(match,NexusSearchSelection.Action.FILE_ACTIONS)
                        }),selection=if(choosingEpisodes)match.selectionRow in selectedEpisodes else null)
                }
                item(span={GridItemSpan(maxLineSpan)}){Column{more()}}
            }
        }
    }
    NexusFloatingPill(Modifier.align(Alignment.BottomStart).padding(6.dp)){
        NexusFloatingAction("Folder","Return to current folder",::returnToFolder)
        Box{
            NexusFloatingAction("More","Sort and filter search"){options=true}
            androidx.compose.material3.DropdownMenu(expanded=options,onDismissRequest={options=false}){
                if(!choosingEpisodes&&context is android.app.Activity&&results.any{NexusSearchEpisodes.isEpisode(it.selectionRow)})
                    DropdownMenuItem(text={Text("Select videos to assemble")},enabled=!opening,onClick={
                        options=false
                        if(isCurrent())choosingEpisodes=true
                    })
                androidx.compose.material3.DropdownMenuItem(text={Text(if(filter.active)"Edit active filter" else "Filter results")},onClick={options=false;filterDialog=true})
                if(filter.active)androidx.compose.material3.DropdownMenuItem(text={Text("Clear filter")},onClick={options=false;filterName="";filterMinimum="";filterMaximum=""})
                (listOf("Relevance")+NexusFolderViewPolicy.orders.drop(1)).forEach{choice->
                    androidx.compose.material3.DropdownMenuItem(text={Text(choice)},
                        trailingIcon=if(order==choice){{NexusActionMark("Review",NexusVisual.silver,18)}}else null,
                        onClick={order=choice;options=false})
                }
                if(current.any{it.catalogueChanged})androidx.compose.material3.DropdownMenuItem(
                    text={Text("Update results")},onClick={options=false;if(isCurrent())current.forEach{if(it.serves(query))it.search(query.term)}})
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
            match.modified,match.objectId,match.book)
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
