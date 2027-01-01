package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import android.util.LruCache
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.combinedClickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.grid.GridCells
import androidx.compose.foundation.lazy.grid.LazyVerticalGrid
import androidx.compose.foundation.lazy.grid.items
import androidx.compose.foundation.lazy.grid.rememberLazyGridState
import androidx.compose.foundation.lazy.items as rowItems
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.lazy.staggeredgrid.LazyVerticalStaggeredGrid
import androidx.compose.foundation.lazy.staggeredgrid.StaggeredGridCells
import androidx.compose.foundation.lazy.staggeredgrid.items as staggeredItems
import androidx.compose.foundation.lazy.staggeredgrid.rememberLazyStaggeredGridState
import androidx.compose.foundation.pager.HorizontalPager
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.draw.clip
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.openlocal.office.core.FgRounderOriginalPreviews
import com.openlocal.office.core.FgCloudRevision
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.ReaderCovers
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.supervisorScope
import org.json.JSONArray
import java.util.concurrent.ConcurrentHashMap

internal data class CloudMedia(
    val scope: String,
    val name: String,
    val path: String,
    val parent: String,
    val size: Long,
    val modified: Long,
    val listingPage: Int,
    val folder: Boolean,
    val objectId: String,
    val checksum: String?
) {
    val key = "$scope:$path"
    val version = "$key:$objectId:$size:$modified" + (checksum?.let{":$it"}?:"")
    val stableIdentity get()=NexusLinkedAnchorPolicy.identity(scope,objectId,version)
    val mime get() = FgTeraboxClient.mime(name)
    val uri get() = FgTeraboxDocumentsProvider.uriForAccountVersion(scope,path,size,objectId,modified,checksum)
    fun playbackItem() = NexusCloudPlaybackCursor.playbackItem(scope,path,name,size,modified,objectId,checksum)
}

private class CloudDirectory(val physicalKey:String) {
    private val pages = linkedMapOf<Pair<String, Int>, List<CloudMedia>>()
    private val present = hashSetOf<String>()
    private val providerBoundaries = mutableMapOf<Pair<String,Int>,String>()
    fun playbackCursor(item:CloudMedia,path:String,query:String,order:String,filter:NexusFolderMetadataFilter,
                       folderId:Long?):NexusCloudPlaybackCursor?{
        val page=errors[item.scope]?:next[item.scope]?:return null
        if(page<=0)return null
        val keyset=indexed[item.scope]
        val boundary=if(keyset==null)providerBoundaries[item.scope to page-1] else ""
        if(keyset==null&&(page<2||boundary.isNullOrBlank()))return null
        if(keyset!=null&&keyset.after.isNullOrBlank())return null
        return NexusCloudPlaybackCursor(item.scope,path,query,item.mime.substringBefore('/'),
            page,keyset?.generation?:0,keyset?.after.orEmpty(),boundary.orEmpty(),
            if(keyset==null)"" else order,filter.name,filter.minimum,filter.maximum,
            folderId=folderId,foldedFilenameQuery=true)
    }
    val folders = mutableStateListOf<CloudMedia>()
    val files = mutableStateListOf<CloudMedia>()
    val next = mutableStateMapOf<String, Int>()
    val errors = mutableStateMapOf<String, Int>()
    val refreshErrors = mutableStateMapOf<String, Int>()
    data class IndexedCursor(val generation:Int,val after:String?,val revision:Long,val snapshot:String?)
    val indexed = mutableMapOf<String,IndexedCursor>()
    fun hasPage(account:String,page:Int)=pages.containsKey(account to page)
    fun firstProviderBoundary(account:String)=providerBoundaries[account to 1]
    fun loadedPageCount(account:String)=pages.keys.count{it.first==account}.coerceAtLeast(1)
    val failures = mutableStateMapOf<String,String>()
    fun recovered(account:String){
        errors.remove(account)
        refreshErrors.remove(account)
        failures.remove(account)
    }
    var busy by mutableStateOf(false)
    val cachedRows get() = folders.size + files.size

    private fun records(account:String,path:String,page:Int,raw:JSONArray):List<CloudMedia> = buildList {
            for (index in 0 until raw.length()) {
                val entry = raw.optJSONObject(index) ?: continue
                val child = entry.optString("path")
                if (!NexusFolderPolicy.directChild(path, child)) continue
                val type=FgCloudRevision.number(entry,"isdir",-1L)
                if(type!=0L&&type!=1L)continue
                val directory=type==1L
                val size=FgCloudRevision.number(entry,"size",-1L)
                val id=if(entry.isNull("fs_id"))0L else FgCloudRevision.number(entry,"fs_id",-1L)
                if(id<0L)continue
                if (!directory && size < 0L) continue
                add(CloudMedia(account, entry.optString("server_filename", child.substringAfterLast('/')),
                    child,path,size,FgCloudRevision.fromProviderSeconds(FgCloudRevision.number(entry,"server_mtime",0L)),
                    page,directory,id.toString(),FgCloudRevision.checksum(entry.opt("md5") as? String)))
            }
        }
    data class ProviderPage(val records:List<CloudMedia>,val boundary:String,val hasMore:Boolean)

    // Convert each wire page on the listing worker. The refresh transaction
    // stages compact records and boundaries, not whole provider JSON graphs.
    fun prepareProviderPage(account:String,path:String,page:Int,raw:JSONArray):ProviderPage{
        val boundary=NexusCloudPlaybackCursor.providerFingerprint(path,raw)
        val entries=records(account,path,page,raw)
        if(entries.size!=raw.length())throw java.io.IOException("Incomplete directory metadata; retained window preserved")
        return ProviderPage(entries,boundary,raw.length()>=FgTeraboxClient.pageSize())
    }

    fun update(account:String,page:Int,prepared:ProviderPage,refresh:Boolean=false){
        updateRecords(account,page,prepared.records,prepared.hasMore,refresh)
        if(refresh&&page==1)providerBoundaries.keys.removeAll{it.first==account}
        providerBoundaries[account to page]=prepared.boundary
    }

    /** Replace a provider window only after all of its refreshed pages have
     * arrived and been validated. Never mix offsets from old and new pages. */
    fun replaceProvider(account:String,replacement:List<ProviderPage>){
        require(replacement.isNotEmpty())
        pages.keys.removeAll{it.first==account}
        providerBoundaries.keys.removeAll{it.first==account}
        replacement.forEachIndexed{index,page->
            pages[account to index+1]=page.records
            providerBoundaries[account to index+1]=page.boundary
        }
        indexed.remove(account)
        next[account]=if(replacement.last().hasMore)replacement.size+1 else 0
        present.clear();folders.clear();files.clear()
        pages.values.forEach(::append)
    }

    fun updateIndexed(account:String,page:Int,
        retained:com.openlocal.office.core.FgTeraboxSearchIndex.RetainedDirectoryPage,refresh:Boolean=false){
        val records=retained.rows.map{row->
            CloudMedia(account,row.name,row.path,row.parent,row.size,row.modified,row.page,
                row.kind=="folder",row.objectId,row.checksum)
        }
        updateRecords(account,page,records,retained.nextAfter!=null,refresh)
        indexed[account]=IndexedCursor(retained.generation,retained.nextAfter,retained.directoryRevision,retained.snapshotCursor)
    }

    /** A cold reopen or local catalogue revision change never replaces an
     * indexed keyset with provider offsets. Publish a complete local window
     * in one step and preserve the previous one on interruption. */
    fun replaceIndexed(account:String,replacement:List<com.openlocal.office.core.FgTeraboxSearchIndex.RetainedDirectoryPage>){
        require(replacement.isNotEmpty())
        val first=replacement.first()
        require(replacement.all{it.generation==first.generation&&it.directoryRevision==first.directoryRevision})
        pages.keys.removeAll{it.first==account}
        providerBoundaries.keys.removeAll{it.first==account}
        replacement.forEachIndexed{number,page->
            pages[account to number+1]=page.rows.map{row->
                CloudMedia(account,row.name,row.path,row.parent,row.size,row.modified,row.page,
                    row.kind=="folder",row.objectId,row.checksum)
            }
        }
        val last=replacement.last()
        indexed[account]=IndexedCursor(last.generation,last.nextAfter,last.directoryRevision,last.snapshotCursor)
        next[account]=if(last.nextAfter==null)0 else replacement.size+1
        present.clear();folders.clear();files.clear()
        pages.values.forEach(::append)
    }

    private fun updateRecords(account:String,page:Int,records:List<CloudMedia>,more:Boolean,refresh:Boolean){
        val prior=if(!refresh&&!hasPage(account,page))present else
            pages.filterKeys{(scope,number)->scope==account&&number!=page&&!(refresh&&page==1)}
                .values.flatten().map{it.key}
        NexusFolderViewPolicy.requireDisjoint(prior,records.map{it.key})
        if (refresh && page == 1) pages.keys.removeAll { it.first == account && it.second > 1 }
        val replaced = pages.put(account to page, records)
        if (replaced == null && !refresh) append(records)
        else if (replaced != records || refresh) {
            present.clear()
            folders.clear()
            files.clear()
            pages.values.forEach(::append)
        }
        next[account] = if (more) page + 1 else 0
    }

    private fun append(records: List<CloudMedia>) {
        val fresh = records.filter { present.add(it.key) }
        folders.addAll(fresh.filter { it.folder })
        files.addAll(fresh.filter { !it.folder })
    }
}

