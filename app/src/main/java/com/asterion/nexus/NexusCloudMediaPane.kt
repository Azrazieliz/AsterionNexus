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
import com.openlocal.office.core.FgFilenameSearch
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

private data class CloudMedia(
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
            if(keyset==null)"" else order,filter.name,filter.minimum,filter.maximum,folderId=folderId)
    }
    val folders = mutableStateListOf<CloudMedia>()
    val files = mutableStateListOf<CloudMedia>()
    val next = mutableStateMapOf<String, Int>()
    val errors = mutableStateMapOf<String, Int>()
    val refreshErrors = mutableStateMapOf<String, Int>()
    data class IndexedCursor(val generation:Int,val after:String?)
    val indexed = mutableMapOf<String,IndexedCursor>()
    fun hasPage(account:String,page:Int)=pages.containsKey(account to page)
    fun loadedPageCount(account:String)=pages.keys.count{it.first==account}.coerceAtLeast(1)
    fun replaceIndexed(account:String,retained:List<com.openlocal.office.core.FgTeraboxSearchIndex.RetainedDirectoryPage>){
        require(retained.isNotEmpty())
        // Keep the entire previously loaded browsing window until its
        // refreshed keyset is ready. Do not clear the gallery after page 1.
        pages.keys.removeAll{it.first==account}
        providerBoundaries.keys.removeAll{it.first==account}
        retained.forEachIndexed{i,page->
            pages[account to i+1]=page.rows.map{row->
                CloudMedia(account,row.name,row.path,row.parent,row.size,row.modified,row.page,
                    row.kind=="folder",row.objectId,row.checksum)
            }
        }
        val tail=retained.last()
        indexed[account]=IndexedCursor(tail.generation,tail.nextAfter)
        next[account]=if(tail.nextAfter==null)0 else retained.size+1
        present.clear();folders.clear();files.clear()
        pages.values.forEach(::append)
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
    fun update(account:String,path:String,page:Int,raw:JSONArray,refresh:Boolean=false){
        val boundary=NexusCloudPlaybackCursor.providerFingerprint(path,raw)
        val entries=records(account,path,page,raw)
        if(entries.size!=raw.length())throw java.io.IOException("Incomplete directory metadata; refresh the folder")
        updateRecords(account,page,entries,raw.length()>=FgTeraboxClient.pageSize(),refresh)
        if(refresh&&page==1)providerBoundaries.keys.removeAll{it.first==account}
        providerBoundaries[account to page]=boundary
    }
    /** Replace a provider window only after all of its refreshed pages have
     * arrived. The caller never mixes old offsets with a changed first page. */
    fun replaceProvider(account:String,path:String,rawPages:List<JSONArray>){
        require(rawPages.isNotEmpty())
        val replacement=rawPages.mapIndexed{index,raw->records(account,path,index+1,raw)}
        val boundaries=rawPages.map{NexusCloudPlaybackCursor.providerFingerprint(path,it)}
        if(replacement.zip(rawPages).any{(entries,raw)->entries.size!=raw.length()})
            throw java.io.IOException("Incomplete directory metadata; retained window preserved")
        NexusFolderViewPolicy.requireDisjoint(emptyList(),replacement.flatten().map{it.key})
        pages.keys.removeAll{it.first==account}
        providerBoundaries.keys.removeAll{it.first==account}
        replacement.forEachIndexed{index,entries->
            pages[account to index+1]=entries
            providerBoundaries[account to index+1]=boundaries[index]
        }
        indexed.remove(account)
        val tail=rawPages.last()
        next[account]=if(tail.length()>=FgTeraboxClient.pageSize())rawPages.size+1 else 0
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
        indexed[account]=IndexedCursor(retained.generation,retained.nextAfter)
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
    onManageSources: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as Activity
    val uploadFromPhone=rememberPhoneUploadPicker(activity)
    val accounts=rememberNexusCloudAccess(controls=false,active=previewEnabled)?.snapshot?.accounts?:return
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
    var density by rememberSaveable { mutableIntStateOf(preferences.getInt("gallery_density",3).coerceIn(2,5)) }
    LaunchedEffect(density){preferences.edit().putInt("gallery_density",density).apply()}
    var searchAllFolders by rememberSaveable(accountScope) { mutableStateOf(true) }
    // New Library queries search the account catalog by default. The current-folder
    // view remains an explicit alternative for narrowing a search.
    LaunchedEffect(query) { if (query.isBlank()) searchAllFolders = true }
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
        ?.takeIf{it in NexusFolderViewPolicy.orders}?:"Folder order")}
    var filterName by rememberSaveable(viewKey){mutableStateOf(preferences.getString("name:$viewKey","").orEmpty())}
    var filterMinimum by rememberSaveable(viewKey){mutableStateOf(preferences.getString("minimum:$viewKey","").orEmpty())}
    var filterMaximum by rememberSaveable(viewKey){mutableStateOf(preferences.getString("maximum:$viewKey","").orEmpty())}
    val metadataFilter=NexusFolderMetadataFilter(filterName,filterMinimum.toLongOrNull(),filterMaximum.toLongOrNull())
    var filterDialog by remember{mutableStateOf(false)}
    LaunchedEffect(viewKey,viewOrder,filterName,filterMinimum,filterMaximum){
        preferences.edit().putString("order:$viewKey",viewOrder).putString("name:$viewKey",filterName)
            .putString("minimum:$viewKey",filterMinimum).putString("maximum:$viewKey",filterMaximum).apply()
    }
    val defaultView=viewOrder=="Folder order"&&!metadataFilter.active
    // A replacement directory at the same path must not inherit the old
    // selection, thumbnail samples, held pages or playback frontier.
    val folderId=observedFolderId.takeIf{it>0&&path!="/"&&folder==path&&folderScope==activeAccount}
    val physical=if(browse.available)listOf(path)+selectedIds+listOfNotNull(folderId?.let{"id:$it"})
        else listOf("unavailable",path,activeAccount)
    val physicalKey=org.json.JSONArray(physical).toString()
    val directoryKey=if(defaultView)physicalKey else org.json.JSONArray(
        physical+listOf(viewOrder,filterName,filterMinimum,filterMaximum)).toString()
    // Keep separate scroll anchors for each sort/filter. Presentation and
    // verified preview identities belong to the folder, not to its ordering.
    var coverView by rememberSaveable(physicalKey){mutableStateOf<Boolean?>(null)}
    var videoFeed by rememberSaveable(physicalKey){mutableStateOf(false)}
    var retainedLayout by remember(physicalKey){mutableStateOf<NexusFolderPolicy.PhysicalLayout?>(null)}
    var sampleEpoch by remember(physicalKey){mutableIntStateOf(0)}
    val samples=remember(physicalKey,sampleEpoch){LruCache<String,CloudMedia>(256)}
    fun retainedPage(index:com.openlocal.office.core.FgTeraboxSearchIndex,after:String,generation:Int):
            com.openlocal.office.core.FgTeraboxSearchIndex.RetainedDirectoryPage? {
        folderId?.let{index.requireCompatibleFolder(path,it)}
        return index.retainedDirectoryView(path,after,FgTeraboxClient.pageSize(),generation,viewOrder,
            metadataFilter.name,metadataFilter.minimum,metadataFilter.maximum)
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
            changed->0L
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
    val matcher=remember(query){FgFilenameSearch.Prepared(query)}
    if (browse.available && selected.isNotEmpty() && searchAllFolders && query.trim().length >= 2) {
        BackHandler { searchAllFolders = false; onClearQuery() }
        val searchableAccounts=selected
        // Already browsed account-scoped metadata must not disappear just
        // because the recursive index has not reached that folder.
        val knownMatches by remember(directory,searchableAccounts,matcher){
            val byScope=searchableAccounts.associateBy{it.scope}
            derivedStateOf{
                (directory.folders.asSequence()+directory.files.asSequence()).mapNotNull{item->
                    val owner=byScope[item.scope]?:return@mapNotNull null
                    if(matcher.rank(item.name)<0)return@mapNotNull null
                    FolderMatch(owner,item.path,item.name,item.mime,item.size,item.folder,item.modified,
                        item.objectId,item.parent,item.listingPage,item.checksum)
                }.toList()
            }
        }
        NexusFolderSearch(searchableAccounts, "All", query, knownMatches=knownMatches,
            onBackToFolder = { searchAllFolders = false },
            onBrowseAccount = onAccount,
            onFolder = { target, owner, identity ->
                navigate(target,owner,identity)
                searchAllFolders = false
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
                    val page = when {
                        initial -> directory.errors[id] ?: if(id !in directory.next)1 else 0
                        refresh -> if(directory.hasPage(id,1))1 else directory.errors[id] ?: directory.refreshErrors[id] ?: 1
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
                            fun confirmLiveFolder(){
                                if(folderId!=null)check(client.directoryIdentity(id,path)==folderId){
                                    "Folder changed. Choose it again from its parent."
                                }
                            }
                            if(savedCursor!=null&&refresh){
                                val loaded=NexusFolderViewPolicy.refreshDepth(directory.loadedPageCount(id),directory.errors[id])
                                val (finished,retained)=runInterruptible(listingDispatcher){
                                    com.openlocal.office.core.FgTeraboxSearchIndex(context,client,id,null).use{index->
                                        val done=index.refreshRetainedDirectory(path,24)
                                        if(!done)return@use false to emptyList<com.openlocal.office.core.FgTeraboxSearchIndex.RetainedDirectoryPage>()
                                        confirmLiveFolder()
                                        val pages=mutableListOf<com.openlocal.office.core.FgTeraboxSearchIndex.RetainedDirectoryPage>()
                                        var after=""
                                        // Refresh can adopt a new catalogue generation; every
                                        // following page must use that exact generation.
                                        var generation=0
                                        repeat(loaded){
                                            val result=retainedPage(index,after,generation)
                                                ?:throw java.io.IOException("Retained directory unavailable")
                                            pages+=result
                                            generation=result.generation
                                            after=result.nextAfter?:return@use done to pages
                                        }
                                        done to pages
                                    }
                                }
                                if(finished){
                                    directory.replaceIndexed(id,retained)
                                    directory.errors.remove(id)
                                    directory.refreshErrors.remove(id)
                                }else directory.refreshErrors[id]=1
                                return@launch
                            }
                            // An explicit refresh of an already browsed provider
                            // window must not erase its later pages on success
                            // of page one or on a partial failure.
                            if(refresh&&page==1&&directory.hasPage(id,1)){
                                val loaded=NexusFolderViewPolicy.refreshDepth(directory.loadedPageCount(id),directory.errors[id])
                                val replacement=runInterruptible(listingDispatcher){
                                    val pages=mutableListOf<JSONArray>()
                                    val paths=hashSetOf<String>()
                                    for(number in 1..loaded){
                                        if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Folder refresh cancelled")
                                        val raw=client.refreshDirectoryPage(path,number)
                                        for(i in 0 until raw.length()){
                                            val child=raw.optJSONObject(i)?.optString("path").orEmpty()
                                            if(!NexusFolderPolicy.directChild(path,child)||!paths.add(child))
                                                throw java.io.IOException("Folder changed during refresh; retained window preserved")
                                        }
                                        pages+=raw
                                        if(raw.length()<FgTeraboxClient.pageSize())break
                                    }
                                    client.requireScope(id)
                                    confirmLiveFolder()
                                    pages
                                }
                                directory.replaceProvider(id,path,replacement)
                                directory.errors.remove(id)
                                directory.refreshErrors.remove(id)
                                return@launch
                            }
                            // Fully indexed directories browse their retained
                            // SQLite catalogue, including pages never opened
                            // in this UI. Do not mix local keysets and remote
                            // offsets, which have different ordering.
                            val retained=if(savedCursor!=null || page==1&&!refresh)
                                runInterruptible(listingDispatcher){
                                    val after=if(page==1)"" else savedCursor?.after
                                        ?:throw java.io.IOException("Missing retained directory cursor")
                                    com.openlocal.office.core.FgTeraboxSearchIndex(context,client,id,null).use{index->
                                        retainedPage(index,after,savedCursor?.generation?:0)
                                    }
                                } else null
                            if(retained!=null){
                                directory.updateIndexed(id,page,retained,refresh)
                            }else{
                                if(savedCursor!=null)throw java.io.IOException("Retained directory unavailable")
                                // A partially indexed directory can still
                                // reopen every persisted provider page offline.
                                // Expiration alone must not trigger refetching
                                // a library that was already enumerated.
                                val result=runInterruptible(listingDispatcher){
                                    val cached=if(refresh)null else client.cachedDirectoryPage(path,page,true)
                                    cached?:client.refreshDirectoryPage(path,page).also{
                                        if(page==1||refresh)confirmLiveFolder()
                                    }
                                }
                                directory.update(id,path,page,result,refresh)
                            }
                            directory.errors.remove(id)
                            directory.refreshErrors.remove(id)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            // Failed refresh is separate from failed paging.
                            // Previously retained pages remain navigable.
                            if(refresh&&directory.hasPage(id,page))directory.refreshErrors[id]=page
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

    if(filterDialog)NexusFolderMetadataFilterDialog(metadataFilter,{filterDialog=false}){value->
        filterName=value.name;filterMinimum=value.minimum?.toString().orEmpty();filterMaximum=value.maximum?.toString().orEmpty()
    }
    folderStates.SaveableStateProvider(directoryKey) {
    val viewFilter="All"
    val indexedOrder=selectedIds.size==1&&selectedIds.all{it in directory.indexed}
    val orderReady=indexedOrder||selectedIds.isNotEmpty()&&selectedIds.all{directory.next[it]==0}&&
        directory.errors.isEmpty()&&directory.refreshErrors.isEmpty()
    val anchorContext=org.json.JSONArray(if(defaultView)listOf(query,"All")else listOf(query,viewOrder,filterName,filterMinimum,filterMaximum)).toString()
    fun ordered(items:List<CloudMedia>)=if(indexedOrder)items else NexusFolderViewPolicy.ordered(items,viewOrder,orderReady,
        {it.name},{it.modified},{it.size},{it.version},{it.folder})
    // Reorder only after metadata, visibility or user order changes. Scrolling
    // and completed thumbnail decodes must not re-sort the whole window.
    val folders by remember(directory,query,metadataFilter,viewOrder,indexedOrder,orderReady){
        derivedStateOf{ordered(directory.folders.filter{
            matcher.rank(it.name)>=0&&metadataFilter.accepts(it.name,it.size,true)
        })}
    }
    val rows by remember(directory,query,metadataFilter,viewOrder,indexedOrder,orderReady){
        derivedStateOf{ordered(directory.files.filter{
            matcher.rank(it.name)>=0&&metadataFilter.accepts(it.name,it.size,false)
        })}
    }
    // Query changes affect visibility, never the physical folder's type.
    // Wait for a real page before adopting its presentation; an initially
    // mixed folder cannot turn into a homogeneous deck on a later subset.
    val observedLayout by remember(path,directory){derivedStateOf{
        NexusFolderPolicy.physicalLayout(path,directory.files.map{it.path to it.mime},directory.folders.size)
    }}
    val observedFiles=directory.files.size
    val physicalLayout=NexusFolderPolicy.stableLayout(retainedLayout,observedLayout,observedFiles>0)
    SideEffect{
        if(observedFiles>0||directory.next.isNotEmpty())retainedLayout=physicalLayout
    }
    val bookEligible=viewFilter=="Books"||viewFilter=="All"&&physicalLayout==NexusFolderPolicy.PhysicalLayout.BOOKS
    val videoShelf=viewFilter=="Videos"||viewFilter=="All"&&physicalLayout==NexusFolderPolicy.PhysicalLayout.VIDEOS
    val bookLayout=(coverView?:true)&&bookEligible
    val bookShelf=remember(bookLayout,path,folders,rows){
        if(bookLayout&&NexusFolderPolicy.bookLocation(path))folders+rows else rows
    }
    val compact=viewFilter in setOf("Audio","Documents","Other")||
        viewFilter=="All"&&physicalLayout==NexusFolderPolicy.PhysicalLayout.COMPACT
    val folderHasContent = directory.folders.isNotEmpty() || directory.files.isNotEmpty()
    val hasMore = directory.next.any { (id, page) -> page > 0 && id !in directory.errors }
    val failed = directory.errors.isNotEmpty() || directory.refreshErrors.isNotEmpty()
    val busy = directory.busy
    var lastAutoPageFrom by remember(directory, query,viewFilter) { mutableStateOf<Map<String, Int>>(emptyMap()) }
    fun requestMore(refresh: Boolean = false) {
        // Acquire the directory's busy state synchronously before another
        // viewport or sort callback can schedule the same offset.
        if(!directory.busy) paging=scope.launch(start=kotlinx.coroutines.CoroutineStart.UNDISPATCHED){
            if(refresh){
                sampleEpoch++
                lastAutoPageFrom=emptyMap()
                recentDirectories.entries.removeAll{it.value!==directory&&it.value.physicalKey==physicalKey}
            }
            loadPages(refresh=refresh)
        }
    }
    fun more() = requestMore()
    // Sorting is a real whole-directory metadata operation. Do not label
    // an arbitrary loaded prefix as a complete sorted folder.
    LaunchedEffect(viewOrder,viewFilter,query,rows.size,hasMore,busy,failed,directory.next.toMap()){
        if(!busy&&!failed&&hasMore&&
            (!indexedOrder&&viewOrder!="Folder order"||rows.isEmpty()&&(metadataFilter.active||query.isNotBlank())))more()
    }
    fun prefetch(current: Int, count: Int, margin: Int) {
        if (hasMore && !busy && current >= 0 && current >= count - margin && lastAutoPageFrom != directory.next.toMap()) {
            lastAutoPageFrom = directory.next.toMap()
            more()
        }
    }
    var previewPreparation by remember(path,selectedIds){mutableStateOf(false)}
    if(previewPreparation)NexusPreviewPreparationDialog(selectedIds,path){previewPreparation=false}
    var gallerySelection by rememberSaveable{mutableStateOf<String?>(null)}
    val selectionState=rememberFolderSelection(org.json.JSONArray(listOf("cloud",directoryKey,accountScope,query,viewFilter)).toString())
    var selectedKeys by selectionState
    var selectionQuery by rememberSaveable{mutableStateOf(query)}
    var selectionFilter by rememberSaveable{mutableStateOf(viewFilter)}
    // The directory's two mutable SnapshotStateLists keep their identity on
    // every page. Remembering them as keys froze the empty first composition.
    // Use the immutable visible slices, including their active filters.
    val loadedVersions=remember(folders,rows){
        NexusFolderSelectionPolicy.index(folders,rows){it.version}
    }
    val selectedLookup=remember(selectedKeys){selectedKeys.toHashSet()}
    val selectedItems=remember(selectedKeys,loadedVersions){selectedKeys.mapNotNull{loadedVersions[it]}}
    val selectedFiles=remember(selectedItems){selectedItems.filterNot{it.folder}}
    val allPagesLoaded=selectedIds.isNotEmpty()&&!busy&&!failed&&selectedIds.all{directory.next[it]==0}
    LaunchedEffect(query,viewFilter){
        if(selectionQuery!=query||selectionFilter!=viewFilter){
            selectedKeys=emptyList();gallerySelection=null;selectionQuery=query;selectionFilter=viewFilter
        }
    }
    // Refreshing or restoring must not silently turn an ordered episode
    // list into a subset. Page only on request, and only through this
    // directory's existing cursor. No arbitrary path scan or new account.
    val missing=selectedKeys.size-selectedItems.size
    val changed=missing>0&&allPagesLoaded&&!selectionState.restoring
    var finding by remember(directory,query,selectedKeys){mutableStateOf(false)}
    var findingJob by remember(directory,query,selectedKeys){mutableStateOf<Job?>(null)}
    DisposableEffect(directory,query,selectedKeys){onDispose{findingJob?.cancel()}}
    LaunchedEffect(finding,busy,failed,hasMore,missing,directory.next.toMap()){
        if(!finding||busy)return@LaunchedEffect
        if(missing==0||failed||!hasMore)finding=false
        else{
            requestMore()
            findingJob=paging
        }
    }
    fun stopFinding(){finding=false;findingJob?.cancel();findingJob=null}
    val requestChrome=LocalNexusRequestChrome.current
    fun toggle(item:CloudMedia){
        handoff.cancel()
        requestChrome()
        selectedKeys=if(item.version in selectedKeys)selectedKeys-item.version else selectedKeys+item.version
    }
    val visibleVersions=rememberUpdatedState(loadedVersions)
    var preparingQueue by remember(directoryKey,query){mutableStateOf<Any?>(null)}
    var failedQueue by remember(directoryKey,query,selectedKeys){mutableStateOf<Pair<CloudMedia,Long>?>(null)}
    DisposableEffect(directoryKey,query){onDispose{handoff.cancel()}}
    fun open(item: CloudMedia,position:Long=-1L) {
        handoff.cancel()
        failedQueue=null
        if(selectedKeys.isNotEmpty()){
            toggle(item)
        }else if(item.mime.startsWith("image/")){
            gallerySelection=galleryWitness(item.version)
        }else if(item.mime.startsWith("video/")||item.mime.startsWith("audio/")){
            // Freeze the ordered rows and the matching page cursor together,
            // then perform potentially thousands of URI conversions off UI.
            val displayed=rows
            handoff.prepare(scope){ticket->
                preparingQueue=ticket
                fun current()=handoff.accepts(ticket)&&visibleVersions.value[item.version]==item&&
                    selectedKeys.isEmpty()&&gallerySelection==null
                try{
                    val cursor=directory.playbackCursor(item,path,query,viewOrder,metadataFilter,folderId)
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
    fun details(item: CloudMedia) { handoff.cancel();NexusFileDetails.show(activity, item.uri, item.mime, item.name) }

    BackHandler(enabled=selectedKeys.isNotEmpty()){selectedKeys=emptyList()}

    // Keep the directory/grid composed beneath the viewer, including scroll
    // position, original account scopes and the live metadata page cursor.
    gallerySelection?.let{chosen->
        val sources=remember(rows){
            rows.asSequence().filter{it.mime.startsWith("image/")}.associateBy{galleryWitness(it.version)}
        }
        val images=remember(sources){
            sources.map{(key,entry)->NexusGalleryItem(key,entry.uri,entry.mime,entry.name,entry.version)}
        }
        NexusGalleryDialog(images,chosen,hasMore,busy,failed,
            onMore=::more,onRetry={requestMore(refresh=true)},onClose={gallerySelection=null},
            pageProgress=directory.next.toMap(),preview={entry->
                sources[entry.key]?.let{cloudPreview(it,previewDispatcher,book=false,allowOriginal=false)}
            })
    }

    // Avoid scanning an unrelated large directory just because this shelf is empty.
    LaunchedEffect(directory, busy, hasMore, rows.isEmpty(), folders.isEmpty(), directory.next.toMap()) {
        if (!busy && hasMore && rows.isEmpty() && folders.isEmpty()) prefetch(0, 0, 1)
    }

        val folderTools=accounts.isNotEmpty()&&LocalNexusChromeVisible.current
        Box(Modifier.fillMaxSize()){
        Column(Modifier.fillMaxSize().padding(top=if(folderTools)64.dp else 0.dp)){
            if(finding||changed)Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),
                verticalAlignment=Alignment.CenterVertically){
                Text(if(finding)"Finding selections · "+selectedItems.size+" of "+selectedKeys.size
                    else "$missing of "+selectedKeys.size+" changed or unavailable",
                    Modifier.weight(1f),fontSize=12.sp,color=NexusVisual.text)
                if(finding)TextButton(onClick=::stopFinding){Text("Stop")}
                else{
                    if(selectedItems.isNotEmpty())TextButton(onClick={
                        selectedKeys=NexusFolderSelectionPolicy.retain(selectedKeys,loadedVersions.keys,true)
                    }){Text("Keep "+selectedItems.size)}
                    TextButton(onClick={selectedKeys=emptyList()}){Text("Clear")}
                }
            }
            failedQueue?.let{(item,position)->
                val same=visibleVersions.value[item.version]==item
                Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),verticalAlignment=Alignment.CenterVertically){
                    Text(if(same)"Playlist unavailable. Check storage and TeraBox access." else
                        "The selected file changed. Refresh and choose it again.",
                        Modifier.weight(1f),fontSize=12.sp,color=NexusVisual.text)
                    if(same)TextButton(onClick={
                        if(visibleVersions.value[item.version]==item&&selectedKeys.isEmpty())open(item,position)
                    }){Text("Retry")}
                    else TextButton(enabled=!busy,onClick={failedQueue=null;requestMore(refresh=true)}){Text("Refresh")}
                    TextButton(onClick={failedQueue=null}){Text("Dismiss")}
                }
            }
            if(preparingQueue!=null)Row(Modifier.fillMaxWidth().padding(horizontal=8.dp),
                verticalAlignment=Alignment.CenterVertically){
                Text("Preparing playlist…",Modifier.weight(1f),fontSize=12.sp,color=NexusVisual.muted)
                TextButton(onClick={handoff.cancel()}){Text("Cancel")}
            }
            if(selected.isNotEmpty() && (path=="/" || failed)){
                val affected=selected.filter{it.scope in directory.errors || it.scope in directory.refreshErrors}
                FlowRow(Modifier.fillMaxWidth().padding(horizontal=8.dp),
                    horizontalArrangement=Arrangement.SpaceBetween){
                    Text(when{
                        failed&&folderHasContent->"Saved files · folder incomplete"
                        failed->"Folder read failed"
                        selected.size==1->selected.single().label
                        else->"All connected accounts"
                    },Modifier.align(Alignment.CenterVertically).widthIn(max=195.dp),maxLines=2,overflow=TextOverflow.Ellipsis,
                        style=MaterialTheme.typography.labelMedium,color=NexusVisual.muted)
                    if(failed&&folderHasContent)TextButton(enabled=!busy,onClick={requestMore(refresh=true)}){
                        Text(if(busy)"Retrying…" else "Retry")
                    }
                    BrowseReconnectAction(affected.ifEmpty{selected}){previous,verified->
                        if(previous==verified.scope&&selected.size==1)requestMore(refresh=true)
                        else onAccount(verified.scope)
                    }
                }
            }
            if (!compact&&folders.isNotEmpty() && rows.isNotEmpty() && !(bookLayout&&NexusFolderPolicy.bookLocation(path))) {
                val rail = rememberLazyListState()
                NexusRestoreListAnchor(rail,folders.map{it.version},anchorContext,allPagesLoaded,hasMore&&!busy,::more)
                val last by remember { derivedStateOf { rail.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 } }
                LaunchedEffect(last, folders.size, hasMore, busy) {
                    prefetch(last, folders.size, 3)
                }
                LazyRow(state = rail, contentPadding = PaddingValues(horizontal = 8.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    rowItems(folders, key = { it.version }) { item ->
                        // A mixed directory keeps its media viewport. Do not
                        // launch a nested cover scan for every folder in the rail.
                        FolderTile(item, labels[item.scope].takeIf { selected.size > 1 }, Modifier.width(154.dp),
                            folderPreview(item,clients,listingDispatcher,previewDispatcher,samples,onlyWarm=true),
                            selected=item.version in selectedLookup,onSelect={toggle(item)}) {
                            if(selectedKeys.isNotEmpty())toggle(item) else navigate(item.path,item.scope,item.objectId.toLongOrNull())
                        }
                    }
                }
            }
            if(compact&&(folders.isNotEmpty()||rows.isNotEmpty())){
                val list=rememberLazyListState()
                val files=folders+rows
                NexusRestoreListAnchor(list,files.map{it.version},anchorContext,allPagesLoaded,hasMore&&!busy,::more)
                val last by remember{derivedStateOf{list.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1}}
                LaunchedEffect(last,files.size,hasMore,busy){prefetch(last,files.size,8)}
                LazyColumn(state=list,modifier=Modifier.weight(1f).fillMaxWidth(),
                    contentPadding=PaddingValues(start=8.dp,end=8.dp,top=6.dp,bottom=8.dp)){
                    rowItems(files,key={it.version}){item->
                        NexusCompactFileRow(item.name,item.mime,item.size,item.modified,
                            folder=item.folder,account=labels[item.scope].takeIf{selected.size>1},
                            png=if(!item.folder&&NexusCardMarker.possible(item.mime,item.name))item.uri else null,
                            audioKey=if(!item.folder&&item.mime.startsWith("audio/"))
                                remember(item.version){NexusObservedAudio.cloud(item.uri)} else null,
                            selected=item.version in selectedLookup,
                            onOpen={if(selectedKeys.isNotEmpty())toggle(item) else if(item.folder)navigate(item.path,item.scope,item.objectId.toLongOrNull()) else open(item)},
                            onSelect={toggle(item)},
                            onDetails=if(item.folder)null else ({details(item)}))
                    }
                    if(busy)item{LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))}
                    if(hasMore&&!busy)item{TextButton(onClick=::more,modifier=Modifier.fillMaxWidth()){
                        Text("More files")
                    }}
                }
            }else if (bookLayout&&bookShelf.isNotEmpty()) {
                val pager = rememberPagerState(pageCount = { bookShelf.size })
                NexusRestorePagerAnchor(pager,bookShelf.map{it.version},anchorContext,allPagesLoaded,hasMore&&!busy,::more)
                LaunchedEffect(pager.settledPage, bookShelf.size, hasMore, busy) {
                    prefetch(pager.settledPage,bookShelf.size,3)
                }
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
                    val gutter=(maxWidth*.065f).coerceIn(12.dp,48.dp)
                    HorizontalPager(state=pager,contentPadding=PaddingValues(horizontal=gutter),pageSpacing=6.dp,
                        modifier=Modifier.fillMaxSize(),key={bookShelf[it].version}){index->
                        val item=bookShelf[index]
                        val preview=if(item.folder)folderPreview(item,clients,listingDispatcher,previewDispatcher,samples,allowNetwork=true)
                            else cloudPreview(item,previewDispatcher,book=true)
                        Box(Modifier.fillMaxSize().graphicsLayer{
                            val offset=((pager.currentPage-index)+pager.currentPageOffsetFraction).coerceIn(-1f,1f)
                            val distance=kotlin.math.abs(offset)
                            scaleX=1f-.10f*distance;scaleY=1f-.10f*distance
                            translationY=8.dp.toPx()*distance
                            rotationZ=offset*1.5f
                            alpha=1f-.18f*distance
                        }.combinedClickable(onLongClick={
                            toggle(item)
                        },onClick={
                            if(selectedKeys.isNotEmpty())toggle(item) else if(item.folder)navigate(item.path,item.scope,item.objectId.toLongOrNull()) else open(item)
                        }),contentAlignment=Alignment.Center){
                            CloudPoster(item,preview)
                            if(item.version in selectedLookup)Surface(Modifier.align(Alignment.TopStart).padding(10.dp),shape=RoundedCornerShape(20.dp),color=NexusVisual.panel){Text("Selected",Modifier.padding(8.dp),color=NexusVisual.silver)}
                        }
                    }
                }
            } else if (rows.isEmpty() && folders.isNotEmpty()) {
                val grid = rememberLazyGridState()
                NexusRestoreGridAnchor(grid,folders.map{it.version},anchorContext,allPagesLoaded,hasMore&&!busy,::more)
                val last by remember { derivedStateOf { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 } }
                LaunchedEffect(last, folders.size, hasMore, busy) {
                    prefetch(last, folders.size, 4)
                }
                LazyVerticalGrid(state = grid, columns = GridCells.Fixed(2), modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(folders, key = { it.version }) { item ->
                        FolderTile(item, labels[item.scope].takeIf { selected.size > 1 }, Modifier.fillMaxWidth(),
                            folderPreview(item,clients,listingDispatcher,previewDispatcher,samples),
                            selected=item.version in selectedLookup,onSelect={toggle(item)}) {
                            if(selectedKeys.isNotEmpty())toggle(item) else navigate(item.path,item.scope,item.objectId.toLongOrNull())
                        }
                    }
                }
            } else if (rows.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    when {
                        !browse.available -> Column(horizontalAlignment=Alignment.CenterHorizontally){
                            Text("This folder's account is unavailable",color=NexusVisual.muted)
                            TextButton(onClick=onManageSources){Text("Manage TeraBox accounts")}
                            TextButton(onClick={
                                if(accountScope.isEmpty())navigate("/","")else onAccount("")
                            }){Text("Return to connected accounts")}
                        }
                        accounts.isEmpty() -> TextButton(onClick = onManageSources) { Text("Connect TeraBox") }
                        selected.isEmpty() -> Column(horizontalAlignment=Alignment.CenterHorizontally){
                            Text("Selected cloud account is unavailable",color=NexusVisual.muted)
                            TextButton(onClick=onManageSources){Text("Manage TeraBox accounts")}
                        }
                        busy || !failed && directory.next.isEmpty() -> CircularProgressIndicator(color = NexusVisual.silver)
                        failed -> Column(horizontalAlignment=Alignment.CenterHorizontally){
                            Text("Folder unavailable. Check the TeraBox connection.",color=NexusVisual.muted)
                            TextButton(onClick={requestMore(refresh=true)}){Text("Retry")}
                        }
                        else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(if (query.isBlank()&&!metadataFilter.active) "No files in this folder" else "No matches in this folder",
                                color = NexusVisual.muted)
                            if(metadataFilter.active)TextButton(onClick={filterName="";filterMinimum="";filterMaximum=""}){Text("Clear filter")}
                            if (hasMore) TextButton(onClick = ::more) { Text("Find more files in this folder") }
                        }
                    }
                }
            } else if (bookEligible&&!bookLayout) {
                val grid=rememberLazyGridState()
                NexusRestoreGridAnchor(grid,rows.map{it.version},anchorContext,allPagesLoaded,hasMore&&!busy,::more)
                val last by remember{derivedStateOf{grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index?:-1}}
                LaunchedEffect(last,rows.size,hasMore,busy){prefetch(last,rows.size,6)}
                LazyVerticalGrid(columns=GridCells.Fixed(2),state=grid,modifier=Modifier.weight(1f),
                    contentPadding=PaddingValues(8.dp),horizontalArrangement=Arrangement.spacedBy(8.dp),
                    verticalArrangement=Arrangement.spacedBy(10.dp)){
                    items(rows,key={it.version}){item->
                        val state=cloudPreviewState(item,previewDispatcher,true)
                        val bitmap=state.image
                        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(8.dp))
                            .combinedClickable(onClick={open(item)},onLongClick={toggle(item)})){
                            Box(Modifier.fillMaxWidth().aspectRatio(.70f).background(NexusVisual.panel),contentAlignment=Alignment.Center){
                                if(bitmap!=null)Image(bitmap.asImageBitmap(),item.name,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                                else if(item.version !in selectedLookup)NexusPreviewRecovery(item.name,state)
                                else NexusMediaGlyph("book",NexusVisual.muted,Modifier.size(34.dp))
                                if(item.version in selectedLookup)Surface(Modifier.align(Alignment.TopStart).padding(6.dp),shape=RoundedCornerShape(20.dp),color=NexusVisual.panel){Text("Selected",Modifier.padding(6.dp),color=NexusVisual.silver,fontSize=11.sp)}
                            }
                            Text(item.name,Modifier.padding(5.dp),color=NexusVisual.text,maxLines=2,overflow=TextOverflow.Ellipsis)
                        }
                    }
                }
            } else if (videoShelf&&!videoFeed) {
                var last by remember{mutableIntStateOf(-1)}
                LaunchedEffect(last,rows.size,hasMore,busy){prefetch(last,rows.size,6)}
                NexusTwoColumnVideoGrid(rows,Modifier.weight(1f),keyOf={it.version},onVisible={last=it},
                    autoplayEnabled=previewEnabled&&selectedKeys.isEmpty(),
                    anchorScope=anchorContext,entriesComplete=allPagesLoaded,restoreCanPage=hasMore&&!busy,onMissingAnchor=::more,
                    footer={if(busy)LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
                        Spacer(Modifier.height(64.dp))}){item,active->
                    NexusCloudVideoTile(item.name,item.uri,item.version,item.size,item.modified,
                        item.parent,item.listingPage,item.objectId,item.version in selectedLookup,
                        {open(item)},{toggle(item)},autoplay=active,onOpenAt={position->open(item,position)})
                }
            } else if (!(videoShelf&&videoFeed)) {
                var last by remember{mutableIntStateOf(-1)}
                LaunchedEffect(last,rows.size,hasMore,busy){prefetch(last,rows.size,6)}
                NexusAdaptiveGallery(rows,density,{density=it},Modifier.weight(1f).fillMaxWidth(),
                    keyOf={it.version},initialRatio={item->
                        when{
                            item.mime.startsWith("video/")->16f/9f
                            NexusFolderPolicy.visible("Books",item.path,item.mime,false)->.70f
                            item.mime.startsWith("image/")->1f
                            else->3.8f
                        }
                    },onVisible={last=it},contentPadding=PaddingValues(bottom=4.dp),
                    anchorScope=anchorContext,entriesComplete=allPagesLoaded,
                    restoreCanPage=hasMore&&!busy,onMissingAnchor={requestMore()},
                    animationCandidate={NexusAnimatedTile.isGif(it.mime,it.name)},
                    allowAnimation=gallerySelection==null&&selectedKeys.isEmpty()){item,cellSize,onRatio->
                        val book=NexusFolderPolicy.visible("Books",item.path,item.mime,false)
                        val visual=book||item.mime.startsWith("image/")||item.mime.startsWith("video/")
                        val animate=LocalNexusAnimatedTile.current&&NexusAnimatedTile.isGif(item.mime,item.name)
                        val state=if(visual&&!animate)cloudPreviewState(item,previewDispatcher,book) else null
                        val bitmap=state?.image
                        bitmap?.let{image->SideEffect{onRatio(image.width.toFloat()/image.height.coerceAtLeast(1))}}
                        val chosen=item.version in selectedLookup
                        Box(cellSize
                            .background(NexusVisual.imageBackdrop)
                            .combinedClickable(onLongClick={toggle(item)},onClick={open(item)}),
                            contentAlignment=Alignment.Center){
                            if(animate){
                                NexusAnimatedTile.Render(item.uri,item.name,Modifier.fillMaxSize(),onRatio)
                            }else if(bitmap!=null){
                                Image(bitmap.asImageBitmap(),item.name,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                            }else if(state!=null&&!chosen){
                                NexusPreviewRecovery(item.name,state)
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
                            if(chosen)Surface(Modifier.align(Alignment.TopEnd).padding(5.dp),
                                shape=RoundedCornerShape(14.dp),color=NexusVisual.raisedPanel){
                                Text("✓",Modifier.padding(horizontal=7.dp,vertical=2.dp),color=NexusVisual.silver)
                            }
                        }
                }
            } else if (videoShelf) {
                val pager = rememberPagerState(pageCount = { rows.size })
                val restoring=NexusRestorePagerAnchor(pager,rows.map{it.version},anchorContext,allPagesLoaded,hasMore&&!busy,::more)
                LaunchedEffect(pager.settledPage, rows.size, hasMore, busy) {
                    prefetch(pager.settledPage, rows.size, 3)
                }
                VerticalPager(state = pager, modifier = Modifier.weight(1f).fillMaxWidth(), key = { rows[it].version }) { index ->
                    val item = rows[index]
                    val active = NexusInlinePreviewAllowed(previewEnabled) && !restoring && selectedKeys.isEmpty() &&
                        !pager.isScrollInProgress && index == pager.settledPage
                    NexusVideoPage(item.name,item.uri,cloudPreviewState(item,previewDispatcher,book=false),
                        active,item.version in selectedLookup,onLong={toggle(item)},
                        durationKey=remember(item.version){com.openlocal.office.core.FgVideoTiming.cloudKey(item.uri)}) { position ->
                        open(item,position)
                    }
                }
            }
        if(viewOrder!="Folder order"&&!orderReady&&browse.available&&selected.isNotEmpty()){
            Surface(Modifier.fillMaxWidth().padding(horizontal=8.dp),
                color=NexusVisual.panel,shape=RoundedCornerShape(12.dp)){
                Row(Modifier.padding(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically){
                    Text(if(failed)"Sort pending: folder read incomplete" else "Ordering folder · ${directory.cachedRows} entries read",
                        Modifier.weight(1f),fontSize=12.sp,color=NexusVisual.text)
                    TextButton(onClick={viewOrder="Folder order"}){Text("Cancel sort")}
                }
            }
        }
        }
        if(folderTools){
            NexusFloatingPill(Modifier.align(Alignment.TopEnd).padding(8.dp)){
                if(selectedKeys.isNotEmpty()){
                    NexusFloatingAction("Close","Clear selection"){selectedKeys=emptyList()}
                    Box{
                        var selectionMenu by remember{mutableStateOf(false)}
                        NexusFloatingAction("Review","Selection actions"){selectionMenu=true}
                        DropdownMenu(expanded=selectionMenu,onDismissRequest={selectionMenu=false}){
                            DropdownMenuItem(text={Text(selectedKeys.size.toString()+" selected · "+selectedItems.size+" loaded")},enabled=false,onClick={})
                            if(missing>0&&!finding&&(failed||hasMore||changed))DropdownMenuItem(
                                text={Text(when{failed->"Retry incomplete folder";changed->"Refresh selection";else->"Find selected items"})},
                                enabled=!busy,onClick={
                                    selectionMenu=false
                                    if(failed||changed)requestMore(refresh=true)else finding=true
                                })
                            if(missing==0)DropdownMenuItem(text={Text("Select all loaded items")},
                                enabled=loadedVersions.isNotEmpty(),onClick={
                                    selectionMenu=false
                                    selectedKeys=NexusFolderSelectionPolicy.appendLoaded(selectedKeys,loadedVersions.keys)
                                })
                            if(missing==0&&selectedItems.isNotEmpty()&&selectedItems.all{it.objectId.toLongOrNull()?.let{v->v>0}==true})
                                DropdownMenuItem(text={Text("Organize selected items")},onClick={
                                    selectionMenu=false
                                    // The refresh callback also runs on a cancelled,
                                    // failed or partial operation. The owner chooses
                                    // whether to retire missing versions afterward.
                                    NexusCloudTreeActions.show(activity,selectedItems.map{
                                        NexusCloudTreeOrganization.Pick(it.scope,it.path,it.objectId.toLong(),it.folder,it.size,it.modified)
                                    }){requestMore(refresh=true)}
                                })
                            else if(missing==0)DropdownMenuItem(text={Text("Refresh to check missing TeraBox file IDs")},
                                enabled=!busy,onClick={selectionMenu=false;requestMore(refresh=true)})
                            if(selectedKeys.size==1&&selectedFiles.size==1)DropdownMenuItem(text={Text("File actions")},onClick={selectionMenu=false;details(selectedFiles.single())})
                            if(selectedFiles.size==selectedKeys.size&&selectedFiles.size>1&&selectedFiles.all{it.mime.startsWith("video/")}){
                                val exact=selectedFiles.all{it.size>0L&&it.modified>0L&&(it.objectId.toLongOrNull()?:0L)>0L}
                                when{
                                    selectedFiles.size>100->DropdownMenuItem(text={Text("Choose 2–100 videos to assemble")},enabled=false,onClick={})
                                    !exact->DropdownMenuItem(text={Text("Refresh to check video versions")},enabled=!busy,onClick={
                                        selectionMenu=false;requestMore(refresh=true)
                                    })
                                    else->DropdownMenuItem(text={Text("Assemble")},enabled=!busy,onClick={
                                        selectionMenu=false
                                        val inputs=runCatching{selectedFiles.map{it.playbackItem()}}.getOrNull()
                                        if(inputs!=null)NexusVideoCloudEdit.openAssembly(activity,inputs)
                                        else android.app.AlertDialog.Builder(activity)
                                            .setMessage("A selected video could not be opened. Refresh this folder and check your selection.")
                                            .setPositiveButton("Refresh"){_,_->requestMore(refresh=true)}
                                            .setNegativeButton("Cancel",null).show()
                                    })
                                }
                            }
                        }
                    }
                }else{
                    Box{
                        var folderMenu by remember{mutableStateOf(false)}
                        NexusFloatingAction("Folder","Folder path and actions"){folderMenu=true}
                        DropdownMenu(expanded=folderMenu,onDismissRequest={folderMenu=false}){
                            if(path!="/")DropdownMenuItem(text={Text("Parent folder")},onClick={folderMenu=false;up()})
                            DropdownMenuItem(text={Text("Root")},onClick={
                                folderMenu=false;navigate("/",accountScope)
                            })
                            val parts=path.split('/').filter(String::isNotBlank)
                            parts.forEachIndexed{index,part->
                                DropdownMenuItem(text={Text(part)},onClick={
                                    folderMenu=false;navigate("/"+parts.take(index+1).joinToString("/"),activeAccount,backwards=true)
                                })
                            }
                            if(browse.available)DropdownMenuItem(text={Text("Upload from phone")},onClick={
                                folderMenu=false
                                if(path!="/"&&activeAccount.isNotBlank())uploadFromPhone(activeAccount,path,
                                    observedFolderId.takeIf{it>0L&&folderScope==activeAccount&&folder==path})
                                else NexusMixedStorageActions.chooseCloudFolder(activity){owner,target,id->uploadFromPhone(owner,target,id)}
                            })
                            DropdownMenuItem(text={Text("Upload history")},onClick={
                                folderMenu=false
                                activity.startActivity(com.asterion.videoflow.MainActivity.savingHistory(activity))
                            })
                            if(path!="/"&&browse.available&&activeAccount.isNotBlank())DropdownMenuItem(text={Text("Use as download destination")},onClick={
                                folderMenu=false;NexusPublicationFolders.choose(activity,activeAccount,path)
                            })
                            if(accounts.size>1||selected.isEmpty()){
                                DropdownMenuItem(text={Text("All connected accounts")},trailingIcon=if(accountScope.isEmpty()&&activeAccount.isEmpty()){{NexusActionMark("Review",NexusVisual.silver,18)}}else null,onClick={
                                    folderMenu=false;if(accountScope.isEmpty())navigate("/","")else onAccount("")
                                })
                                accounts.forEach{account->
                                    DropdownMenuItem(text={Text(account.label)},onClick={folderMenu=false;onAccount(account.scope)},
                                        trailingIcon=if((activeAccount.ifBlank{accountScope})==account.scope){{NexusActionMark("Review",NexusVisual.silver,18)}}else null)
                                }
                            }
                            DropdownMenuItem(text={Text("Manage TeraBox")},onClick={folderMenu=false;onManageSources()})
                            val creationScope=activeAccount.ifBlank{accountScope}.ifBlank{selected.singleOrNull()?.scope.orEmpty()}
                            if(browse.available&&creationScope.isNotBlank())DropdownMenuItem(text={Text("Create folder")},onClick={
                                folderMenu=false;NexusCloudTreeActions.createFolder(activity,creationScope,path){requestMore(refresh=true)}
                            })
                            DropdownMenuItem(text={Text("Organization history")},onClick={folderMenu=false;NexusCloudTreeActions.history(activity){requestMore(refresh=true)}})
                            DropdownMenuItem(text={Text("Cross-storage copy history")},onClick={folderMenu=false;NexusMixedStorageActions.history(activity){requestMore(refresh=true)}})
                            DropdownMenuItem(text={Text("Refresh folder")},enabled=selected.isNotEmpty(),onClick={folderMenu=false;requestMore(refresh=true)})
                            if(path!="/"&&browse.available&&activeAccount.isNotBlank()){
                                val shortcut=NexusFolderTarget(activeAccount,path)
                                if(NexusFolderVisits.valid(shortcut))HomeFolderPinAction(shortcut,NexusFolderVisits.pinned(context,shortcut)){
                                    folderMenu=false
                                }
                            }
                            DropdownMenuItem(text={Text("Prepare previews")},enabled=selected.isNotEmpty(),onClick={folderMenu=false;previewPreparation=true})
                        }
                    }
                    if(browse.available&&selected.isNotEmpty())Box{
                        var mediaMenu by remember{mutableStateOf(false)}
                        NexusFloatingAction("Filter","Folder presentation"){mediaMenu=true}
                        DropdownMenu(expanded=mediaMenu,onDismissRequest={mediaMenu=false}){
                            DropdownMenuItem(text={Text(if(metadataFilter.active)"Edit active filter" else "Filter folder")},
                                onClick={mediaMenu=false;filterDialog=true})
                            if(metadataFilter.active)DropdownMenuItem(text={Text("Clear filter")},onClick={
                                mediaMenu=false;filterName="";filterMinimum="";filterMaximum=""
                            })
                            HorizontalDivider()
                            Text("Sort folder",Modifier.padding(horizontal=12.dp,vertical=6.dp),color=NexusVisual.muted,fontSize=11.sp)
                            NexusFolderViewPolicy.orders.forEach{order->
                                DropdownMenuItem(text={Text(order)},trailingIcon=if(order==viewOrder){{NexusActionMark("Review",NexusVisual.silver,18)}}else null,
                                    onClick={viewOrder=order;mediaMenu=false})
                            }
                            HorizontalDivider()
                            if(query.trim().length>=2)DropdownMenuItem(text={Text("Search all folders")},onClick={mediaMenu=false;searchAllFolders=true})
                            if(bookEligible)DropdownMenuItem(text={Text(if(bookLayout)"Show book files" else "Book cover deck")},onClick={
                                mediaMenu=false;coverView=!bookLayout
                            })
                            if(videoShelf)DropdownMenuItem(text={Text(if(videoFeed)"Video files" else "Video playback feed")},onClick={
                                mediaMenu=false;videoFeed=!videoFeed
                            })
                        }
                    }
                }
                if(failed)NexusFloatingAction("Refresh","Retry folder"){requestMore(refresh=true)}
            }
        }


        if(busy&&folderHasContent)LinearProgressIndicator(Modifier.align(Alignment.BottomCenter).fillMaxWidth().height(2.dp),
            color=NexusVisual.silver,trackColor=NexusVisual.panel)


        }
    }
}

@Composable
private fun folderPreview(
    folder:CloudMedia,
    clients:ConcurrentHashMap<String,FgTeraboxClient>,
    listingDispatcher:kotlinx.coroutines.CoroutineDispatcher,
    previewDispatcher:kotlinx.coroutines.CoroutineDispatcher,
    samples:LruCache<String,CloudMedia>,
    allowNetwork:Boolean=false,
    onlyWarm:Boolean=false
):Bitmap?{
    val context=LocalContext.current.applicationContext
    val cacheable=folder.modified>0&&folder.objectId.isNotBlank()&&folder.objectId!="0"
    val warm=remember(folder.version,samples){
        if(!cacheable)null else samples.get(folder.version)?.takeIf{entry->
            entry.scope==folder.scope&&entry.path.startsWith(folder.path+"/")&&
                runCatching{FgTeraboxClient.forScope(context,folder.scope).requireScope(folder.scope)}.isSuccess
        }
    }
    if(onlyWarm)return warm?.let{entry->
        NexusMediaPreviews.cachedCloud(context,entry.scope,entry.path,entry.size,entry.modified,
            entry.objectId,NexusFolderPolicy.visible("Books",entry.path,entry.mime,false),entry.checksum)
    }
    val sample by key(folder.version,samples,allowNetwork){produceState<CloudMedia?>(warm,folder.version,samples,allowNetwork){
        if(warm!=null)return@produceState
        value=try{
            runInterruptible(listingDispatcher){
                val client=clients.computeIfAbsent(folder.scope){FgTeraboxClient.forScope(context,folder.scope)}
                val isBookFolder=NexusFolderPolicy.bookLocation(folder.path)
                val queue=java.util.ArrayDeque<Pair<String,Int>>()
                queue.add(folder.path to 0)
                val visited=hashSetOf<String>()
                // Follow only actual account-scoped child directories. A
                // nested title/chapter can have its cover below the first level.
                // Bound listing work; no archive or folder is copied.
                var reads=0
                while(queue.isNotEmpty()&&reads<8){
                    if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Cover loading cancelled")
                    val (parent,depth)=queue.removeFirst()
                    if(!visited.add(parent))continue
                    reads++
                    client.requireScope(folder.scope)
                    val cached=client.cachedDirectoryPage(parent,1,true)
                    // A retained directory can have usable cover metadata even
                    // when the separate compressed page cache was evicted.
                    val retained=if(cached!=null)null else try{
                        com.openlocal.office.core.FgTeraboxSearchIndex(context,client,folder.scope,null).use{index->
                            index.retainedDirectoryPage(parent,"",64,0)?.rows?.mapNotNull{row->
                                if(!NexusFolderPolicy.directChild(parent,row.path))null else
                                    CloudMedia(folder.scope,row.name,row.path,parent,row.size,row.modified,row.page,row.kind=="folder",row.objectId,row.checksum)
                            }
                        }
                    }catch(cancelled:java.io.InterruptedIOException){throw cancelled}
                    catch(_:Exception){null}
                    val children=(retained?:buildList<CloudMedia>{
                        val first=cached?:if(allowNetwork)client.refreshDirectoryPage(parent,1) else return@buildList
                        for(index in 0 until first.length()){
                            val entry=first.optJSONObject(index)?:continue
                            val child=entry.optString("path")
                            if(!NexusFolderPolicy.directChild(parent,child))continue
                            val name=entry.optString("server_filename",child.substringAfterLast('/'))
                            val type=FgCloudRevision.number(entry,"isdir",-1L)
                            if(type!=0L&&type!=1L)continue
                            val isFolder=type==1L
                            val size=FgCloudRevision.number(entry,"size",-1L)
                            if(!isFolder&&size<0)continue
                            add(CloudMedia(folder.scope,name,child,parent,size,
                                FgCloudRevision.fromProviderSeconds(FgCloudRevision.number(entry,"server_mtime",0L)),
                                1,isFolder,FgCloudRevision.number(entry,"fs_id",0L).toString(),FgCloudRevision.checksum(entry.opt("md5") as? String)))
                        }
                    }).sortedWith{left,right->
                        com.openlocal.office.core.BookArchive.compareNatural(left.name,right.name)
                    }
                    val representative=if(isBookFolder){
                        children.firstOrNull{!it.folder&&NexusFolderPolicy.visible("Books",it.path,it.mime,false)}
                            ?: children.firstOrNull{!it.folder&&it.mime.startsWith("image/")}
                    }else children.firstOrNull{child->
                        !child.folder&&(child.mime.startsWith("image/")||
                            NexusFolderPolicy.visible("Books",child.path,child.mime,false)||
                            child.mime.startsWith("video/"))
                    }
                    if(representative!=null){
                        client.requireScope(folder.scope)
                        if(cacheable&&representative.modified>0&&representative.size>=0&&
                            representative.objectId.isNotBlank()&&representative.objectId!="0")
                            samples.put(folder.version,representative)
                        return@runInterruptible representative
                    }
                    if(isBookFolder&&depth<3)children.filter{it.folder}.take(8).forEach{
                        queue.addLast(it.path to depth+1)
                    }
                }
                null
            }
        }catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){null}
    }}
    val entry=sample ?: return null
    return cloudPreview(entry,previewDispatcher,NexusFolderPolicy.visible("Books",entry.path,entry.mime,false))
}

@Composable
@OptIn(ExperimentalFoundationApi::class)
private fun FolderTile(item: CloudMedia, account: String?, modifier: Modifier, preview:Bitmap?,
                       selected:Boolean=false,onSelect:(()->Unit)?=null,onOpen: () -> Unit) {
    Surface(modifier=modifier.combinedClickable(onClick=onOpen,onLongClick=onSelect),color=if(selected)NexusVisual.raisedPanel else NexusVisual.panel,
        shape=RoundedCornerShape(12.dp),border=BorderStroke(.6.dp,NexusVisual.border)){
        // A cover is an enhancement to the same folder slot, never a
        // reason to grow one tile into a separate oversized card.
        Row(Modifier.fillMaxWidth().heightIn(min=68.dp).padding(10.dp),verticalAlignment=Alignment.CenterVertically,
            horizontalArrangement=Arrangement.spacedBy(8.dp)){
            Box(Modifier.size(40.dp).clip(RoundedCornerShape(6.dp)).background(NexusVisual.imageBackdrop),
                contentAlignment=Alignment.Center){
                if(preview!=null)Image(preview.asImageBitmap(),item.name,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                else NexusMediaGlyph("folder",NexusVisual.silver,Modifier.size(25.dp))
            }
            Column(Modifier.weight(1f)){
                Text(item.name,color=NexusVisual.text,style=MaterialTheme.typography.titleSmall,
                    maxLines=2,overflow=TextOverflow.Ellipsis)
                if(account!=null)Text(account,color=NexusVisual.muted,style=MaterialTheme.typography.labelSmall,
                    maxLines=1,overflow=TextOverflow.Ellipsis)
            }
        }
    }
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
    allowOriginal:Boolean=true
): HomePreview {
    val context = LocalContext.current
    val restored=NexusPreviewRestoration.version(item.uri)
    val warm=remember(item.version,book,restored){
        NexusMediaPreviews.cachedCloud(context,item.scope,item.path,item.size,item.modified,item.objectId,book,item.checksum)
    }
    val state=homePreview("cloud:$book:$allowOriginal:${item.version}:$restored",warm){publish,onFailure->
        if(book){
            if(warm==null)publish(runInterruptible(dispatcher){
                NexusBookCovers.load(context,item.uri,item.name,item.size,item.modified,item.objectId)
            })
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
        else Surface(shape=RoundedCornerShape(8.dp),color=NexusVisual.panel,
            modifier=Modifier.fillMaxWidth().padding(10.dp)){
            Text(item.name,color=NexusVisual.text,maxLines=3,overflow=TextOverflow.Ellipsis,
                modifier=Modifier.padding(12.dp))
        }
    }
}