@OptIn(ExperimentalFoundationApi::class, ExperimentalLayoutApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@Composable
internal fun NexusCloudMediaPane(
    category: String,
    query: String,
    previewEnabled: Boolean,
    accountScope: String,
    onOpen: (Uri, String, String, Int) -> Unit,
    handoff:NexusHomeHandoff,
    onCategory: (String) -> Unit,
    onAccount: (String) -> Unit = {},
    requestedFolder:NexusFolderRequest?=null,
    onFolderRequestConsumed:()->Unit={},
    searchVisible:Boolean,
    onClearQuery: () -> Unit,
    onSeries:(String,String,String)->Unit = {_,_,_->},
    onManageSources: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as Activity
    val cloudAccess=rememberNexusCloudAccess(controls=false,active=previewEnabled)?:return
    val access=cloudAccess.snapshot?:return
    val accounts=access.accounts
    var connectOpen by rememberSaveable{mutableStateOf(false)}
    val connectionScope=rememberCoroutineScope()
    if(connectOpen)FilesystemConnection(dismiss={connectOpen=false},connected={
        connectOpen=false
        connectionScope.launch{cloudAccess.refresh()}
    })
    val preferences = remember(context) { context.getSharedPreferences("nexus_folder_views", Context.MODE_PRIVATE) }
    val folderKey = "folder:$accountScope"
    val ownerKey = "scope:$accountScope"
    val identityKey = "folder_id:$accountScope"
    var folder by rememberSaveable(accountScope) {
        mutableStateOf(preferences.getString(folderKey, preferences.getString("folder:Gallery:$accountScope", "/")) ?: "/")
    }
    var folderScope by rememberSaveable(accountScope) {
        mutableStateOf(preferences.getString(ownerKey, preferences.getString("scope:Gallery:$accountScope", "")) ?: "")
    }
    var observedFolderId by rememberSaveable(accountScope){
        mutableLongStateOf(preferences.getLong(identityKey,0L))
    }
    var density by rememberSaveable { mutableIntStateOf(NexusGalleryPreferences.density(context)) }
    LaunchedEffect(density){preferences.edit().putInt("gallery_density",density).apply()}
    val accountIds = accounts.map { it.scope }
    val browse = NexusFolderPolicy.browseScope(accountScope,folderScope,folder,accountIds.toSet())
    val activeAccount = browse.owner
    val path = browse.path
    val selected = if(!browse.available)emptyList() else accounts.filter {
        activeAccount.isEmpty() || it.scope == activeAccount
    }
    val selectedIds = selected.map { it.scope }
    val labels = selected.associate { it.scope to it.label }
    // A disconnected account retains its own state key; it cannot inherit
    // an unrelated account's root or selection state.
    val viewKey=org.json.JSONArray(listOf(activeAccount,path)).toString()
    var viewOrder by rememberSaveable(viewKey){mutableStateOf(preferences.getString("order:$viewKey","Folder order")
        ?.takeIf{it in NexusGalleryProjection.orders}?:"Folder order")}
    var filterDraft by rememberSaveable(viewKey){mutableStateOf(preferences.getString("canonical_filter:$viewKey","").orEmpty())}
    var shuffleSeed by rememberSaveable(viewKey){mutableLongStateOf(preferences.getLong("shuffle:$viewKey",0L))}
    val metadataFilter=NexusGalleryFilter.decode(filterDraft)
    LaunchedEffect(viewKey,viewOrder,filterDraft,shuffleSeed){
        preferences.edit().putString("order:$viewKey",viewOrder).putString("canonical_filter:$viewKey",filterDraft)
            .putLong("shuffle:$viewKey",shuffleSeed).remove("name:$viewKey").remove("minimum:$viewKey").remove("maximum:$viewKey").apply()
    }
    val defaultView=viewOrder=="Folder order"&&!metadataFilter.active
    // A replacement directory at the same path must not inherit the old
    // selection, thumbnail samples, held pages or playback frontier.
    val folderId=observedFolderId.takeIf{it>0&&path!="/"&&folder==path&&folderScope==activeAccount}
    val physical=if(browse.available)listOf(path)+selectedIds+listOfNotNull(folderId?.let{"id:$it"})
        else listOf("unavailable",path,activeAccount)
    val physicalKey=org.json.JSONArray(physical).toString()
    // A draft belongs to this physical folder, including its selected
    // account and any verified replacement ID. Relayout is not a new edit.
    var filterDialog by key(physicalKey){rememberSaveable{mutableStateOf(false)}}
    val rootChrome=LocalNexusGalleryRoot.current
    val entryChrome=LocalNexusRequestChrome.current
    LaunchedEffect(path,activeAccount){entryChrome()}
    DisposableEffect(path,rootChrome){rootChrome(path=="/");onDispose{rootChrome(true)}}
    val directoryKey=if(defaultView)physicalKey else org.json.JSONArray(
        physical+listOf(viewOrder,filterDraft,shuffleSeed.toString())).toString()
    // Keep separate scroll anchors for each sort/filter. Presentation and
    // verified preview identities belong to the folder, not to its ordering.
    var gallerySelection by rememberSaveable(directoryKey){mutableStateOf<String?>(null)}
    var gallerySnapshot by rememberSaveable(directoryKey){mutableStateOf<String?>(null)}
    val bannerDay=rememberNexusBannerDay(physicalKey,gallerySelection!=null)
    var coverView by rememberSaveable(physicalKey){mutableStateOf<Boolean?>(null)}
    var videoFeed by rememberSaveable(physicalKey){mutableStateOf(NexusGalleryPreferences.videoFeed(context))}
    // Restoring a saved folder/view is not a request to stream originals.
    var feedPlaybackRequested by remember(physicalKey){mutableStateOf(false)}
    // A settings change updates the visible folder immediately. Unrelated
    // reader changes must not erase a local folder presentation override.
    val settingsRevision=NexusGalleryPreferences.changeRevision()
    var lastDensitySetting by remember(context){mutableIntStateOf(NexusGalleryPreferences.density(context))}
    var lastCoverSetting by remember(context){mutableStateOf(NexusGalleryPreferences.bookCovers(context))}
    var lastFeedSetting by remember(context){mutableStateOf(NexusGalleryPreferences.videoFeed(context))}
    LaunchedEffect(settingsRevision){
        val nextDensity=NexusGalleryPreferences.density(context)
        val nextCovers=NexusGalleryPreferences.bookCovers(context)
        val nextFeed=NexusGalleryPreferences.videoFeed(context)
        if(lastDensitySetting!=nextDensity)density=nextDensity
        if(lastCoverSetting!=nextCovers)coverView=null
        if(lastFeedSetting!=nextFeed){videoFeed=nextFeed;feedPlaybackRequested=false}
        lastDensitySetting=nextDensity;lastCoverSetting=nextCovers;lastFeedSetting=nextFeed
    }
    var retainedLayout by remember(physicalKey){mutableStateOf<NexusFolderPolicy.PhysicalLayout?>(null)}
    var sampleEpoch by remember(physicalKey){mutableIntStateOf(0)}
    val samples=remember(physicalKey,sampleEpoch){LruCache<String,CloudMedia>(256)}
    fun retainedPage(index:com.openlocal.office.core.FgTeraboxSearchIndex,after:String,generation:Int):
            com.openlocal.office.core.FgTeraboxSearchIndex.RetainedDirectoryPage? {
        folderId?.let{index.requireCompatibleFolder(path,it)}
        val frozen=if(after.isNotEmpty()&&NexusGalleryProjection.isCursor(after))after else
            if(after.isEmpty()&&gallerySelection!=null)gallerySnapshot else null
        val owner=activeAccount.ifBlank{selectedIds.singleOrNull().orEmpty()}
        return (if(frozen!=null)NexusGalleryProjection.read(context,owner,path,frozen,FgTeraboxClient.pageSize())
            else if(defaultView)index.retainedDirectoryView(path,after,FgTeraboxClient.pageSize(),generation,"Folder order","",null,null)
            else NexusGalleryProjection.page(context,index,owner,path,after,generation,
                FgTeraboxClient.pageSize(),viewOrder,metadataFilter,shuffleSeed)).also{
            folderId?.let{id->index.requireCompatibleFolder(path,id)}
        }
    }
    val folderStates = rememberSaveableStateHolder()
    val recentDirectories = remember(context, accountIds) {
        LinkedHashMap<String,CloudDirectory>(8,.75f,true)
    }
    var savedFolders by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    val directory = remember(recentDirectories,directoryKey) {
        val reusable=recentDirectories.entries.lastOrNull{(_,candidate)->
            candidate.physicalKey==physicalKey&&!candidate.busy&&
                NexusFolderViewPolicy.reusableProviderWindow(selectedIds,candidate.next,candidate.indexed.keys,
                    candidate.errors.isNotEmpty()||candidate.refreshErrors.isNotEmpty())
        }?.key
        val selectedKey=if(directoryKey in recentDirectories)directoryKey else reusable?:directoryKey
        recentDirectories.getOrPut(selectedKey) { CloudDirectory(physicalKey) }.also {
            // Retain a small, bounded working set of real metadata pages so
            // parent navigation does not discard the user's browsing anchor.
            while(recentDirectories.size>1 && (recentDirectories.size>6 ||
                    recentDirectories.values.sumOf { entry->entry.cachedRows.toLong() }>4096L)){
                recentDirectories.remove(recentDirectories.keys.first())
            }
        }
    }
    LaunchedEffect(directoryKey) {
        val retained=ArrayList(savedFolders.filterNot { it==directoryKey }+directoryKey)
        while(retained.size>6)folderStates.removeState(retained.removeAt(0))
        savedFolders=retained
    }
    val clients = remember(context, accountIds) { ConcurrentHashMap<String, FgTeraboxClient>() }
    val previewDispatcher = remember { Dispatchers.IO.limitedParallelism(2) }
    val listingDispatcher = remember { Dispatchers.IO.limitedParallelism(3) }
    val scope = rememberCoroutineScope()
    var paging by remember(directory) { mutableStateOf<Job?>(null) }
    DisposableEffect(directory) { onDispose { paging?.cancel() } }

    fun navigate(target: String, owner: String, observed:Long?=null,backwards:Boolean=false) {
        handoff.cancel()
        val changed=folder!=target||folderScope!=owner
        if(searchVisible||query.isNotBlank())onClearQuery()
        observedFolderId=when{
            target=="/"||owner.isBlank()->0L
            observed!=null&&observed>0L->observed
            backwards&&owner==activeAccount&&changed->
                NexusFolderRequest.ancestorId(savedFolders,owner,path,target)?:0L
            // Reopening a path-only shortcut must also clear the old
            // object when already displaying an identical path.
            !backwards||changed->0L
            else->observedFolderId
        }
        folder = target
        folderScope = owner
        preferences.edit().putString(folderKey, target).putString(ownerKey, owner).putLong(identityKey,observedFolderId).apply()
        if(changed&&owner in accountIds)NexusFolderVisits.record(context,NexusFolderTarget(owner,target))
    }
    LaunchedEffect(requestedFolder,accountIds,accountScope){
        val request=requestedFolder?:return@LaunchedEffect
        val target=request.target
        if(target.scope in accountIds&&(accountScope.isEmpty()||accountScope==target.scope)&&NexusFolderVisits.valid(target)){
            navigate(target.path,target.scope,request.objectId)
        }else android.widget.Toast.makeText(context,"Folder connection unavailable",android.widget.Toast.LENGTH_SHORT).show()
        onFolderRequestConsumed()
    }
    // Never start a listing for the previous location while consuming a
    // pending jump (including after a rotation).
    if(requestedFolder!=null)return

    fun up() {
        val parent=NexusFolderPolicy.parentScope(accountScope,browse)
        navigate(parent.path,parent.owner,backwards=true)
    }

    // In aggregate browsing, reaching the top-level parent restores the
    // aggregate root. Explicit account selection keeps its own root.
    val back=NexusNavigationFrame.folderBack(searchVisible,query,
        path!="/"||accountScope.isEmpty()&&activeAccount.isNotEmpty())
    BackHandler(enabled=back!=NexusNavigationFrame.FolderBack.DEFER) {
        if(back==NexusNavigationFrame.FolderBack.CLOSE_SEARCH)onClearQuery() else up()
    }
    val cloudQuery=remember(query){NexusCloudFilenameQuery(query)}
    if (searchVisible && accounts.isNotEmpty()) {
        BackHandler { onClearQuery() }
        val searchableAccounts=accounts
        // Already browsed account-scoped metadata must not disappear just
        // because the recursive index has not reached that folder.
        val knownMatches=(directory.folders+directory.files).mapNotNull{item->
            val owner=searchableAccounts.firstOrNull{it.scope==item.scope}?:return@mapNotNull null
            if(item.folder||cloudQuery.rank(item.name)<0)return@mapNotNull null
            FolderMatch(owner,item.path,item.name,item.mime,item.size,item.folder,item.modified,
                item.objectId,item.parent,item.listingPage,item.checksum)
        }
        NexusFolderSearch(searchableAccounts, "All", cloudQuery, knownMatches=knownMatches,
            onBackToFolder = onClearQuery,
            onBrowseAccount = onAccount,
            onFolder = { target, owner, identity ->
                navigate(target,owner,identity)
            }, onOpen = onOpen)
        return
    }

    suspend fun loadPages(initial: Boolean = false, refresh: Boolean = false) {
        if (directory.busy || selected.isEmpty()) return
        directory.busy = true
        try {
            supervisorScope {
                for (account in selected) {
                    val id = account.scope
                    // A stored window is for fast return and offline use,
                    // not permission to skip revalidation on every return.
                    val retainedFirst=directory.hasPage(id,1)
                    val revisit=initial&&retainedFirst
                    val replaceWindow=refresh||revisit
                    val page = when {
                        replaceWindow -> if(retainedFirst)1 else directory.errors[id] ?: directory.refreshErrors[id] ?: 1
                        initial -> directory.errors[id] ?: if(id !in directory.next)1 else 0
                        id in directory.errors -> 0
                        else -> directory.next[id] ?: 0
                    }
                    if (page <= 0) continue
                    launch {
                        try {
                            val client = runInterruptible(listingDispatcher) {
                                clients.computeIfAbsent(id) { FgTeraboxClient.forScope(context, id) }
                            }
                            val savedCursor=directory.indexed[id]
                            if(revisit&&!refresh&&savedCursor==null){
                                // A provider offset window remains usable
                                // offline even after its TTL. If the first
                                // baseline has since completed, adopt it
                                // without any remote listing.
                                val loaded=directory.loadedPageCount(id)
                                val retained=runInterruptible(listingDispatcher){
                                    com.openlocal.office.core.FgTeraboxSearchIndex(context,client,id,null).use{index->
                                        val first=retainedPage(index,"",0)?:return@runInterruptible emptyList()
                                        val pages=mutableListOf(first)
                                        while(pages.size<loaded&&pages.last().nextAfter!=null){
                                            val next=retainedPage(index,checkNotNull(pages.last().nextAfter),first.generation)
                                                ?:throw java.io.IOException("Retained directory changed")
                                            pages+=next
                                        }
                                        pages
                                    }
                                }
                                if(retained.isNotEmpty()){
                                    directory.replaceIndexed(id,retained)
                                    directory.recovered(id)
                                }
                                return@launch
                            }
                            fun resumePendingBooks() {
                                // Only an accepted live first page proves
                                // browsing has returned, not a local cache hit.
                                if(page==1&&!Thread.currentThread().isInterrupted)
                                    scope.launch {
                                        runInterruptible(Dispatchers.IO){
                                            runCatching{NexusBookCloudReplay.afterVerifiedRead(context,id)}
                                        }
                                    }
                            }
                            fun confirmLiveFolder(){
                                if(folderId!=null)check(client.directoryIdentity(id,path)==folderId){
                                    "Folder changed. Choose it again from its parent."
                                }
                            }
                            // Scanner pages and visible directory offsets have different
                            // ordering and lifetimes. A busy scanner, its retry deadline
                            // or a large pending folder cannot gate a live browser read.
                            fun queueReconciliation(){
                                try {
                                    com.openlocal.office.core.FgTeraboxSearchIndex(context,client,id,null).use{
                                        it.queueIncrementalDirectoryRefresh(path)
                                    }
                                    NexusLibraryInventoryJob.scheduleContinuation(context)
                                }catch(cancelled:CancellationException){throw cancelled}
                                catch(_:Exception){
                                    if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()
                                    client.requireScope(id)
                                }
                            }
                            // Refreshing a retained window, including on return
                            // after its freshness window, must not erase later
                            // pages on a page-one success or a partial failure.
                            if(replaceWindow&&page==1&&retainedFirst&&savedCursor!=null){
                                val loaded=directory.loadedPageCount(id)
                                val replacement=runInterruptible(listingDispatcher){
                                    com.openlocal.office.core.FgTeraboxSearchIndex(context,client,id,null).use{index->
                                        val first=retainedPage(index,"",0)
                                            ?:throw java.io.IOException("Retained directory unavailable")
                                        if(!refresh&&first.generation==savedCursor.generation&&first.directoryRevision==savedCursor.revision&&
                                            (defaultView||first.nextAfter==savedCursor.after)&&
                                            id !in directory.errors&&id !in directory.refreshErrors)return@runInterruptible emptyList()
                                        val pages=mutableListOf(first)
                                        while(pages.size<loaded&&pages.last().nextAfter!=null){
                                            val next=retainedPage(index,checkNotNull(pages.last().nextAfter),first.generation)
                                                ?:throw java.io.IOException("Retained directory changed")
                                            if(next.directoryRevision!=first.directoryRevision)throw java.io.IOException("Retained directory changed")
                                            pages+=next
                                        }
                                        pages
                                    }
                                }
                                if(replacement.isNotEmpty())directory.replaceIndexed(id,replacement)
                                if(refresh)runInterruptible(listingDispatcher){queueReconciliation()}
                                directory.recovered(id)
                                return@launch
                            }
                            if(replaceWindow&&page==1&&retainedFirst){
                                val loaded=NexusFolderViewPolicy.refreshDepth(directory.loadedPageCount(id),directory.errors[id])
                                val replacement=runInterruptible(listingDispatcher){
                                    val pages=mutableListOf<CloudDirectory.ProviderPage>()
                                    val paths=hashSetOf<String>()
                                    for(number in 1..loaded){
                                        if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Folder refresh cancelled")
                                        val prepared=directory.prepareProviderPage(id,path,number,client.browseDirectoryPage(path,number))
                                        for(entry in prepared.records){
                                            if(!paths.add(entry.path))
                                                throw java.io.IOException("Folder changed during refresh; retained window preserved")
                                        }
                                        pages+=prepared
                                        if(!prepared.hasMore)break
                                    }
                                    client.requireScope(id)
                                    confirmLiveFolder()
                                    if(savedCursor!=null)queueReconciliation()
                                    resumePendingBooks()
                                    pages
                                }
                                directory.replaceProvider(id,replacement)
                                directory.recovered(id)
                                return@launch
                            }
                            // Fully indexed directories browse their retained
                            // SQLite catalogue, including pages never opened
                            // in this UI. Do not mix local keysets and remote
                            // offsets, which have different ordering.
                            val retained=if(savedCursor!=null || page==1)
                                runInterruptible(listingDispatcher){
                                    val after=if(page==1)"" else savedCursor?.after
                                        ?:throw java.io.IOException("Missing retained directory cursor")
                                    try{
                                        com.openlocal.office.core.FgTeraboxSearchIndex(context,client,id,null).use{index->
                                            retainedPage(index,after,savedCursor?.generation?:0)
                                        }
                                    }catch(cancelled:CancellationException){throw cancelled}
                                    catch(error:Exception){
                                        // A first page can be supplied by the actual provider.
                                        // A later keyset can never be interpreted as an offset.
                                        if(Thread.currentThread().isInterrupted)throw error
                                        if(savedCursor!=null||gallerySelection!=null&&gallerySnapshot!=null)throw error
                                        client.requireScope(id)
                                        null
                                    }
                                } else null
                            if(retained!=null){
                                directory.updateIndexed(id,page,retained,refresh)
                                if(refresh&&page==1)runInterruptible(listingDispatcher){queueReconciliation()}
                            }else{
                                if(savedCursor!=null)throw java.io.IOException("Retained directory unavailable")
                                val result=runInterruptible(listingDispatcher){
                                    val cached=if(refresh)null else client.cachedDirectoryPage(path,page,true)
                                    val raw=if(cached!=null){
                                        folderId?.let{identity->
                                            com.openlocal.office.core.FgTeraboxSearchIndex(context,client,id,null).use{index->
                                                index.requireCompatibleFolder(path,identity)
                                            }
                                        }
                                        cached
                                    }else client.browseDirectoryPage(path,page).also{confirmLiveFolder()}
                                    directory.prepareProviderPage(id,path,page,raw).also{
                                        if(cached==null)resumePendingBooks()
                                    }
                                }
                                directory.update(id,page,result,refresh)
                            }
                            directory.recovered(id)
                            // A cold open never replaces retained catalogue
                            // pages just because a short-lived network cache
                            // expired. The persisted maintenance job owns deltas.
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (problem: Exception) {
                            val rejection=problem as? FgTeraboxClient.MetadataFailure
                            // The shared session authority has already distinguished
                            // a provider denial from an inaccessible location.
                            val failure=problem
                            val needsSession=com.azrael.pixivdumpsync.NduSettings.expired(context)
                            directory.failures[id]=when{
                                needsSession->"Storage access has expired."
                                failure is com.openlocal.office.core.FgProviderRateGate.RateLimitedException->
                                    "TeraBox is limiting requests. Retry after "+java.text.DateFormat.getTimeInstance().format(java.util.Date(failure.retryAtMs))
                                failure is java.net.UnknownHostException||failure is java.net.SocketTimeoutException->
                                    "TeraBox is unreachable. Check your connection."
                                rejection!=null->"TeraBox couldn’t list this folder (code ${rejection.providerCode})."
                                problem is FgTeraboxClient.DirectoryChanged->"This folder changed. Refresh its contents."
                                else->"This folder couldn’t be read. Retry or reopen it from its parent."
                            }
                            // Failed refresh is separate from failed paging.
                            // Previously retained pages remain navigable.
                            if(directory.hasPage(id,page))directory.refreshErrors[id]=page
                            else directory.errors[id]=page
                        }
                    }
                }
            }
        } finally {
            directory.busy = false
        }
    }

    LaunchedEffect(directory) { loadPages(initial = true) }

    // Apply positively committed library deltas to an already open folder.
    // This notification only reopens local indexed windows; it never
    // starts a provider enumeration. Coalesce unrelated folder commits.
    var selectionHold by remember(directory,query,filterDraft){mutableStateOf(false)}
    var bulkHold by remember(directory,query,filterDraft){mutableStateOf(false)}
    var selectAllWhenReady by remember(directory,query,filterDraft){mutableStateOf(false)}
    var selectionFreezePending by remember(directory,query,filterDraft){mutableStateOf(false)}
    var selectionFreezeJob by remember(directory,query,filterDraft){mutableStateOf<kotlinx.coroutines.Job?>(null)}
    DisposableEffect(directory,query,filterDraft){onDispose{selectionFreezeJob?.cancel()}}
    var retainedChange by remember(directory){mutableIntStateOf(0)}
    var consumedRetainedChange by remember(directory){mutableIntStateOf(0)}
    DisposableEffect(directory,previewEnabled){
        if(!previewEnabled)onDispose{} else{
            val handler=android.os.Handler(android.os.Looper.getMainLooper())
            val refreshLocal=Runnable{retainedChange++}
            val observer=object:android.database.ContentObserver(handler){
                override fun onChange(selfChange:Boolean){
                    handler.removeCallbacks(refreshLocal)
                    handler.postDelayed(refreshLocal,750L)
                }
            }
            val watch=Uri.parse("content://"+context.packageName+".download-events/library-index")
            runCatching{context.contentResolver.registerContentObserver(watch,false,observer)}
            onDispose{
                handler.removeCallbacks(refreshLocal)
                runCatching{context.contentResolver.unregisterContentObserver(observer)}
            }
        }
    }
    LaunchedEffect(directory,retainedChange,directory.busy,gallerySelection,selectAllWhenReady,selectionHold){
        if(gallerySelection==null&&!selectionHold&&!selectAllWhenReady&&!directory.busy&&retainedChange!=consumedRetainedChange&&selectedIds.any{directory.hasPage(it,1)}){
            consumedRetainedChange=retainedChange
            if(directory.errors.isEmpty()&&directory.refreshErrors.isEmpty())loadPages(initial=true)
        }
    }

    if(filterDialog&&browse.available&&selected.isNotEmpty())key(physicalKey){
        NexusGalleryFilterDialog(metadataFilter,{filterDialog=false},viewOrder,{order->
            if(order=="Random"&&shuffleSeed==0L)shuffleSeed=java.security.SecureRandom().nextLong();viewOrder=order
        },onShuffle={shuffleSeed=java.security.SecureRandom().nextLong()},onSeries=if(NexusFolderPolicy.seriesEligible(path,directory.files.any{it.mime.startsWith("image/")}))({draft->onSeries(activeAccount.ifBlank{selectedIds.singleOrNull().orEmpty()},path,draft.encode())})else null){value->filterDraft=value.encode()}
    }
    folderStates.SaveableStateProvider(directoryKey) {
    val viewFilter="All"
    val indexedOrder=selectedIds.size==1&&selectedIds.all{it in directory.indexed}
    val orderReady=indexedOrder||selectedIds.isNotEmpty()&&selectedIds.all{directory.next[it]==0}&&
        directory.errors.isEmpty()&&directory.refreshErrors.isEmpty()
    val anchorContext="gallery-persistent:"+org.json.JSONArray(listOf(directoryKey,query,viewOrder,filterDraft,shuffleSeed.toString())).toString()
    fun ordered(items:List<CloudMedia>)=items // Indexed projection stores the exact whole-inventory order.
    // Reorder only after metadata, visibility or user order changes. Scrolling
    // and completed thumbnail decodes must not re-sort the whole window.
    val folders by remember(directory,query,metadataFilter,viewOrder,indexedOrder,orderReady){
        derivedStateOf{ordered(directory.folders.filter{
            cloudQuery.matches(it.name)
        })}
    }
    val rows by remember(directory,query,metadataFilter,viewOrder,indexedOrder,orderReady){
        derivedStateOf{ordered(directory.files.filter{
            cloudQuery.matches(it.name)&&(defaultView||indexedOrder)
        })}
    }
    // Query changes affect visibility, never the physical folder's type.
    // Wait for a real page before adopting its presentation; an initially
    // mixed folder cannot turn into a homogeneous deck on a later subset.
    val observedLayout=NexusFolderPolicy.physicalLayout(path,directory.files.map{it.path to it.mime},directory.folders.size)
    val observedFiles=directory.files.size
    val physicalLayout=NexusFolderPolicy.stableLayout(retainedLayout,observedLayout,observedFiles>0)
    SideEffect{
        if(observedFiles>0||directory.next.isNotEmpty())retainedLayout=physicalLayout
    }
    val bookEligible=viewFilter=="Books"||viewFilter=="All"&&physicalLayout==NexusFolderPolicy.PhysicalLayout.BOOKS
    val videoShelf=viewFilter=="Videos"||viewFilter=="All"&&physicalLayout==NexusFolderPolicy.PhysicalLayout.VIDEOS
    val bookLayout=(coverView?:NexusGalleryPreferences.bookCovers(context))&&bookEligible
    val bookShelf=rows.filter{!it.folder&&NexusMediaPreviews.bookCover(it.path)}
    val bookAnchor=rememberNexusLinkedAnchor(anchorContext+":book")
    val videoAnchor=rememberNexusLinkedAnchor(anchorContext+":video")
    val compact=viewFilter in setOf("Audio","Documents","Other")||
        viewFilter=="All"&&physicalLayout==NexusFolderPolicy.PhysicalLayout.COMPACT
    // A verified selected game owns its complete admitted member set. A
    // package folder is hidden from the Game bands only when the complete
    // retained inventory proves it has no unrelated or unbound originals.
    data class GameProjection(val entries:List<NexusGalleryGames.Entry>,val coveredFolders:Set<String>,
                              val receipts:Map<String,NexusDownloadV11Contract.Receipt>)
    val gameOwner=activeAccount.ifBlank{selectedIds.singleOrNull().orEmpty()}
    val gameProjection by key(physicalKey){produceState<GameProjection?>(null,physicalKey,retainedChange){
        if(gameOwner.isBlank()||path=="/")return@produceState
        val result=try{runInterruptible(listingDispatcher){
            val entries=NexusGalleryGames.load(context,gameOwner,path,folderId)?:return@runInterruptible null
            if(entries.isEmpty())return@runInterruptible null
            val exact=entries.flatMap{it.releases}.flatMap{it.files}.groupBy{it.path}.mapNotNull{(location,receipts)->
                receipts.distinct().singleOrNull()?.let{location to it}
            }.toMap()
            val owned=hashSetOf<String>();val unbound=hashSetOf<String>()
            val prefix=path.trimEnd('/')+"/"
            // No provider traversal or original fetch, and no inferred folder
            // identity. A failed/incomplete inventory preserves all folders.
            val complete=runCatching{
                com.openlocal.office.core.FgTeraboxSearchIndex(context,FgTeraboxClient.forScope(context,gameOwner),gameOwner,null).use{index->
                    val frontier=index.previewFrontier()
                    if(!frontier.complete||frontier.generation<=0)return@use false
                    var edge=""
                    do{
                        val page=index.retainedGalleryRows(path,edge,256,frontier.generation,frontier.revision,true)
                        for(row in page.rows){
                            if(row.kind=="folder")continue
                            val direct=prefix+row.path.removePrefix(prefix).substringBefore('/')
                            if(direct==row.path)continue
                            val receipt=exact[row.path]
                            if(receipt!=null&&receipt.account==row.scope&&receipt.remoteId.toString()==row.objectId&&
                                receipt.bytes==row.size&&receipt.checksum==row.checksum)owned+=direct else unbound+=direct
                        }
                        edge=page.nextAfter.orEmpty()
                    }while(edge.isNotEmpty())
                    true
                }
            }.getOrDefault(false)
            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Game projection cancelled")
            GameProjection(entries,if(complete)owned-unbound else emptySet(),exact)
        }}catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){null}
        value=result
    }}
    val folderHasContent = directory.folders.isNotEmpty() || directory.files.isNotEmpty()
    val hasMore = directory.next.any { (id, page) -> page > 0 && id !in directory.errors }
    val failed = directory.errors.isNotEmpty() || directory.refreshErrors.isNotEmpty()
    val busy = directory.busy
    var lastAutoPageFrom by remember(directory, query,viewFilter) { mutableStateOf<Map<String, Int>>(emptyMap()) }
    fun requestMore(refresh: Boolean = false) {
        // Acquire the directory's busy state synchronously before another
        // viewport or sort callback can schedule the same offset.
        if(!directory.busy&&!selectionFreezePending) paging=scope.launch(start=kotlinx.coroutines.CoroutineStart.UNDISPATCHED){
            if(refresh){
                sampleEpoch++
                lastAutoPageFrom=emptyMap()
                recentDirectories.entries.removeAll{it.value!==directory&&it.value.physicalKey==physicalKey}
            }
            loadPages(refresh=refresh)
        }
    }
    fun more() = requestMore()
    // A verified edit can finish while edge paging still owns the directory.
    // Ask this same folder to refresh when it is idle, not to replay the edit.
    var refreshAfterAction by remember(directory){mutableStateOf(false)}
    val sessions=rememberTeraBoxSessions(selectedIds.toSet())
    val currentRenewals=selectedIds.associateWith{sessions[it]?.renewal?:0L}
    var appliedRenewals by remember(directory){mutableStateOf(currentRenewals)}
    LaunchedEffect(directory,currentRenewals){
        if(currentRenewals.any{(id,revision)->revision>(appliedRenewals[id]?:revision)}){
            refreshAfterAction=true
        }
        appliedRenewals=currentRenewals
    }
    LaunchedEffect(directory,busy,refreshAfterAction,gallerySelection,selectAllWhenReady,bulkHold){
        if(gallerySelection==null&&!bulkHold&&!selectAllWhenReady&&refreshAfterAction&&!directory.busy){
            refreshAfterAction=false
            requestMore(refresh=true)
        }
    }
    // Sorting is a real whole-directory metadata operation. Do not label
    // an arbitrary loaded prefix as a complete sorted folder.
    LaunchedEffect(viewOrder,viewFilter,query,rows.size,hasMore,busy,failed,directory.next.toMap()){
        if(!busy&&!failed&&hasMore&&
            (defaultView&&rows.isEmpty()&&query.isNotBlank()||indexedOrder&&rows.isEmpty()&&(metadataFilter.active||query.isNotBlank())))more()
    }
    fun prefetch(current: Int, count: Int, margin: Int) {
        if (hasMore && !busy && current >= 0 && current >= count - margin && lastAutoPageFrom != directory.next.toMap()) {
            lastAutoPageFrom = directory.next.toMap()
            more()
        }
    }
    val selectionState=rememberFolderSelection(org.json.JSONArray(listOf("cloud",directoryKey,accountScope,query,viewFilter)).toString())
    var selectedKeys by selectionState
    val bulkScope=activeAccount.ifBlank{selectedIds.singleOrNull().orEmpty()}
    val bulkSelectionKey=NexusCorpusProtocol.digest(org.json.JSONArray(listOf(bulkScope,path,directoryKey,query)).toString())
    var bulkId by rememberSaveable(bulkSelectionKey){mutableStateOf(NexusGalleryBulkSelection.pendingId(context,bulkScope,path)
        ?:NexusGalleryBulkSelection.activeId(context,bulkSelectionKey))}
    var bulkRef by remember(bulkSelectionKey){mutableStateOf<NexusGalleryBulkSelection.Ref?>(null)}
    var bulkToggle by remember(bulkSelectionKey){mutableStateOf(false)}
    val bulkRestoring=bulkId!=null&&bulkRef==null
    val selectionActive=selectionState.active||bulkId!=null||bulkRef!=null
    val contextualChrome=LocalNexusContextualChrome.current
    DisposableEffect(selectionActive,filterDialog,contextualChrome){contextualChrome(selectionActive||filterDialog);onDispose{contextualChrome(false)}}
    SideEffect{selectionHold=selectionActive;bulkHold=bulkId!=null||bulkRef!=null}
    LaunchedEffect(bulkId,bulkSelectionKey){
        val id=bulkId?:return@LaunchedEffect
        if(bulkRef?.id==id)return@LaunchedEffect
        val restored=runInterruptible(Dispatchers.IO){
            NexusGalleryBulkSelection.resume(context,id,bulkScope,path,bulkSelectionKey)
                ?:NexusGalleryBulkSelection.resumePending(context,id,bulkScope,path)
        }
        if(restored==null){
            bulkId=null
            android.widget.Toast.makeText(activity,"Saved bulk selection is unavailable; no operation was submitted.",android.widget.Toast.LENGTH_LONG).show()
        }else if(restored.state=="COMPLETE"){
            runInterruptible(Dispatchers.IO){NexusGalleryBulkSelection.clear(context,restored)}
            bulkId=null;bulkRef=null;selectedKeys=emptyList();refreshAfterAction=true
        }else bulkRef=restored
    }
    var restoredBulkProjection by remember(directory,bulkId){mutableStateOf(false)}
    LaunchedEffect(bulkRef?.id,directory.busy){
        val ref=bulkRef?:return@LaunchedEffect
        if(directory.busy||restoredBulkProjection||ref.selectionKey!=bulkSelectionKey)return@LaunchedEffect
        restoredBulkProjection=true
        if(directory.indexed[ref.scope]?.snapshot!=ref.snapshot){
            val first=try{runInterruptible(Dispatchers.IO){
                NexusGalleryProjection.read(context,ref.scope,ref.folder,ref.snapshot,FgTeraboxClient.pageSize())
            }}catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){null}
            if(first!=null&&!directory.busy&&bulkRef?.id==ref.id)directory.replaceIndexed(ref.scope,listOf(first))
        }
    }
    var selectionQuery by rememberSaveable{mutableStateOf(query)}
    var selectionFilter by rememberSaveable{mutableStateOf(viewFilter)}
    // The directory's two mutable SnapshotStateLists keep their identity on
    // every page. Remembering them as keys froze the empty first composition.
    // Use the immutable visible slices, including their active filters.
    val loadedVersions=remember(folders,rows){
        NexusFolderSelectionPolicy.index(folders,rows){it.version}
    }
    val bulkVisible by produceState<Set<String>>(emptySet(),bulkRef,loadedVersions,bulkToggle){
        val ref=bulkRef?:return@produceState
        value=try{runInterruptible(Dispatchers.IO){NexusGalleryBulkSelection.selectedVisible(context,ref,loadedVersions.keys.toList())}}
            catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){emptySet()}
    }
    val selectedLookup=if(bulkRef!=null)bulkVisible else remember(selectedKeys){selectedKeys.toHashSet()}
    val selectedItems=remember(selectedKeys,loadedVersions){selectedKeys.mapNotNull{loadedVersions[it]}.filterNot{it.folder}}
    val selectedFiles=remember(selectedItems){selectedItems.filterNot{it.folder}}
    val allPagesLoaded=selectedIds.isNotEmpty()&&!busy&&!failed&&selectedIds.all{directory.next[it]==0}
    LaunchedEffect(selectAllWhenReady,selectionFreezePending,allPagesLoaded,hasMore,busy,failed,directory.next.toMap()){
        if(selectAllWhenReady&&!selectionFreezePending){
            when{
                failed->{
                    selectAllWhenReady=false
                    android.widget.Toast.makeText(activity,"Complete selection could not be loaded. Earlier manual selection is unchanged.",android.widget.Toast.LENGTH_LONG).show()
                }
                allPagesLoaded->{
                    // Folder rows in a descendant/tag projection are
                    // navigation, not qualifying originals. Selecting
                    // them recursively would include excluded descendants.
                    val visibleFolders=emptyList<CloudMedia>()
                    val visibleFiles=rows
                    selectedKeys=runInterruptible(Dispatchers.Default){
                        (visibleFolders.asSequence()+visibleFiles.asSequence()).map{it.version}.distinct().toList()
                    }
                    selectAllWhenReady=false
                }
                hasMore&&!busy->more()
            }
        }
    }
    LaunchedEffect(query,viewFilter){
        if(selectionQuery!=query||selectionFilter!=viewFilter){
            selectedKeys=emptyList();gallerySelection=null;gallerySnapshot=null;selectionQuery=query;selectionFilter=viewFilter
        }
    }
    // A changed listing is not approval to act on a smaller subset.
    // Keep the unresolved selection until the owner reviews or clears it.
    val requestChrome=LocalNexusRequestChrome.current
    val visibleVersions=rememberUpdatedState(loadedVersions)
    fun sameRow(item:CloudMedia)=visibleVersions.value[item.version]==item
    val rowControls=!selectionActive
    // A cached child callback must not win a tap after the first long-press,
    // before Compose has replaced that row's browse-only controls.
    fun canUseRowControls(item:CloudMedia)=!selectionActive&&sameRow(item)
    fun guardedRetry(item:CloudMedia,preview:HomePreview)=
        preview.copy(retry={if(canUseRowControls(item))preview.retry()})
    fun currentSelection(items:List<CloudMedia>)=
        selectionState.matches(items.map{it.version})&&items.all(::sameRow)
    fun toggle(item:CloudMedia){
        if(selectionState.restoring||bulkRestoring||selectAllWhenReady||!sameRow(item))return
        if(item.folder)return
        handoff.cancel()
        requestChrome()
        val bulk=bulkRef
        if(bulk!=null){
            if(bulkToggle||bulk.state!="SELECTED")return
            bulkToggle=true
            scope.launch{
                try{
                    val latest=runInterruptible(Dispatchers.IO){NexusGalleryBulkSelection.toggle(context,bulk,item.version)}
                    if(bulkId==bulk.id)bulkRef=latest
                }
                catch(cancelled:CancellationException){throw cancelled}
                catch(_:Exception){android.widget.Toast.makeText(activity,"Original is not part of the issued selection.",android.widget.Toast.LENGTH_SHORT).show()}
                finally{bulkToggle=false}
            }
            return
        }
        selectedKeys=if(item.version in selectedKeys)selectedKeys-item.version else selectedKeys+item.version
    }
    fun cancelFullSelection(){
        selectAllWhenReady=false;selectionFreezePending=false
        selectionFreezeJob?.cancel();selectionFreezeJob=null
    }
    fun beginFullSelection(){
        if(gameProjection!=null)return // Game bands are not leaf-file selections.
        if(busy||selectAllWhenReady||!browse.available||selectedIds.size!=1)return
        val owner=selectedIds.single()
        selectAllWhenReady=true
        // Every continuation must belong to one immutable retained
        // inventory. Provider offsets alone may shift during a long scan.
        val attemptLeaf=true
        if(!attemptLeaf&&directory.indexed[owner]?.snapshot!=null)return
        val priorCursor=directory.indexed[owner]?.snapshot
        selectionFreezePending=true
        selectionFreezeJob=scope.launch(start=kotlinx.coroutines.CoroutineStart.UNDISPATCHED){
            try{
                val first=runInterruptible(listingDispatcher){
                    val client=clients.computeIfAbsent(owner){FgTeraboxClient.forScope(context,owner)}
                    com.openlocal.office.core.FgTeraboxSearchIndex(context,client,owner,null).use{index->
                        folderId?.let{index.requireCompatibleFolder(path,it)}
                        val first=priorCursor?.let{NexusGalleryProjection.read(context,owner,path,it,FgTeraboxClient.pageSize())}
                            ?:NexusGalleryProjection.page(context,index,owner,path,"",0,
                                FgTeraboxClient.pageSize(),viewOrder,metadataFilter,shuffleSeed)
                            ?:throw java.io.IOException("Retained inventory is not ready")
                        check(first.snapshotCursor!=null)
                        folderId?.let{index.requireCompatibleFolder(path,it)}
                        first
                    }
                }
                // Ordinary file-only directories use the same disk manifest.
                // A later matching physical folder aborts the manifest rather
                // than silently substituting leaf-only selection for the
                // existing mixed-folder operation semantics.
                val issued=if(attemptLeaf)try{
                    runInterruptible(Dispatchers.IO){
                        NexusGalleryBulkSelection.create(context,owner,path,bulkSelectionKey,
                            checkNotNull(first.snapshotCursor),query,requireLeafOnly=false)
                    }
                }catch(_:NexusGalleryBulkSelection.MixedFolder){null}else null
                if(issued!=null){
                    if(selectAllWhenReady){
                        try{NexusGalleryBulkSelection.activate(context,issued)}
                        catch(error:Exception){runInterruptible(Dispatchers.IO){NexusGalleryBulkSelection.clear(context,issued)};throw error}
                        directory.replaceIndexed(owner,listOf(first))
                        bulkRef=issued;bulkId=issued.id
                        selectedKeys=emptyList()
                        selectAllWhenReady=false
                    }else runInterruptible(Dispatchers.IO){NexusGalleryBulkSelection.clear(context,issued)}
                }else if(selectAllWhenReady)directory.replaceIndexed(owner,listOf(first))
            }catch(cancelled:CancellationException){throw cancelled}
            catch(_:Exception){
                if(selectAllWhenReady)android.widget.Toast.makeText(activity,
                    "Complete indexed selection unavailable. Wait for Library indexing and retry.",android.widget.Toast.LENGTH_LONG).show()
                selectAllWhenReady=false
            }finally{selectionFreezePending=false;selectionFreezeJob=null}
        }
    }
    var preparingQueue by remember(directoryKey,query){mutableStateOf<Any?>(null)}
    var failedQueue by remember(directoryKey,query,selectedKeys){mutableStateOf<Pair<CloudMedia,Long>?>(null)}
    fun cancelPlaylist(){
        val ticket=preparingQueue?:return
        preparingQueue=null
        if(handoff.accepts(ticket))handoff.cancel()
    }
    DisposableEffect(directoryKey,query){onDispose{handoff.cancel()}}
    fun openImageViewer(item:CloudMedia){
        val retained=directory.indexed[item.scope]
        if(retained==null||retained.snapshot!=null){
            gallerySnapshot=retained?.snapshot;gallerySelection=galleryWitness(item.version);return
        }
        // Default folder order is normally a fast retained SQLite keyset.
        // At the actual viewer handoff, freeze that metadata sequence once
        // so recreation cannot silently replace it with a later inventory.
        // The entire operation is local metadata, never an original read.
        val loaded=directory.loadedPageCount(item.scope)
        handoff.prepare(scope){ticket->
            preparingQueue=ticket
            fun current()=handoff.accepts(ticket)&&sameRow(item)&&!selectionActive&&gallerySelection==null
            try{
                val pages=runInterruptible(listingDispatcher){
                    val client=clients.computeIfAbsent(item.scope){FgTeraboxClient.forScope(context,item.scope)}
                    com.openlocal.office.core.FgTeraboxSearchIndex(context,client,item.scope,null).use{index->
                        folderId?.let{index.requireCompatibleFolder(path,it)}
                        val first=NexusGalleryProjection.page(context,index,item.scope,path,"",retained.generation,
                            FgTeraboxClient.pageSize(),viewOrder,metadataFilter,shuffleSeed)
                            ?:throw java.io.IOException("Retained Gallery unavailable")
                        val result=mutableListOf(first)
                        fun containsOriginal()=result.any{page->page.rows.any{row->
                            row.path==item.path&&row.objectId==item.objectId&&row.size==item.size&&
                                row.modified==item.modified&&row.checksum==item.checksum
                        }}
                        while((result.size<loaded||!containsOriginal())&&result.last().nextAfter!=null){
                            result+=NexusGalleryProjection.read(context,item.scope,path,checkNotNull(result.last().nextAfter),FgTeraboxClient.pageSize())
                        }
                        check(containsOriginal()){"Selected original changed while preparing Gallery"}
                        result
                    }
                }
                if(current()){
                    directory.replaceIndexed(item.scope,pages)
                    gallerySnapshot=checkNotNull(pages.first().snapshotCursor)
                    gallerySelection=galleryWitness(item.version)
                }
            }catch(cancel:CancellationException){throw cancel}
            catch(_:Exception){if(current())failedQueue=item to -1L}
            finally{if(preparingQueue===ticket)preparingQueue=null}
        }
    }
    fun open(item: CloudMedia,position:Long=-1L) {
        if(item.folder&&selectionActive)return
        when(NexusFolderSelectionPolicy.rowTap(selectionState.restoring||bulkRestoring,selectionActive,sameRow(item),item.folder)){
            NexusFolderSelectionPolicy.RowTap.IGNORE->return
            NexusFolderSelectionPolicy.RowTap.TOGGLE->{toggle(item);return}
            NexusFolderSelectionPolicy.RowTap.OPEN_FOLDER->{navigate(item.path,item.scope,item.objectId.toLongOrNull());return}
            NexusFolderSelectionPolicy.RowTap.OPEN_FILE->Unit
        }
        if(bookEligible&&NexusMediaPreviews.bookCover(item.path)){
            val mode=anchorContext+if(bookLayout)":book-shelf" else ":mixed-grid"
            bookAnchor.choose(item.stableIdentity,mode,NexusLinkedAnchorPolicy.offset(bookAnchor.point,item.stableIdentity,mode),item.version)
        }
        if(videoShelf&&item.mime.startsWith("video/")){
            val mode=anchorContext+if(videoFeed)":video-feed" else ":video-grid"
            videoAnchor.choose(item.stableIdentity,mode,NexusLinkedAnchorPolicy.offset(videoAnchor.point,item.stableIdentity,mode),item.version)
        }
        handoff.cancel()
        failedQueue=null
        if(item.mime.startsWith("image/")){
            if(NexusCardMarker.possible(item.mime,item.name)){
                // Only an explicitly opened original is inspected; tile
                // rendering continues using persistent local previews.
                val ticket=handoff.begin()
                fun current()=handoff.accepts(ticket)&&sameRow(item)&&!selectionActive&&gallerySelection==null
                NexusCardOpen.openIfCard(activity,item.uri,item.name,Runnable{
                    if(current())openImageViewer(item)
                },::current)
            }else openImageViewer(item)
        }else if(item.mime.startsWith("video/")||item.mime.startsWith("audio/")){
            // Freeze the ordered rows and the matching page cursor together,
            // then perform potentially thousands of URI conversions off UI.
            val displayed=rows
            handoff.prepare(scope){ticket->
                preparingQueue=ticket
                fun current()=handoff.accepts(ticket)&&sameRow(item)&&
                    !selectionActive&&gallerySelection==null
                try{
                    val cursor=directory.playbackCursor(item,path,query,viewOrder,NexusFolderMetadataFilter(),folderId)
                    val (queue,index)=runInterruptible(Dispatchers.IO){
                        check(FgTeraboxClient.scopeActive(context,item.scope))
                        val family=item.mime.substringBefore('/')
                        val entries=ArrayList<NexusFileOpen.PlaybackItem>()
                        var selectedIndex=-1
                        for(entry in displayed){
                            if(Thread.currentThread().isInterrupted)throw InterruptedException()
                            if(entry.scope!=item.scope||entry.mime.substringBefore('/')!=family)continue
                            if(entry==item)selectedIndex=entries.size
                            entries.add(entry.playbackItem())
                        }
                        check(selectedIndex>=0)
                        entries to selectedIndex
                    }
                    if(current()){
                        val opened=awaitPlaybackDispatch{finished->
                            NexusFileOpen.openPlaybackQueue(activity,queue,index,position,cursor,{current()},finished)
                        }
                        if(!opened&&current())failedQueue=item to position
                    }
                }catch(cancel:CancellationException){throw cancel}
                catch(_:Exception){if(current())failedQueue=item to position}
                finally{if(preparingQueue===ticket)preparingQueue=null}
            }
        }else onOpen(item.uri,item.mime,item.name,-1)
    }
    fun details(item: CloudMedia) {
        if(selectionState.restoring||item.folder||!sameRow(item))return
        handoff.cancel()
        val expected=listOf(item.version)
        NexusFileDetails.showCloud(activity,item.uri,item.mime,item.name){
            if(selectionState.matches(expected))selectedKeys=emptyList()
            refreshAfterAction=true
        }
    }

    // Back first cancels this preparation, even at the Library root
    // where it would otherwise only open the Sections popup.
    fun clearBulkSelection(){
        cancelFullSelection()
        val prior=bulkRef
        bulkId=null;bulkRef=null;selectedKeys=emptyList()
        if(prior!=null)scope.launch{runInterruptible(Dispatchers.IO){NexusGalleryBulkSelection.clear(context,prior)}}
    }
    BackHandler(enabled=preparingQueue!=null||selectionActive){
        if(preparingQueue!=null)cancelPlaylist() else if(bulkId!=null||bulkRef!=null)clearBulkSelection() else {cancelFullSelection();selectedKeys=emptyList()}
    }

    // Keep the directory/grid composed beneath the viewer, including scroll
    // position, original account scopes and the live metadata page cursor.
    gallerySelection?.let{chosen->
        val sources=remember(rows){
            rows.asSequence().filter{it.mime.startsWith("image/")}.associateBy{galleryWitness(it.version)}
        }
        val cloudChanged by rememberUpdatedState { refreshAfterAction=true }
        val images=remember(sources){
            sources.map{(key,entry)->NexusGalleryItem(key,entry.uri,entry.mime,entry.name,entry.version,
                cloudChanged={cloudChanged()})}
        }
        NexusGalleryDialog(images,chosen,hasMore,busy,failed,
            onMore=::more,onRetry={requestMore(refresh=true)},onClose={gallerySelection=null;gallerySnapshot=null},
            pageProgress=directory.next.toMap(),preview={entry->
                sources[entry.key]?.let{cloudPreview(it,previewDispatcher,book=false,allowOriginal=false)}
            })
    }

    // Avoid scanning an unrelated large directory just because this shelf is empty.
    LaunchedEffect(directory, busy, hasMore, rows.isEmpty(), folders.isEmpty(), directory.next.toMap()) {
        if (!busy && hasMore && rows.isEmpty() && folders.isEmpty()) prefetch(0, 0, 1)
    }

        // Keep a finger on the same row when a scroll hides the floating
        // controls. Media stays edge-to-edge. Account/retry buttons must
        // remain reachable independently of the overlay's visibility.
        val canFloat=!selectionActive&&accounts.isNotEmpty()
        val folderTools=canFloat&&LocalNexusChromeVisible.current
        val hasQueueAction=failedQueue!=null||preparingQueue!=null
        val statusInset=if(!canFloat||hasQueueAction)0.dp else if(failed)152.dp else 104.dp
        Box(Modifier.fillMaxSize()){
        Column(Modifier.fillMaxSize().padding(top=if(canFloat&&hasQueueAction)64.dp else 0.dp)){
            failedQueue?.let{(item,position)->
                val same=sameRow(item)
                Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically){
                    Text(if(same)"Playback queue unavailable. Check storage and TeraBox access." else
                        "The selected file changed. Refresh and choose it again.",
                        Modifier.weight(1f),fontSize=12.sp,color=NexusVisual.text)
                    if(same)TextButton(onClick={
                        if(sameRow(item)&&!selectionActive)open(item,position)
                    }){Text("Retry")}
                    else TextButton(enabled=!busy,onClick={failedQueue=null;requestMore(refresh=true)}){Text("Refresh")}
                    TextButton(onClick={failedQueue=null}){Text("Dismiss")}
                }
            }
            if(preparingQueue!=null)Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),
                verticalAlignment=Alignment.CenterVertically){
                Text("Preparing media view…",Modifier.weight(1f),fontSize=12.sp,color=NexusVisual.muted)
                TextButton(onClick=::cancelPlaylist){Text("Cancel")}
            }
            if(selected.isNotEmpty() && failed){
                val affected=selected.filter{it.scope in directory.errors || it.scope in directory.refreshErrors}
                FlowRow(Modifier.fillMaxWidth().padding(horizontal=8.dp).padding(end=statusInset),
                    horizontalArrangement=Arrangement.SpaceBetween){
                    Text(when{
                        failed&&folderHasContent->"Saved files · folder incomplete"
                        failed->"Folder read failed"
                        selected.size==1->selected.single().label
                        else->"Library"
                    },Modifier.align(Alignment.CenterVertically).widthIn(max=195.dp),maxLines=2,overflow=TextOverflow.Ellipsis,
                        style=MaterialTheme.typography.labelMedium,color=NexusVisual.muted)
                    if(failed&&folderHasContent)TextButton(enabled=!busy,onClick={requestMore(refresh=true)}){
                        Text(if(busy)"Retrying…" else "Retry")
                    }
                    val denied=selected.filter{sessions.disconnected(it.scope)}
                    if(denied.isNotEmpty())BrowseReconnectAction(denied,enabled=!busy){_,_->
                        connectionScope.launch{cloudAccess.refresh()}
                        requestMore(refresh=true)
                    }

                    if(failed&&folderHasContent)Text(affected.mapNotNull{directory.failures[it.scope]}.distinct().joinToString(" "),
                        modifier=Modifier.fillMaxWidth(),color=NexusVisual.muted,style=MaterialTheme.typography.bodySmall)
                }
            }
            val verifiedGames=gameProjection.takeUnless{bulkRef!=null||bulkRestoring||selectAllWhenReady}
            if(verifiedGames!=null){
                val unboundFolders=folders.filterNot{it.path in verifiedGames.coveredFolders}
                val unboundFiles=rows.filter{item->
                    val receipt=verifiedGames.receipts[item.path]
                    receipt==null||receipt.account!=item.scope||receipt.remoteId.toString()!=item.objectId||
                        receipt.bytes!=item.size||receipt.checksum!=item.checksum
                }
                val entries=verifiedGames.entries
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()){
                    val bandHeight=maxHeight/6
                    val list=rememberLazyListState()
                    val keys=entries.map{"game:"+it.key}+unboundFolders.map{it.version}+unboundFiles.map{it.version}
                    NexusRestoreListAnchor(list,keys,anchorContext+":game-bands",allPagesLoaded,hasMore&&!busy,::more)
                    val last by remember{derivedStateOf{list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1}}
                    LaunchedEffect(last,keys.size,hasMore,busy){prefetch(last,keys.size,6)}
                    LazyColumn(state=list,modifier=Modifier.fillMaxSize(),verticalArrangement=Arrangement.spacedBy(1.dp)){
                        rowItems(entries,key={"game:"+it.key}){entry->
                            // Use only an actual distinct descendant directory's
                            // prepared derivative, not artwork from Games root.
                            val source=folders.firstOrNull{entry.previewFolder.isNotBlank()&&it.path==entry.previewFolder&&it.path in verifiedGames.coveredFolders}
                            val banner=if(source==null){
                                val local by produceState<FolderBanner?>(null,entry){
                                    val receipts=entry.releases.flatMap{it.files}.distinct().filter{
                                        val mime=FgTeraboxClient.mime(it.path)
                                        mime.startsWith("image/")||mime.startsWith("video/")||NexusMediaPreviews.optionalVisual(it.path)
                                    }
                                    if(receipts.isEmpty())return@produceState
                                    NexusPreviewPreparation.watch(gameOwner,(entry.previewFolder.ifBlank{path}).trimEnd('/')+"/").use{watch->
                                        while(true){
                                            val epoch=watch.version()
                                            value=try{runInterruptible(previewDispatcher){
                                                for(receipt in receipts){
                                                    val row=com.openlocal.office.core.FgTeraboxSearchIndex.cachedPreviewMetadata(context,receipt.account,receipt.path,receipt.bytes)?:continue
                                                    if(row.objectId!=receipt.remoteId.toString()||row.checksum!=receipt.checksum)continue
                                                    val uri=FgTeraboxDocumentsProvider.uriForAccountVersion(receipt.account,receipt.path,receipt.bytes,row.objectId,row.modified,row.checksum)
                                                    val bitmap=NexusMediaPreviews.cachedCloudDisk(context,uri,NexusMediaPreviews.bookCover(receipt.path),receipt.bytes,row.modified,row.objectId,queueMissing=false)?:continue
                                                    return@runInterruptible FolderBanner(bitmap,folderBannerAlignment(bitmap),ContentScale.Crop)
                                                }
                                                null
                                            }}catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){null}
                                            if(value!=null)break
                                            watch.awaitChange(epoch)
                                        }
                                    }
                                }
                                local
                            }else folderPreview(source,clients,listingDispatcher,previewDispatcher,samples,bannerDay)
                            Box(Modifier.fillMaxWidth().height(bandHeight).background(NexusVisual.imageBackdrop)
                                .clickable(enabled=!selectionActive){NexusGalleryGames.open(activity,entry)}){
                                if(banner!=null)Image(banner.bitmap.asImageBitmap(),null,Modifier.fillMaxSize(),contentScale=banner.scale,alignment=banner.alignment)
                                Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Color.Black.copy(alpha=.64f),Color.Transparent))))
                                Text(entry.title,Modifier.align(Alignment.CenterStart).padding(horizontal=20.dp),style=MaterialTheme.typography.titleMedium,color=NexusVisual.text,maxLines=2,overflow=TextOverflow.Ellipsis)
                            }
                        }
                        rowItems(unboundFolders,key={it.version}){item->
                            FolderTile(item,null,Modifier.fillMaxWidth().height(bandHeight),
                                folderPreview(item,clients,listingDispatcher,previewDispatcher,samples,bannerDay)){open(item)}
                        }
                        rowItems(unboundFiles,key={it.version}){item->
                            NexusCompactFileRow(item.name,item.mime,item.size,item.modified,folder=false,account=null,
                                selected=item.version in selectedLookup,onOpen={open(item)},onSelect={toggle(item)},onDetails=null)
                        }
                        if(busy)item{LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))}
                    }
                }
            }else if(folders.isNotEmpty()){
                // One continuous viewport: full-width named physical bands
                // precede the actual files. Neither delayed pixels nor folder
                // long-presses can change the selection or fixed band height.
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth()){
                    val bandHeight=maxHeight/6
                    val files=folders+rows
                    var last by remember{mutableIntStateOf(-1)}
                    LaunchedEffect(last,files.size,hasMore,busy,density){
                        prefetch(last,files.size,6)
                        preloadCloudNeighbours(context,rows,(last-folders.size).coerceAtLeast(0),6,gridPreviewEdge(context,density))
                    }
                    NexusAdaptiveGallery(files,density,{density=it;lastDensitySetting=it},Modifier.fillMaxSize(),keyOf={it.version},
                        initialRatio={item->if(item.folder)(maxWidth/bandHeight).coerceIn(.18f,8f) else when{
                            item.mime.startsWith("video/")->16f/9f
                            NexusMediaPreviews.bookCover(item.path)->.70f
                            item.mime.startsWith("image/")->1f
                            else->3.8f}},
                        onVisible={last=it},anchorScope=anchorContext+":mixed-bands",entriesComplete=allPagesLoaded,
                        restoreCanPage=hasMore&&!busy,onMissingAnchor=::more,allowAnimation=false,
                        fullRow={it.folder},fixedHeight={if(it.folder)bandHeight else null}){item,cellSize,onRatio->
                        if(item.folder)FolderTile(item,null,cellSize,folderPreview(item,clients,listingDispatcher,previewDispatcher,samples,bannerDay)){open(item)}
                        else {
                            val book=NexusMediaPreviews.bookCover(item.path)
                            val visual=book||item.mime.startsWith("image/")||item.mime.startsWith("video/")||NexusMediaPreviews.optionalVisual(item.name)||item.mime.startsWith("audio/")
                            val state=if(visual)cloudPreviewState(item,previewDispatcher,book,allowOriginal=false,targetEdge=gridPreviewEdge(context,density))else null
                            val bitmap=state?.image
                            bitmap?.let{SideEffect{onRatio(it.width.toFloat()/it.height.coerceAtLeast(1))}}
                            Box(cellSize.background(NexusVisual.imageBackdrop).combinedClickable(onClick={open(item)},onLongClick={toggle(item)}),
                                contentAlignment=Alignment.Center){
                                if(bitmap!=null)Image(bitmap.asImageBitmap(),item.name,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                                else Text(item.name,Modifier.padding(8.dp),color=NexusVisual.text,maxLines=2,overflow=TextOverflow.Ellipsis)
                                if(item.version in selectedLookup)Text("✓",Modifier.align(Alignment.TopEnd).padding(10.dp),color=NexusVisual.silver)
                            }
                        }
                    }
                }
            }else if(compact&&(folders.isNotEmpty()||rows.isNotEmpty())){
                val list=rememberLazyListState()
                val files=folders+rows
                val musicDirectory=path.split('/').any{it.equals("Music",true)}
                val headerKeys=if(musicDirectory)listOf("active-music-header")else emptyList()
                NexusRestoreListAnchor(list,headerKeys+files.map{it.version},anchorContext+":files-list",allPagesLoaded,hasMore&&!busy,::more)
                val last by remember(musicDirectory){derivedStateOf{(list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1)-headerKeys.size}}
                LaunchedEffect(last,files.size,hasMore,busy){prefetch(last,files.size,8)}
                LazyColumn(state=list,modifier=Modifier.weight(1f).fillMaxWidth(),
                    contentPadding=PaddingValues(start=8.dp,end=8.dp,top=6.dp,bottom=8.dp)){
                    if(musicDirectory)item(key="active-music-header"){NexusActiveAudioHeader()}
                    rowItems(files,key={it.version}){item->
                        if(item.folder)FolderTile(item,null,Modifier.fillMaxWidth().padding(vertical=4.dp),
                            folderPreview(item,clients,listingDispatcher,previewDispatcher,samples,bannerDay),
                            selected=item.version in selectedLookup,onSelect={toggle(item)}){open(item)}
                        else NexusCompactFileRow(item.name,item.mime,item.size,item.modified,
                            folder=item.folder,account=labels[item.scope].takeIf{selected.size>1},
                            png=if(!item.folder&&NexusCardMarker.possible(item.mime,item.name))item.uri else null,
                            audioKey=if(!item.folder&&item.mime.startsWith("audio/"))
                                remember(item.version){NexusObservedAudio.cloud(item.uri)} else null,
                            selected=item.version in selectedLookup,music=musicDirectory,
                            onOpen={open(item)},
                            onSelect={toggle(item)},
                            onDetails=if(item.folder||!rowControls)null else ({
                                if(canUseRowControls(item))details(item)
                            }))
                    }
                    if(busy)item{LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))}
                }
            }else if (bookLayout&&bookShelf.isNotEmpty()) {
                val pager = rememberPagerState(pageCount = { bookShelf.size })
                NexusRestorePagerAnchor(pager,bookShelf.map{it.version},anchorContext+":book-shelf",allPagesLoaded,hasMore&&!busy,::more,bookAnchor,bookShelf.map{it.stableIdentity})
                LaunchedEffect(pager.settledPage, bookShelf.size, hasMore, busy) {
                    prefetch(pager.settledPage,bookShelf.size,3)
                    preloadCloudNeighbours(context,bookShelf,pager.settledPage,2)
                }
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
                    val gutter=maxWidth*.025f
                    HorizontalPager(state=pager,contentPadding=PaddingValues(horizontal=gutter),pageSpacing=6.dp,
                        modifier=Modifier.fillMaxSize(),key={bookShelf[it].version}){index->
                        val item=bookShelf[index]
                        val preview=cloudPreview(item,previewDispatcher,book=true)
                        Box(Modifier.fillMaxSize().combinedClickable(onLongClick={
                            toggle(item)
                        },onClick={
                            open(item)
                        }),contentAlignment=Alignment.Center){
                            Column(Modifier.fillMaxSize(),horizontalAlignment=Alignment.CenterHorizontally){
                                Box(Modifier.weight(1f).fillMaxWidth()){CloudPoster(item,preview)}
                                Text(item.name.substringBeforeLast('.'),Modifier.padding(8.dp),color=NexusVisual.text,maxLines=2,overflow=TextOverflow.Ellipsis)
                                Text("${index+1} / ${bookShelf.size}",Modifier.padding(bottom=18.dp),color=NexusVisual.muted,fontSize=11.sp)
                            }
                            if(item.version in selectedLookup)Text("✓",Modifier.align(Alignment.TopEnd).padding(10.dp),color=NexusVisual.accent)
                        }
                    }
                }
            } else if (rows.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    when {
                        accounts.isEmpty() -> TextButton(onClick={connectOpen=true}) { Text("Connect") }
                        !browse.available -> Column(horizontalAlignment=Alignment.CenterHorizontally){
                            Text("This folder is unavailable",color=NexusVisual.muted)
                            TextButton(onClick={
                                if(accountScope.isEmpty())navigate("/","")else onAccount("")
                            }){Text("Return to Gallery")}
                        }
                        selected.isEmpty() -> Column(horizontalAlignment=Alignment.CenterHorizontally){
                            Text("The original storage location is unavailable",color=NexusVisual.muted)
                            TextButton(onClick={if(accountScope.isEmpty())navigate("/","") else onAccount("")}){Text("Return to Gallery")}
                        }
                        busy || !failed && directory.next.isEmpty() -> CircularProgressIndicator(color = NexusVisual.silver)
                        failed -> Column(horizontalAlignment=Alignment.CenterHorizontally){
                            Text(directory.failures.values.distinct().joinToString(" ").ifBlank{"Folder unavailable."},
                                modifier=Modifier.padding(horizontal=16.dp),color=NexusVisual.muted)
                            if(path!="/")TextButton(onClick=::up){Text("Parent folder")}
                            TextButton(onClick={requestMore(refresh=true)}){Text("Retry")}
                        }
                        else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(if (query.isBlank()&&!metadataFilter.active) "No files in this folder" else "No matches in this folder",
                                color = NexusVisual.muted)
                            if(metadataFilter.active)TextButton(onClick={filterDraft=NexusGalleryFilter().encode()}){Text("Clear filter")}
                            if (hasMore) TextButton(onClick = ::more) { Text("Find more files in this folder") }
                        }
                    }
                }
            } else if (bookEligible&&!bookLayout) {
                val grid=rememberLazyGridState()
                NexusRestoreGridAnchor(grid,rows.map{it.version},anchorContext+":mixed-grid",allPagesLoaded,hasMore&&!busy,::more,bookAnchor,rows.map{it.stableIdentity})
                val last by remember{derivedStateOf{grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1}}
                LaunchedEffect(last,rows.size,hasMore,busy){
                    prefetch(last,rows.size,6)
                    preloadCloudNeighbours(context,rows,last,6,gridPreviewEdge(context,2))
                }
                LazyVerticalGrid(columns=GridCells.Fixed(2),state=grid,modifier=Modifier.weight(1f),
                    contentPadding=PaddingValues(8.dp),horizontalArrangement=Arrangement.spacedBy(8.dp),
                    verticalArrangement=Arrangement.spacedBy(10.dp)){
                    items(rows,key={it.version}){item->
                        val state=cloudPreviewState(item,previewDispatcher,true,targetEdge=gridPreviewEdge(context,2))
                        val bitmap=state.image
                        Column(Modifier.fillMaxWidth()
                            .combinedClickable(onClick={open(item)},onLongClick={toggle(item)})){
                            Box(Modifier.fillMaxWidth().aspectRatio(.70f).background(NexusVisual.imageBackdrop),contentAlignment=Alignment.Center){
                                if(bitmap!=null)Image(bitmap.asImageBitmap(),item.name,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                                else if(rowControls)NexusPreviewRecovery(item.name,guardedRetry(item,state))
                                else NexusMediaGlyph("book",NexusVisual.muted,Modifier.size(34.dp))
                                if(item.version in selectedLookup)Text("✓",Modifier.align(Alignment.TopEnd).padding(10.dp),color=NexusVisual.accent)
                            }
                            Text(item.name,Modifier.padding(5.dp),color=NexusVisual.text,maxLines=2,overflow=TextOverflow.Ellipsis)
                        }
                    }
                }
            } else if (videoShelf&&!videoFeed) {
                var last by remember{mutableIntStateOf(-1)}
                LaunchedEffect(last,rows.size,hasMore,busy){
                    prefetch(last,rows.size,6)
                    preloadCloudNeighbours(context,rows,last,6,gridPreviewEdge(context,2))
                }
                NexusTwoColumnVideoGrid(rows,Modifier.weight(1f),keyOf={it.version},onVisible={last=it},
                    autoplayEnabled=false, // ordinary Gallery uses the locally prepared poster only
                    anchorScope=anchorContext+":video-grid",entriesComplete=allPagesLoaded,restoreCanPage=hasMore&&!busy,onMissingAnchor=::more,
                    linkedAnchor=videoAnchor,identityOf={it.stableIdentity},
                    footer={if(busy)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
                        Spacer(Modifier.height(64.dp))}){item,active->
                    NexusCloudVideoTile(item.name,item.uri,item.version,item.size,item.modified,
                        item.parent,item.listingPage,item.objectId,item.version in selectedLookup,
                        {open(item)},{toggle(item)},autoplay=active,onOpenAt={position->open(item,position)},
                        canRetry=if(rowControls)({canUseRowControls(item)}) else null)
                }
            } else if (!(videoShelf&&videoFeed)) {
                var last by remember{mutableIntStateOf(-1)}
                LaunchedEffect(last,rows.size,hasMore,busy,density){
                    prefetch(last,rows.size,6)
                    preloadCloudNeighbours(context,rows,last,6,gridPreviewEdge(context,density))
                }
                NexusAdaptiveGallery(rows,density,{density=it;lastDensitySetting=it},Modifier.weight(1f).fillMaxWidth(),
                    keyOf={it.version},initialRatio={item->
                        when{
                            item.mime.startsWith("video/")->16f/9f
                            NexusFolderPolicy.visible("Books",item.path,item.mime,false)->.70f
                            item.mime.startsWith("image/")->1f
                            else->3.8f
                        }
                    },onVisible={last=it},contentPadding=PaddingValues(bottom=4.dp),
                    anchorScope=anchorContext+":artwork-grid",entriesComplete=allPagesLoaded,
                    restoreCanPage=hasMore&&!busy,onMissingAnchor={requestMore()},
                    allowAnimation=false){item,cellSize,onRatio->
                        val book=NexusFolderPolicy.visible("Books",item.path,item.mime,false)
                        val optionalPreview=NexusMediaPreviews.optionalVisual(item.name)||item.mime.startsWith("audio/")
                        val visual=book||item.mime.startsWith("image/")||item.mime.startsWith("video/")||optionalPreview
                        val state=if(visual)cloudPreviewState(item,previewDispatcher,book,allowOriginal=false,targetEdge=gridPreviewEdge(context,density)) else null
                        val bitmap=state?.image
                        bitmap?.let{image->SideEffect{onRatio(image.width.toFloat()/image.height.coerceAtLeast(1))}}
                        val chosen=item.version in selectedLookup
                        Box(cellSize
                            .background(NexusVisual.imageBackdrop)
                            .combinedClickable(onLongClick={toggle(item)},onClick={open(item)}),
                            contentAlignment=Alignment.Center){
                            if(bitmap!=null){
                                Image(bitmap.asImageBitmap(),item.name,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                            }else if(state!=null&&rowControls&&!optionalPreview){
                                NexusPreviewRecovery(item.name,guardedRetry(item,state))
                            }else{
                                Column(Modifier.padding(9.dp),horizontalAlignment=Alignment.CenterHorizontally){
                                    if(visual)NexusMediaGlyph("image",NexusVisual.muted,Modifier.size(16.dp))
                                    Text(item.name,color=NexusVisual.text,style=MaterialTheme.typography.labelSmall,
                                        maxLines=2,overflow=TextOverflow.Ellipsis)
                                    if(!visual)Text(item.name.substringAfterLast('.', "File").uppercase(),
                                        color=NexusVisual.muted,style=MaterialTheme.typography.labelSmall)
                                }
                            }
                            if(!chosen&&NexusCardMarker.possible(item.mime,item.name))
                                NexusCardMarker.badge(item.uri,Modifier.align(Alignment.BottomStart).padding(4.dp))
                            if(chosen)Text("✓",Modifier.align(Alignment.TopEnd).padding(10.dp),color=NexusVisual.silver)
                        }
                }
            } else if (videoShelf) {
                val pager = rememberPagerState(pageCount = { rows.size })
                val restoring=NexusRestorePagerAnchor(pager,rows.map{it.version},anchorContext+":video-feed",allPagesLoaded,hasMore&&!busy,::more,videoAnchor,rows.map{it.stableIdentity})
                LaunchedEffect(pager.settledPage, rows.size, hasMore, busy) {
                    prefetch(pager.settledPage, rows.size, 3)
                    preloadCloudNeighbours(context,rows,pager.settledPage,2)
                }
                VerticalPager(state = pager, modifier = Modifier.weight(1f).fillMaxWidth(), key = { rows[it].version }) { index ->
                    val item = rows[index]
                    val active = NexusInlinePreviewAllowed(previewEnabled&&feedPlaybackRequested) && !restoring && !selectionActive &&
                        !pager.isScrollInProgress && index == pager.settledPage
                    val state=cloudPreviewState(item,previewDispatcher,book=false)
                    NexusVideoPage(item.name,item.uri,guardedRetry(item,state),
                        active,item.version in selectedLookup,onLong={toggle(item)},
                        durationKey=remember(item.version){com.openlocal.office.core.FgVideoTiming.cloudKey(item.uri)},
                        previewControls=rowControls) { position ->
                        open(item,position)
                    }
                }
            }
        if(!defaultView&&!indexedOrder&&browse.available&&selected.isNotEmpty()){
            Box(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(Color.Transparent,Color.Black.copy(alpha=.65f))))){
                Row(Modifier.padding(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically){
                    Text(if(failed)"Sort pending: folder read incomplete" else "Ordering folder · ${directory.cachedRows} entries read",
                        Modifier.weight(1f),fontSize=12.sp,color=NexusVisual.text)
                    TextButton(onClick={if(viewOrder=="Folder order")filterDraft=NexusGalleryFilter().encode() else viewOrder="Folder order"}){
                        Text(if(viewOrder=="Folder order")"Clear filter" else "Cancel sort")
                    }
                }
            }
        }
        }
        if(selectionActive){
            val exact=selectedItems.size==selectedKeys.size&&selectedItems.all{it.objectId.toLongOrNull()?.let{v->v>0}==true}
            val ref=bulkRef
            val running=ref?.state in setOf("AUTHORIZED","RUNNING","PAUSED")
            val selectionReady=!selectAllWhenReady&&!bulkRestoring&&!selectionState.restoring&&!bulkToggle&&browse.available
            val canOperate=selectionReady&&if(ref!=null)ref.count>0 else exact&&selectedItems.isNotEmpty()
            fun act(mode:String){
                if(!canOperate)return
                if(ref!=null){
                    NexusCloudTreeActions.showBulk(activity,ref,requestedMode=mode,updated={latest->
                        if(bulkRef?.id==latest.id)bulkRef=latest
                    },changed={
                        if(bulkRef?.id==ref.id)clearBulkSelection()
                        refreshAfterAction=true
                    })
                }else{
                    if(!currentSelection(selectedItems))return
                    val targets=selectedItems.map{NexusCloudTreeOrganization.Pick(it.scope,it.path,it.objectId.toLong(),false,it.size,it.modified,it.checksum)}
                    NexusCloudTreeActions.performSelected(activity,targets,selectedFiles.map{it.uri},mode){refreshAfterAction=true}
                }
            }
            Row(Modifier.align(Alignment.TopCenter).fillMaxWidth().background(
                Brush.verticalGradient(listOf(Color.Black.copy(alpha=.78f),Color.Transparent))).padding(6.dp),
                verticalAlignment=Alignment.CenterVertically){
                TextButton(onClick=::clearBulkSelection){Text("×",fontSize=22.sp)}
                Text(when{
                    bulkRestoring||selectionState.restoring->"Restoring selection"
                    selectAllWhenReady->"Preparing selection…"
                    ref!=null&&running->"${ref.verified} / ${ref.count} verified"
                    ref!=null->"${ref.count} selected"
                    !exact->"${selectedItems.size} / ${selectedKeys.size} available"
                    else->"${selectedKeys.size} selected"
                },Modifier.weight(1f),color=NexusVisual.text)
                if(!exact&&ref==null&&!selectAllWhenReady&&failed)TextButton(onClick={requestMore(refresh=true)},enabled=!busy){Text("Retry")}
                if(ref==null&&(gameProjection==null||bulkRestoring||selectAllWhenReady))TextButton(onClick={if(selectAllWhenReady)cancelFullSelection()else beginFullSelection()},enabled=!busy){
                    Text(if(selectAllWhenReady)"Cancel" else "Select all",color=NexusVisual.text)
                }
            }
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(
                Brush.verticalGradient(listOf(Color.Transparent,Color.Black.copy(alpha=.88f)))).padding(horizontal=16.dp,vertical=20.dp),
                horizontalArrangement=Arrangement.SpaceBetween){
                if(running)TextButton(onClick={act(ref?.mode?:"Copy")},enabled=canOperate){Text("Resume ${ref?.mode}")}
                else listOf("Copy","Move","Delete").forEach{mode->
                    TextButton(onClick={act(mode)},enabled=canOperate){
                        Text(mode,color=if(mode=="Delete")Color(0xffCF9FA3) else NexusVisual.text)
                    }
                }
            }
        }
        if(folderTools&&path!="/"){
            Row(Modifier.align(Alignment.TopStart).fillMaxWidth().background(
                Brush.verticalGradient(listOf(Color.Black.copy(alpha=.68f),Color.Transparent)))
                .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Top+WindowInsetsSides.Horizontal))
                .padding(start=4.dp,end=0.dp,top=10.dp),verticalAlignment=Alignment.CenterVertically){
                TextButton(onClick=::up){Text("‹",color=NexusVisual.text,fontSize=24.sp)}
                Text(path.substringAfterLast('/'),Modifier.weight(1f),color=NexusVisual.text,maxLines=1,overflow=TextOverflow.Ellipsis)
                if(bookEligible)NexusFloatingAction(if(bookLayout)"Gallery" else "Folder","Toggle book covers and grid"){coverView=!bookLayout}
                if(videoShelf)NexusFloatingAction("Gallery","Toggle stills and video feed"){videoFeed=!videoFeed;feedPlaybackRequested=videoFeed}
                Spacer(Modifier.width(48.dp))
                NexusFloatingAction("Filter","Order and filter"){handoff.cancel();filterDialog=true}
            }
        }


        if(busy&&folderHasContent)LinearProgressIndicator(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp),
            color=NexusVisual.silver,trackColor=NexusVisual.panel)


        }
    }
}

internal object NexusBannerRotation {
    val launchId=java.util.UUID.randomUUID().toString()
    fun returnedDay(previous:Long,localDay:Long,returned:Boolean,obscured:Boolean):Long =
        if(returned&&!obscured)localDay else previous
}

/** Do not rotate while an owner is continuously browsing at midnight.
 * A real directory entry, closing the in-place Gallery original or
 * returning to the foreground is the next legitimate opportunity. */
@Composable
internal fun rememberNexusBannerDay(scope:String,obscured:Boolean):Long{
    val owner=androidx.lifecycle.compose.LocalLifecycleOwner.current
    var day by remember(scope){mutableLongStateOf(java.time.LocalDate.now().toEpochDay())}
    val currentlyObscured by rememberUpdatedState(obscured)
    fun returned(){
        day=NexusBannerRotation.returnedDay(day,java.time.LocalDate.now().toEpochDay(),true,currentlyObscured)
    }
    LaunchedEffect(scope,obscured){
        if(!obscured)returned()
    }
    DisposableEffect(owner,scope){
        val observer=androidx.lifecycle.LifecycleEventObserver{_,event->
            if(event==androidx.lifecycle.Lifecycle.Event.ON_RESUME)returned()
        }
        owner.lifecycle.addObserver(observer)
        onDispose{owner.lifecycle.removeObserver(observer)}
    }
    return day
}

internal data class FolderBanner(val bitmap:Bitmap,val alignment:Alignment,val scale:ContentScale)

internal fun subjectAwareBanner(context:Context,item:CloudMedia,bitmap:Bitmap):FolderBanner {
    val fallback=FolderBanner(bitmap,folderBannerAlignment(bitmap),ContentScale.Crop)
    val checksum=item.checksum?.takeIf{it.matches(Regex("[a-f0-9]{32}"))}?:return fallback
    val id=item.objectId.toLongOrNull()?.takeIf{it>0}?:return fallback
    if(!item.mime.startsWith("image/"))return fallback
    val regions=try{
        val exact=NexusCloudIdentity.boundArtwork(context,item.uri,
            NexusCloudOperations.Remote(item.scope,id,item.path,item.size,checksum))?:return fallback
        com.ailm.android.runtime.StandaloneRuntime.nexusGalleryBannerSubjectBounds(context,exact.imageId,exact.uri,
            item.size,item.modified,checksum)
    }catch(cancelled:java.io.InterruptedIOException){throw cancelled}
    catch(_:Exception){return fallback}
    val aspect=bitmap.width.toDouble()/bitmap.height
    val subjects=regions.filter{kotlin.math.abs(it.sourceAspect/aspect-1)<.02}
    if(subjects.isEmpty())return fallback
    val ratio=3.2
    val vertical=aspect<ratio
    val visible=if(vertical)aspect/ratio else ratio/aspect
    if(visible>=.999)return FolderBanner(bitmap,Alignment.Center,ContentScale.Crop)
    fun start(r:com.ailm.android.runtime.NexusGallerySubjectBounds.Bounds)=if(vertical)r.top else r.left
    fun end(r:com.ailm.android.runtime.NexusGallerySubjectBounds.Bounds)=if(vertical)r.bottom else r.right
    val candidates=(subjects.flatMap{r->listOf(start(r),end(r)-visible,(start(r)+end(r)-visible)/2)}+listOf(0.0,1-visible))
        .map{it.coerceIn(0.0,1-visible)}
    fun coverage(r:com.ailm.android.runtime.NexusGallerySubjectBounds.Bounds,offset:Double)=
        ((minOf(end(r),offset+visible)-maxOf(start(r),offset)).coerceAtLeast(0.0)/(end(r)-start(r)))
    val best=candidates.maxByOrNull{offset->subjects.sumOf{r->coverage(r,offset)*kotlin.math.sqrt(r.prominence)}}?:return fallback
    // A wide crop cannot preserve every distant subject. In that case show
    // the actual full preview on the charcoal banner rather than severing
    // an important subject, or synthesizing missing artwork.
    if(subjects.any{coverage(it,best)<.65})return FolderBanner(bitmap,Alignment.Center,ContentScale.Fit)
    val bias=(2*best/(1-visible)-1).toFloat().coerceIn(-1f,1f)
    return FolderBanner(bitmap,if(vertical)androidx.compose.ui.BiasAlignment(0f,bias)
        else androidx.compose.ui.BiasAlignment(bias,0f),ContentScale.Crop)
}

@Composable
private fun folderPreview(
    folder:CloudMedia,
    clients:ConcurrentHashMap<String,FgTeraboxClient>,
    listingDispatcher:kotlinx.coroutines.CoroutineDispatcher,
    previewDispatcher:kotlinx.coroutines.CoroutineDispatcher,
    samples:LruCache<String,CloudMedia>,
    day:Long,
    allowNetwork:Boolean=false,
    onlyWarm:Boolean=false
):FolderBanner?{
    val context=LocalContext.current.applicationContext
    val rotation=remember(folder.version,day){day.toString()+":"+NexusBannerRotation.launchId}
    val prefs=remember(context){context.getSharedPreferences("nexus_folder_banners",Context.MODE_PRIVATE)}
    val identity=remember(folder.scope,folder.objectId,folder.path){
        NexusCorpusProtocol.digest(folder.scope+":"+folder.objectId+":"+folder.path)
    }
    val retainedSample=samples.get(identity)
    val warm=remember(folder.version,retainedSample?.version){
        retainedSample?.let{sample->
            NexusMediaPreviews.cachedCloud(context,sample.scope,sample.path,sample.size,sample.modified,
                sample.objectId,NexusMediaPreviews.bookCover(sample.path),sample.checksum)
        }?.let{FolderBanner(it,folderBannerAlignment(it),ContentScale.Crop)}
    }
    val banner by produceState<FolderBanner?>(warm,folder.version,day,samples){
        val prefix=folder.path.trimEnd('/')+"/"
        val chosenPath=prefs.getString(identity+":path","").orEmpty().takeIf{it.startsWith(prefix)}
        val chosenRotation=prefs.getString(identity+":rotation","")
        // The last real descendant is an exact local lookup, not a cursor
        // positioned one character before its name. Restore it first even
        // when a cold-start or new local-day rotation is due, so the cover cannot become blank.
        val existing=try{runInterruptible(listingDispatcher){
            val p=chosenPath?:return@runInterruptible null
            val row=com.openlocal.office.core.FgTeraboxSearchIndex.cachedPreviewMetadata(context,folder.scope,p,-1L)
                ?:return@runInterruptible null
            val item=CloudMedia(folder.scope,p.substringAfterLast('/'),p,row.parent,row.size,row.modified,row.page,false,row.objectId,row.checksum)
            val cached=NexusMediaPreviews.cachedCloudDisk(context,item.uri,NexusMediaPreviews.bookCover(p),
                item.size,item.modified,item.objectId,queueMissing=false)?:return@runInterruptible null
            item to cached
        }}catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){null}
        if(existing!=null){
            val (item,pixels)=existing
            value=FolderBanner(pixels,folderBannerAlignment(pixels),ContentScale.Crop)
            samples.put(identity,item)
            if(chosenRotation==rotation){
                value=try{runInterruptible(previewDispatcher){subjectAwareBanner(context,item,pixels)}}
                    catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){value}
                return@produceState
            }
        }
        // Keyset over just observed durable candidates, not unprepared
        // catalogue rows. Every current candidate is independently checked
        // against the retained source revision and actual on-disk pixels.
        NexusPreviewPreparation.watch(folder.scope,prefix).use{watch->
        while(true){
            val observed=watch.version()
            val result=try{runInterruptible(listingDispatcher){
                val relative=chosenPath?.removePrefix(prefix)
                val previousBranch=relative?.substringBefore('/')
                // The child path range begins at slash and ends before "0"
                // under the same BINARY collation as bannerReadyPaths.
                // Jump the whole prior descendant branch, then wrap once.
                val branchEnd=if(relative!=null&&'/' in relative)prefix+previousBranch+"0" else chosenPath.orEmpty()
                fun scan(start:String,excludePrior:Boolean):Pair<CloudMedia,Bitmap>?{
                    var after=start
                    var wrapped=false
                    while(true){
                        val paths=NexusPreviewPreparation.bannerReadyPaths(context,folder.scope,folder.path,after,64)
                        if(paths.isEmpty()){
                            if(wrapped||start.isEmpty())return null
                            after="";wrapped=true;continue
                        }
                        val batch=com.openlocal.office.core.FgTeraboxSearchIndex.cachedPreparedFolderBanners(context,folder.scope,folder.path,paths)
                        for(row in batch){
                            if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Banner cancelled")
                            val branch=row.path.removePrefix(prefix).substringBefore('/')
                            // During wrap stop before descending into the
                            // previous large branch; same-branch fallback
                            // is an independent pass only if none other exists.
                            if(excludePrior&&branch==previousBranch)continue
                            if(row.path==chosenPath)continue
                            val item=CloudMedia(row.scope,row.name,row.path,row.parent,row.size,row.modified,row.page,false,row.objectId,row.checksum)
                            val cached=NexusMediaPreviews.cachedCloudDisk(context,item.uri,
                                NexusMediaPreviews.bookCover(item.path),item.size,item.modified,item.objectId,queueMissing=false)
                            if(cached!=null)return item to cached
                        }
                        after=paths.last()
                        if(wrapped&&after>=start)return null
                        // Jump the previous branch on wrapped traversal too.
                        if(excludePrior&&relative!=null&&'/' in relative&&after.startsWith(prefix+previousBranch+"/"))after=branchEnd
                    }
                }
                scan(branchEnd,true)?:scan(chosenPath.orEmpty(),false)?:existing
            }}catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){null}
            if(result!=null){
                val (item,pixels)=result
                value=FolderBanner(pixels,folderBannerAlignment(pixels),ContentScale.Crop)
                samples.put(identity,item)
                prefs.edit().putString(identity+":path",item.path).putString(identity+":rotation",rotation).apply()
                value=try{runInterruptible(previewDispatcher){subjectAwareBanner(context,item,pixels)}}
                    catch(cancelled:CancellationException){throw cancelled}catch(_:Exception){value}
                break
            }
            // Existing valid pixels stay in view. Background preparation
            // keeps traversing the complete catalogue independently.
            watch.awaitChange(observed)
        }
        }
    }
    return banner
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun FolderTile(item: CloudMedia, account: String?, modifier: Modifier, preview:FolderBanner?,
                       selected:Boolean=false,onSelect:(()->Unit)?=null,onOpen: () -> Unit) {
    Box(modifier.clickable(onClick=onOpen).background(NexusVisual.imageBackdrop)){
        if(preview!=null)Image(preview.bitmap.asImageBitmap(),null,Modifier.fillMaxSize(),contentScale=preview.scale,alignment=preview.alignment)
        Box(Modifier.fillMaxSize().background(Brush.horizontalGradient(listOf(Color.Black.copy(alpha=.64f),Color.Black.copy(alpha=.10f),Color.Transparent))))
        Text(item.name,Modifier.align(Alignment.CenterStart).padding(horizontal=20.dp),color=NexusVisual.text,
            style=MaterialTheme.typography.titleMedium,maxLines=2,overflow=TextOverflow.Ellipsis)
    }
}

/** Sample a small saliency grid directly from the cached preview. Prefer
 * edges/detail near the upper centre rather than blindly centering a crop. */
internal fun folderBannerAlignment(bitmap:Bitmap):Alignment{
    if(bitmap.width<3||bitmap.height<3||bitmap.config==Bitmap.Config.HARDWARE)return Alignment.Center
    var sx=0.0;var sy=0.0;var total=0.0
    fun luminance(pixel:Int)=.2126*android.graphics.Color.red(pixel)+.7152*android.graphics.Color.green(pixel)+.0722*android.graphics.Color.blue(pixel)
    for(y in 1 until 16)for(x in 1 until 16){
        val px=x*(bitmap.width-1)/16;val py=y*(bitmap.height-1)/16
        val dx=(bitmap.width/32).coerceAtLeast(1);val dy=(bitmap.height/32).coerceAtLeast(1)
        val horizontal=kotlin.math.abs(luminance(bitmap.getPixel((px+dx).coerceAtMost(bitmap.width-1),py))-
            luminance(bitmap.getPixel((px-dx).coerceAtLeast(0),py)))
        val vertical=kotlin.math.abs(luminance(bitmap.getPixel(px,(py+dy).coerceAtMost(bitmap.height-1)))-
            luminance(bitmap.getPixel(px,(py-dy).coerceAtLeast(0))))
        val weight=(1+horizontal+vertical)*(1.5-kotlin.math.abs(x-8)/16.0)*(1.35-kotlin.math.abs(y-6)/16.0)
        sx+=x*weight;sy+=y*weight;total+=weight
    }
    return androidx.compose.ui.BiasAlignment(((sx/total-8)/8).toFloat().coerceIn(-1f,1f),
        ((sy/total-8)/8).toFloat().coerceIn(-1f,1f))
}

@Composable
internal fun NexusMediaGlyph(kind:String,tint:Color,modifier:Modifier=Modifier){
    Canvas(modifier){
        val u=size.minDimension/24f
        val stroke=androidx.compose.ui.graphics.drawscope.Stroke(1.6f*u,cap=androidx.compose.ui.graphics.StrokeCap.Round,join=androidx.compose.ui.graphics.StrokeJoin.Round)
        val p=androidx.compose.ui.graphics.Path()
        if(kind=="folder"){
            p.moveTo(2.5f*u,6f*u);p.lineTo(9f*u,6f*u);p.lineTo(11.5f*u,9f*u);p.lineTo(21.5f*u,9f*u)
            p.lineTo(21.5f*u,20f*u);p.lineTo(2.5f*u,20f*u);p.close()
            drawPath(p,tint,style=stroke)
        }else if(kind=="video"){
            drawRoundRect(tint,topLeft=androidx.compose.ui.geometry.Offset(2f*u,3f*u),size=androidx.compose.ui.geometry.Size(20f*u,18f*u),cornerRadius=androidx.compose.ui.geometry.CornerRadius(2f*u),style=stroke)
            p.moveTo(10f*u,8f*u);p.lineTo(16f*u,12f*u);p.lineTo(10f*u,16f*u);p.close()
            drawPath(p,tint,style=stroke)
        }else if(kind in setOf("book","comic","pdf")){
            p.moveTo(12f*u,6f*u);p.cubicTo(9f*u,4f*u,5f*u,4f*u,2f*u,5f*u);p.lineTo(2f*u,19f*u)
            p.cubicTo(5f*u,18f*u,9f*u,18f*u,12f*u,20f*u);p.cubicTo(15f*u,18f*u,19f*u,18f*u,22f*u,19f*u)
            p.lineTo(22f*u,5f*u);p.cubicTo(19f*u,4f*u,15f*u,4f*u,12f*u,6f*u);p.lineTo(12f*u,20f*u)
            drawPath(p,tint,style=stroke)
        }else if(kind=="image"){
            drawRoundRect(tint,topLeft=androidx.compose.ui.geometry.Offset(2f*u,3f*u),size=androidx.compose.ui.geometry.Size(20f*u,18f*u),cornerRadius=androidx.compose.ui.geometry.CornerRadius(2f*u),style=stroke)
            p.moveTo(3f*u,18f*u);p.lineTo(9f*u,12f*u);p.lineTo(13f*u,16f*u);p.lineTo(17f*u,11f*u);p.lineTo(21f*u,16f*u)
            drawPath(p,tint,style=stroke)
            drawCircle(tint,1.8f*u,androidx.compose.ui.geometry.Offset(8f*u,8f*u))
        }else{
            p.moveTo(5f*u,3f*u);p.lineTo(14f*u,3f*u);p.lineTo(19f*u,8f*u);p.lineTo(19f*u,21f*u);p.lineTo(5f*u,21f*u);p.close()
            p.moveTo(14f*u,3f*u);p.lineTo(14f*u,9f*u);p.lineTo(19f*u,9f*u)
            drawPath(p,tint,style=stroke)
        }
    }
}

// The authoritative WebP stays full-size. A two-column/tighter grid only
// needs enough decoded pixels for the physical cell and typical aspect.
internal fun gridPreviewEdge(context:Context,columns:Int)=
    (context.resources.displayMetrics.widthPixels.toLong()*17/(10*columns.coerceAtLeast(1))).coerceIn(256L,1920L).toInt()

private suspend fun preloadCloudNeighbours(context:Context,items:List<CloudMedia>,at:Int,count:Int,targetEdge:Int=0){
    if(at<0||items.isEmpty())return
    // Nearby exact metadata in the current order only; an async projection
    // update must not substitute old ordinal assumptions for source identity.
    val candidates=items.subList((at-count/2).coerceIn(0,items.size),
        (at+count+1).coerceIn(0,items.size)).filter{item->
        !item.folder&&item.size>0&&item.modified>0&&item.objectId.toLongOrNull()?.let{it>0}==true&&
            (item.mime.startsWith("image/")||item.mime.startsWith("video/")||item.mime.startsWith("audio/")||
                NexusMediaPreviews.optionalVisual(item.path))
    }.map{NexusCloudPreviewSource(it.scope,it.path,it.name,it.size,it.modified,it.objectId,it.checksum,
        NexusMediaPreviews.bookCover(it.path))}
    NexusMediaPreviews.preload(context,candidates,targetEdge)
}

@Composable
private fun cloudPreview(
    item: CloudMedia,
    dispatcher: kotlinx.coroutines.CoroutineDispatcher,
    book: Boolean,
    allowOriginal:Boolean=true
): Bitmap? = cloudPreviewState(item,dispatcher,book,allowOriginal).image

@Composable
private fun cloudPreviewState(
    item: CloudMedia,
    dispatcher: kotlinx.coroutines.CoroutineDispatcher,
    book: Boolean,
    allowOriginal:Boolean=true,
    targetEdge:Int=0
): HomePreview {
    val context = LocalContext.current
    val restored=NexusPreviewRestoration.version(item.uri).toString()+":"+NexusMediaPreviews.modelEpoch(item.path)
    val warm=remember(item.version,book,restored,targetEdge){
        NexusMediaPreviews.cachedCloud(context,item.scope,item.path,item.size,item.modified,item.objectId,book,item.checksum,targetEdge)
    }
    val state=homePreview("cloud:$book:$allowOriginal:${item.version}:$restored:$targetEdge",warm){publish,onFailure->
        if(targetEdge>0){
            if(warm==null)NexusMediaPreviews.awaitPreparedSized(context,item.uri,book,item.size,item.modified,item.objectId,targetEdge,publish)
        }else if(book){
            if(warm==null)NexusMediaPreviews.awaitPrepared(context,item.uri,true,item.size,item.modified,item.objectId,publish)
        }else{
            // The same bounded quick/original workers deliver pixels first.
            // A later upgrade failure must not discard an existing preview.
            NexusMediaPreviews.observePreview(context,item.uri,item.version,item.size,item.modified,
                item.parent,item.listingPage,item.objectId,warm,allowOriginal,onFailure,publish)
        }
    }
    return state
}

@Composable
private fun CloudPoster(item: CloudMedia, bitmap: Bitmap?) {
    Box(Modifier.fillMaxSize(),contentAlignment=Alignment.Center){
        if(bitmap!=null)Image(bitmap.asImageBitmap(),item.name,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
        else Box(Modifier.fillMaxWidth().padding(10.dp),contentAlignment=Alignment.Center){
            Text(item.name,color=NexusVisual.text,maxLines=3,overflow=TextOverflow.Ellipsis,
                modifier=Modifier.padding(12.dp))
        }
    }
}
