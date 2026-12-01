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
import androidx.compose.ui.viewinterop.AndroidView
import com.openlocal.office.core.FgMediaPreview
import com.openlocal.office.core.FgRounderOriginalPreviews
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import com.openlocal.office.core.KoikatsuCards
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
    val objectId: String
) {
    val key get() = "$scope:$path"
    val version get() = "$key:$objectId:$size:$modified"
    val mime get() = FgTeraboxClient.mime(name)
    val uri get() = FgTeraboxDocumentsProvider.uriForAccount(scope, path, size)
    fun playbackItem() = NexusFileOpen.PlaybackItem(uri, mime, name,
        objectId.takeIf { it.isNotBlank() }?.let { "$scope:$it:$size:$modified" } ?: uri.toString())
}

private class CloudDirectory(private val category: String) {
    private val pages = linkedMapOf<Pair<String, Int>, List<CloudMedia>>()
    private val present = hashSetOf<String>()
    private val cards = hashSetOf<String>()
    val folders = mutableStateListOf<CloudMedia>()
    val files = mutableStateListOf<CloudMedia>()
    val next = mutableStateMapOf<String, Int>()
    val errors = mutableStateMapOf<String, Int>()
    var busy by mutableStateOf(false)

    fun update(account: String, path: String, page: Int, raw: JSONArray, refresh: Boolean = false) {
        val records = buildList {
            for (index in 0 until raw.length()) {
                val entry = raw.optJSONObject(index) ?: continue
                val child = entry.optString("path")
                if (!NexusFolderPolicy.directChild(path, child)) continue
                val directory = entry.optInt("isdir") == 1
                val size = entry.optLong("size", -1L)
                if (!directory && size < 0L) continue
                add(CloudMedia(account, entry.optString("server_filename", child.substringAfterLast('/')),
                    child, path, size, entry.optLong("server_mtime"), page, directory, entry.optString("fs_id")))
            }
        }
        if (refresh && page == 1) pages.keys.removeAll { it.first == account && it.second > 1 }
        val replaced = pages.put(account to page, records)
        if (replaced == null && !refresh) append(records)
        else if (replaced != records || refresh) {
            present.clear()
            folders.clear()
            files.clear()
            pages.values.forEach(::append)
        }
        next[account] = if (raw.length() >= FgTeraboxClient.pageSize()) page + 1 else 0
    }

    private fun append(records: List<CloudMedia>) {
        val fresh = records.filter { present.add(it.key) }
        folders.addAll(fresh.filter { it.folder })
        files.addAll(fresh.filter { !it.folder && it.version !in cards &&
            NexusFolderPolicy.visible(category, it.path, it.mime, false) })
    }

    fun excludeCard(item: CloudMedia) {
        cards.add(item.version)
        files.remove(item)
    }
}

@OptIn(ExperimentalFoundationApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@Composable
internal fun NexusCloudMediaPane(
    category: String,
    query: String,
    previewEnabled: Boolean,
    accountScope: String,
    onOpen: (Uri, String, String, Int) -> Unit,
    onCategory: (String) -> Unit,
    onClearQuery: () -> Unit,
    onManageSources: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as Activity
    val accounts = remember(context, previewEnabled) { FgTeraboxClient.accounts(context) }
    val preferences = remember(context) { context.getSharedPreferences("nexus_folder_views", Context.MODE_PRIVATE) }
    val folderKey = "folder:$accountScope"
    val ownerKey = "scope:$accountScope"
    var folder by rememberSaveable(accountScope) {
        mutableStateOf(preferences.getString(folderKey, preferences.getString("folder:Gallery:$accountScope", "/")) ?: "/")
    }
    var folderScope by rememberSaveable(accountScope) {
        mutableStateOf(preferences.getString(ownerKey, preferences.getString("scope:Gallery:$accountScope", "")) ?: "")
    }
    var density by rememberSaveable { mutableIntStateOf(3) }
    var coverView by rememberSaveable { mutableStateOf(true) }
    var videoFeed by rememberSaveable { mutableStateOf(true) }
    var searchAllFolders by rememberSaveable(category, accountScope) { mutableStateOf(true) }
    // New Library queries search the account catalog by default. The current-folder
    // view remains an explicit alternative for narrowing a search.
    LaunchedEffect(query) { if (query.isBlank()) searchAllFolders = true }
    val accountIds = accounts.map { it.scope }
    val activeAccount = folderScope.takeIf { it in accountIds && (accountScope.isEmpty() || it == accountScope) }.orEmpty()
    val path = folder.takeIf { activeAccount.isNotEmpty() } ?: "/"
    val selected = accounts.filter {
        (accountScope.isEmpty() || it.scope == accountScope) &&
            (activeAccount.isEmpty() || it.scope == activeAccount)
    }
    val selectedIds = selected.map { it.scope }
    val labels = selected.associate { it.scope to it.label }
    val directory = remember(path, selectedIds, category) { CloudDirectory(category) }
    val clients = remember(context, accountIds) { ConcurrentHashMap<String, FgTeraboxClient>() }
    val previewDispatcher = remember { Dispatchers.IO.limitedParallelism(2) }
    val listingDispatcher = remember { Dispatchers.IO.limitedParallelism(3) }
    val scope = rememberCoroutineScope()
    var paging by remember(directory) { mutableStateOf<Job?>(null) }
    DisposableEffect(directory) { onDispose { paging?.cancel() } }

    fun navigate(target: String, owner: String) {
        folder = target
        folderScope = owner
        preferences.edit().putString(folderKey, target).putString(ownerKey, owner).apply()
    }

    fun up() {
        val parent = path.substringBeforeLast('/').ifBlank { "/" }
        navigate(parent, if (parent == "/") "" else activeAccount)
    }

    BackHandler(enabled = path != "/" && query.isBlank(), onBack = ::up)
    if (searchAllFolders && query.trim().length >= 2) {
        BackHandler { searchAllFolders = false }
        NexusFolderSearch(accounts.filter { accountScope.isEmpty() || it.scope == accountScope }, category, query,
            onBackToFolder = { searchAllFolders = false },
            onFolder = { target, owner ->
                navigate(target, owner)
                searchAllFolders = false
                onClearQuery()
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
                        initial -> 1
                        refresh -> directory.errors[id] ?: 1
                        id in directory.errors -> 0
                        else -> directory.next[id] ?: 0
                    }
                    if (page <= 0) continue
                    launch {
                        try {
                            val client = runInterruptible(listingDispatcher) {
                                clients.computeIfAbsent(id) { FgTeraboxClient.forScope(context, id) }
                            }
                            if (initial) {
                                val cached = runInterruptible(listingDispatcher) { client.cachedDirectoryPage(path, page, true) }
                                if (cached != null) directory.update(id, path, page, cached)
                            }
                            val result = runInterruptible(listingDispatcher) {
                                if (refresh) client.refreshDirectoryPage(path, page) else client.listPageCached(path, page)
                            }
                            directory.update(id, path, page, result, refresh)
                            directory.errors.remove(id)
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (_: Exception) {
                            directory.errors[id] = page
                        }
                    }
                }
            }
        } finally {
            directory.busy = false
        }
    }

    LaunchedEffect(directory) { loadPages(initial = true) }

    val folders by remember(directory, query) { derivedStateOf {
        directory.folders.filter { query.isBlank() || it.name.contains(query, true) }
    } }
    val rows by remember(directory, query) { derivedStateOf {
        val available = directory.files.toList()
        if (query.isBlank()) available else available.filter { it.name.contains(query, true) }
    } }
    val folderHasContent = directory.folders.isNotEmpty() || directory.files.isNotEmpty()
    val hasMore = directory.next.any { (id, page) -> page > 0 && id !in directory.errors }
    val failed = directory.errors.isNotEmpty()
    val busy = directory.busy
    var lastAutoPageFrom by remember(directory, query) { mutableStateOf<Map<String, Int>>(emptyMap()) }
    fun requestMore(refresh: Boolean = false) {
        if (paging?.isActive != true) paging = scope.launch { loadPages(refresh = refresh) }
    }
    fun more() = requestMore()
    fun prefetch(current: Int, count: Int, margin: Int) {
        if (hasMore && !busy && current >= 0 && current >= count - margin && lastAutoPageFrom != directory.next.toMap()) {
            lastAutoPageFrom = directory.next.toMap()
            more()
        }
    }
    var gallerySelection by rememberSaveable(path,selectedIds,query){mutableStateOf<String?>(null)}
    var selectedKeys by remember(path,selectedIds){mutableStateOf(emptyList<String>())}
    val selectedFiles=selectedKeys.mapNotNull{key->rows.firstOrNull{it.key==key}}
    fun toggle(item:CloudMedia){
        selectedKeys=if(item.key in selectedKeys)selectedKeys-item.key else selectedKeys+item.key
    }
    fun open(item: CloudMedia) {
        if(selectedKeys.isNotEmpty()){
            toggle(item)
        }else if(item.mime.startsWith("image/")){
            gallerySelection=item.key
        }else if(item.mime.startsWith("video/")||item.mime.startsWith("audio/")){
            val queue=rows.filter{it.scope==item.scope&&it.mime.substringBefore('/')==item.mime.substringBefore('/')}
            NexusFileOpen.openPlaybackQueue(activity,queue.map{it.playbackItem()},queue.indexOf(item),0L)
        }else onOpen(item.uri,item.mime,item.name,-1)
    }
    fun details(item: CloudMedia) { NexusFileDetails.show(activity, item.uri, item.mime, item.name) }

    BackHandler(enabled=selectedKeys.isNotEmpty()){selectedKeys=emptyList()}

    // Keep the directory/grid composed beneath the viewer, including scroll
    // position, original account scopes and the live metadata page cursor.
    gallerySelection?.let{chosen->
        val images=rows.filter{it.mime.startsWith("image/")}.map{NexusGalleryItem(it.key,it.uri,it.mime,it.name)}
        if(images.any{it.key==chosen}){
            NexusGalleryDialog(images,chosen,hasMore,busy,failed,
                onMore={prefetch(rows.lastIndex,rows.size,1)},
                onRetry={requestMore(refresh=true)},onClose={gallerySelection=null},
                preview={entry->rows.firstOrNull{it.key==entry.key}?.let{original->
                    cloudPreview(original,clients,previewDispatcher,book=false)
                }})
        }else if(!busy&&directory.next.isNotEmpty()){
            LaunchedEffect(chosen){gallerySelection=null}
        }
    }

    // Avoid scanning an unrelated large directory just because this shelf is empty.
    LaunchedEffect(directory, busy, hasMore, rows.isEmpty(), folders.isEmpty(), directory.next.toMap()) {
        if (!busy && hasMore && !failed && rows.isEmpty() && folders.isEmpty()) prefetch(0, 0, 1)
    }

    key(path, selectedIds.joinToString(","), category) {
        Column(Modifier.fillMaxSize()) {
            if (accounts.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().padding(start = if (path == "/") 16.dp else 4.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (path != "/") IconButton(onClick = ::up) {
                        NexusActionMark("Back", NexusVisual.silver, 20, "Parent folder")
                    }
                    var breadcrumbs by remember { mutableStateOf(false) }
                    Box(Modifier.weight(1f)){
                        TextButton(onClick={breadcrumbs=true},contentPadding=PaddingValues(horizontal=8.dp)){
                            Text(if(path=="/")"Folders" else path.substringAfterLast('/'),
                                color=NexusVisual.text,style=MaterialTheme.typography.titleSmall,
                                maxLines=1,overflow=TextOverflow.Ellipsis)
                        }
                        DropdownMenu(expanded=breadcrumbs,onDismissRequest={breadcrumbs=false}){
                            DropdownMenuItem(text={Text("Folders")},onClick={breadcrumbs=false;navigate("/","")})
                            val parts=path.split('/').filter(String::isNotBlank)
                            parts.forEachIndexed{index,part->
                                DropdownMenuItem(text={Text(part)},onClick={
                                    breadcrumbs=false;navigate("/"+parts.take(index+1).joinToString("/"),activeAccount)
                                })
                            }
                        }
                    }
                    if(query.trim().length>=2){
                        TextButton(onClick={searchAllFolders=true}){Text("Search all folders")}
                    }else{
                        var mediaMenu by remember { mutableStateOf(false) }
                        Box{
                            TextButton(onClick={mediaMenu=true}){Text(if(category=="All")"Filter" else category)}
                            DropdownMenu(expanded=mediaMenu,onDismissRequest={mediaMenu=false}){
                                listOf("All","Images","Books","Videos","Audio","Assets").forEach{filter->
                                    DropdownMenuItem(text={Text(if(filter=="All")"All files" else filter)},onClick={
                                        mediaMenu=false;selectedKeys=emptyList();onCategory(filter)
                                    })
                                }
                                HorizontalDivider()
                                DropdownMenuItem(text={Text(if(coverView)"Book files" else "Book cover deck")},onClick={
                                    mediaMenu=false;selectedKeys=emptyList();coverView=!coverView;onCategory("Books")
                                })
                                DropdownMenuItem(text={Text(if(videoFeed)"Video files" else "Video playback feed")},onClick={
                                    mediaMenu=false;selectedKeys=emptyList();videoFeed=!videoFeed;onCategory("Videos")
                                })
                            }
                        }
                    }
                    if(path!="/"&&activeAccount.isNotBlank()){
                        var folderMenu by remember{mutableStateOf(false)}
                        Box{
                            IconButton(onClick={folderMenu=true}){NexusActionMark("More",NexusVisual.silver,20,"Folder actions")}
                            DropdownMenu(expanded=folderMenu,onDismissRequest={folderMenu=false}){
                                DropdownMenuItem(text={Text("Use as download destination")},onClick={
                                    folderMenu=false;NexusPublicationFolders.choose(activity,activeAccount,path)
                                })
                            }
                        }
                    }
                    if (failed) TextButton(onClick = { requestMore(refresh = true) }) { Text("Retry") }
                }
                if(selectedFiles.isNotEmpty()){
                    Row(Modifier.fillMaxWidth().padding(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically){
                        Text("${selectedFiles.size} selected",Modifier.weight(1f),color=NexusVisual.text)
                        if(selectedFiles.size==1)TextButton(onClick={details(selectedFiles.single())}){Text("Actions")}
                        else if(selectedFiles.all{it.mime.startsWith("video/")})
                            TextButton(onClick={NexusVideoCloudEdit.openAssembly(activity,selectedFiles.map{it.playbackItem()})}){
                                Text("Assemble")
                            }
                        TextButton(onClick={selectedKeys=emptyList()}){Text("Clear")}
                    }
                }
                if (busy && folderHasContent) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp),
                    color = NexusVisual.silver, trackColor = NexusVisual.panel)
                if (failed && folderHasContent) {
                    Text("Some folders could not be refreshed", color = NexusVisual.muted,
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp))
                }
            }
            if (folders.isNotEmpty() && rows.isNotEmpty()) {
                val rail = rememberLazyListState()
                val last by remember { derivedStateOf { rail.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 } }
                LaunchedEffect(last, folders.size, hasMore, busy) {
                    prefetch(last, folders.size, 3)
                }
                LazyRow(state = rail, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    rowItems(folders, key = { it.key }) { item ->
                        FolderTile(item, labels[item.scope].takeIf { selected.size > 1 }, Modifier.width(154.dp),
                            folderPreview(item,clients,listingDispatcher,previewDispatcher)) {
                            navigate(item.path, item.scope)
                        }
                    }
                }
            }
            if (rows.isEmpty() && folders.isNotEmpty()) {
                val grid = rememberLazyGridState()
                val last by remember { derivedStateOf { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 } }
                LaunchedEffect(last, folders.size, hasMore, busy) {
                    prefetch(last, folders.size, 4)
                }
                LazyVerticalGrid(state = grid, columns = GridCells.Adaptive(148.dp), modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(folders, key = { it.key }) { item ->
                        FolderTile(item, labels[item.scope].takeIf { selected.size > 1 }, Modifier.fillMaxWidth(),
                            folderPreview(item,clients,listingDispatcher,previewDispatcher)) {
                            navigate(item.path, item.scope)
                        }
                    }
                }
            } else if (rows.isEmpty()) {
                Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                    when {
                        accounts.isEmpty() -> TextButton(onClick = onManageSources) { Text("Connect TeraBox") }
                        busy || !failed && directory.next.isEmpty() -> CircularProgressIndicator(color = NexusVisual.silver)
                        failed -> Text("Folder unavailable. Check the account connection.", color = NexusVisual.muted)
                        else -> Column(horizontalAlignment = Alignment.CenterHorizontally) {
                            Text(if (query.isBlank()) "No files for this view in the folder" else "No matches in this folder",
                                color = NexusVisual.muted)
                            if (hasMore) TextButton(onClick = ::more) { Text("Find more files in this folder") }
                        }
                    }
                }
            } else if (!(category=="Books"&&coverView)&&!(category=="Videos"&&videoFeed)) {
                val grid = rememberLazyStaggeredGridState()
                val last by remember { derivedStateOf { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 } }
                LaunchedEffect(last, rows.size, hasMore, busy) {
                    prefetch(last, rows.size, 6)
                }
                LazyVerticalStaggeredGrid(state = grid, columns = StaggeredGridCells.Fixed(density),
                    modifier = Modifier.weight(1f).pointerInput(Unit) {
                        awaitEachGesture {
                            var zoom = 1f
                            do {
                                val event = awaitPointerEvent()
                                if (event.changes.count { it.pressed } >= 2) {
                                    zoom *= event.calculateZoom()
                                    if (zoom >= 1.24f || zoom <= 0.81f) {
                                        density = (density + if (zoom >= 1.24f) -1 else 1).coerceIn(2, 5)
                                        zoom = 1f
                                    }
                                    event.changes.forEach { it.consume() }
                                }
                            } while (event.changes.any { it.pressed })
                        }
                    }, contentPadding = PaddingValues(0.dp),
                    horizontalArrangement = Arrangement.spacedBy(1.dp), verticalItemSpacing = 1.dp) {
                    staggeredItems(rows, key = { it.key }) { item ->
                        val book=NexusFolderPolicy.visible("Books",item.path,item.mime,false)
                        val visual=book||item.mime.startsWith("image/")||item.mime.startsWith("video/")
                        val bitmap=if(visual)cloudPreview(item,clients,previewDispatcher,book,
                            onCard={if(category=="Images")directory.excludeCard(item)}) else null
                        val ratio=bitmap?.let{it.width.toFloat()/it.height}
                            ?.takeIf{it.isFinite()&&it>0f}
                            ?: if(item.mime.startsWith("video/"))16f/9f else if(book)0.69f else 0.88f
                        val chosen=item.key in selectedKeys
                        // A missing preview is a compact file entry, never
                        // a full-height empty card. Restore the actual aspect
                        // only when the media preview is available.
                        val tileSize=if(bitmap!=null)Modifier.aspectRatio(ratio.coerceIn(0.35f,3.8f))
                            else Modifier.heightIn(min=58.dp,max=96.dp)
                        Box(Modifier.fillMaxWidth().then(tileSize)
                            .background(NexusVisual.imageBackdrop)
                            .combinedClickable(onLongClick={toggle(item)},onClick={open(item)}),
                            contentAlignment=Alignment.Center){
                            if(bitmap!=null){
                                Image(bitmap.asImageBitmap(),item.name,Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
                            }else{
                                Column(Modifier.padding(9.dp),horizontalAlignment=Alignment.CenterHorizontally){
                                    if(visual)NexusMediaGlyph("image",NexusVisual.muted,Modifier.size(16.dp))
                                    Text(item.name,color=NexusVisual.text,style=MaterialTheme.typography.labelSmall,
                                        maxLines=2,overflow=TextOverflow.Ellipsis)
                                    if(!visual)Text(item.name.substringAfterLast('.', "File").uppercase(),
                                        color=NexusVisual.muted,style=MaterialTheme.typography.labelSmall)
                                }
                            }
                            if(chosen)Surface(Modifier.align(Alignment.TopEnd).padding(5.dp),
                                shape=RoundedCornerShape(14.dp),color=NexusVisual.raisedPanel){
                                Text("✓",Modifier.padding(horizontal=7.dp,vertical=2.dp),color=NexusVisual.silver)
                            }
                        }
                    }
                }
            } else if (category == "Books") {
                val pager = rememberPagerState(pageCount = { rows.size })
                LaunchedEffect(pager.settledPage, rows.size, hasMore, busy) {
                    prefetch(pager.settledPage, rows.size, 3)
                }
                BoxWithConstraints(Modifier.weight(1f).fillMaxWidth(),contentAlignment=Alignment.Center){
                    val gutter=(maxWidth*0.055f).coerceIn(12.dp,48.dp)
                    val coverHeight=(maxHeight-42.dp).coerceAtLeast(80.dp)
                    HorizontalPager(state=pager,contentPadding=PaddingValues(horizontal=gutter),pageSpacing=8.dp,
                        modifier=Modifier.heightIn(max=maxHeight).fillMaxWidth(),key={rows[it].key}){index->
                        val item=rows[index]
                        Column(Modifier.fillMaxWidth().graphicsLayer{
                            val offset=((pager.currentPage-index)+pager.currentPageOffsetFraction).coerceIn(-1f,1f)
                            val distance=kotlin.math.abs(offset)
                            scaleX=1f-0.10f*distance;scaleY=1f-0.10f*distance
                            translationY=8.dp.toPx()*distance
                            rotationZ=offset*1.5f
                            alpha=1f-0.18f*distance
                        }.combinedClickable(onLongClick={details(item)},onClick={open(item)}),
                            horizontalAlignment=Alignment.CenterHorizontally){
                            Box(Modifier.height(coverHeight).fillMaxWidth().clip(RoundedCornerShape(14.dp))
                                .background(NexusVisual.imageBackdrop),contentAlignment=Alignment.Center){
                                CloudPoster(item,cloudPreview(item,clients,previewDispatcher,book=true))
                            }
                            Text(item.name,color=NexusVisual.text,maxLines=2,overflow=TextOverflow.Ellipsis,
                                style=MaterialTheme.typography.titleSmall,modifier=Modifier.padding(vertical=8.dp))
                        }
                    }
                }
            } else if (category == "Videos") {
                val pager = rememberPagerState(pageCount = { rows.size })
                LaunchedEffect(pager.settledPage, rows.size, hasMore, busy) {
                    prefetch(pager.settledPage, rows.size, 3)
                }
                VerticalPager(state = pager, modifier = Modifier.weight(1f).fillMaxWidth(), key = { rows[it].key }) { index ->
                    val item = rows[index]
                    val accessibility = context.getSystemService(android.view.accessibility.AccessibilityManager::class.java)
                    val active = previewEnabled && !pager.isScrollInProgress && index == pager.settledPage &&
                        android.animation.ValueAnimator.areAnimatorsEnabled() && accessibility?.isTouchExplorationEnabled != true
                    CloudVideo(item, cloudPreview(item, clients, previewDispatcher, book = false), active, onDetails = { details(item) }) { position ->
                        val start = (index - 24).coerceAtLeast(0)
                        val end = (index + 25).coerceAtMost(rows.size)
                        val queue = rows.subList(start, end).filter { it.scope == item.scope }
                        NexusFileOpen.openPlaybackQueue(activity, queue.map { it.playbackItem() }, queue.indexOf(item), position)
                    }
                }
            }
        }
    }
}

@Composable
private fun folderPreview(
    folder:CloudMedia,
    clients:ConcurrentHashMap<String,FgTeraboxClient>,
    listingDispatcher:kotlinx.coroutines.CoroutineDispatcher,
    previewDispatcher:kotlinx.coroutines.CoroutineDispatcher
):Bitmap?{
    val context=LocalContext.current.applicationContext
    val sample by produceState<CloudMedia?>(null,folder.version){
        value=try{
            runInterruptible(listingDispatcher){
                val client=clients.computeIfAbsent(folder.scope){FgTeraboxClient.forScope(context,folder.scope)}
                val first=client.cachedDirectoryPage(folder.path,1,true) ?: client.listPageCached(folder.path,1)
                (0 until first.length()).firstNotNullOfOrNull{index->
                    val entry=first.optJSONObject(index) ?: return@firstNotNullOfOrNull null
                    val path=entry.optString("path")
                    val name=entry.optString("server_filename",path.substringAfterLast('/'))
                    val mime=FgTeraboxClient.mime(name)
                    if(entry.optInt("isdir")!=0||!NexusFolderPolicy.directChild(folder.path,path)||
                        !(mime.startsWith("image/")||mime.startsWith("video/")||
                            NexusFolderPolicy.visible("Books",path,mime,false)))return@firstNotNullOfOrNull null
                    CloudMedia(folder.scope,name,path,folder.path,entry.optLong("size",-1L),
                        entry.optLong("server_mtime"),1,false,entry.optString("fs_id"))
                }
            }
        }catch(cancelled:CancellationException){throw cancelled}
        catch(_:Exception){null}
    }
    val entry=sample ?: return null
    return cloudPreview(entry,clients,previewDispatcher,NexusFolderPolicy.visible("Books",entry.path,entry.mime,false))
}

@Composable
private fun FolderTile(item: CloudMedia, account: String?, modifier: Modifier, preview:Bitmap?, onOpen: () -> Unit) {
    Surface(modifier = modifier.heightIn(min = 108.dp).clickable(onClick = onOpen),
        color = NexusVisual.panel, shape = RoundedCornerShape(16.dp),
        border = BorderStroke(.6.dp,NexusVisual.border)) {
        Column(Modifier.fillMaxWidth().background(Brush.verticalGradient(listOf(NexusVisual.raisedPanel,NexusVisual.panel)))
            .padding(horizontal = 14.dp, vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            if(preview!=null)Image(preview.asImageBitmap(),null,
                Modifier.size(55.dp).clip(RoundedCornerShape(8.dp)),contentScale=ContentScale.Crop)
            else NexusMediaGlyph("folder",NexusVisual.silver,Modifier.size(29.dp))
            Column {
                Text(item.name, color = NexusVisual.text, style = MaterialTheme.typography.titleSmall,
                    maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (account != null) Text(account, color = NexusVisual.muted, style = MaterialTheme.typography.labelSmall,
                    maxLines=1,overflow=TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun NexusMediaGlyph(kind:String,tint:Color,modifier:Modifier=Modifier){
    Canvas(modifier){
        val u=size.minDimension/24f
        val stroke=androidx.compose.ui.graphics.drawscope.Stroke(1.6f*u,cap=androidx.compose.ui.graphics.StrokeCap.Round,join=androidx.compose.ui.graphics.StrokeJoin.Round)
        val p=androidx.compose.ui.graphics.Path()
        if(kind=="folder"){
            p.moveTo(2.5f*u,6f*u);p.lineTo(9f*u,6f*u);p.lineTo(11.5f*u,9f*u);p.lineTo(21.5f*u,9f*u)
            p.lineTo(21.5f*u,20f*u);p.lineTo(2.5f*u,20f*u);p.close()
            drawPath(p,tint,style=stroke)
        }else{
            drawRoundRect(tint,topLeft=androidx.compose.ui.geometry.Offset(2f*u,3f*u),size=androidx.compose.ui.geometry.Size(20f*u,18f*u),cornerRadius=androidx.compose.ui.geometry.CornerRadius(2f*u),style=stroke)
            p.moveTo(3f*u,18f*u);p.lineTo(9f*u,12f*u);p.lineTo(13f*u,16f*u);p.lineTo(17f*u,11f*u);p.lineTo(21f*u,16f*u)
            drawPath(p,tint,style=stroke)
            drawCircle(tint,1.8f*u,androidx.compose.ui.geometry.Offset(8f*u,8f*u))
        }
    }
}

@Composable
private fun cloudPreview(
    item: CloudMedia,
    clients: ConcurrentHashMap<String, FgTeraboxClient>,
    dispatcher: kotlinx.coroutines.CoroutineDispatcher,
    book: Boolean,
    onCard: (() -> Unit)? = null
): Bitmap? {
    val context = LocalContext.current
    val classifyPng = onCard != null && item.mime == "image/png"
    val bitmap by produceState<Bitmap?>(null, item.key, item.modified, item.size) {
        value = null
        value = try {
            val (preview, card) = runInterruptible(dispatcher) {
                val client = clients.computeIfAbsent(item.scope) { FgTeraboxClient.forScope(context, item.scope) }
                client.requireScope(item.scope)
                if (classifyPng) {
                    val known = cloudCardTypes.get(item.version) ?: runCatching {
                        KoikatsuCards.isCharacterCard(item.size) { offset, count -> client.readRange(item.path, offset, count) }
                    }.getOrNull()?.also { cloudCardTypes.put(item.version, it) }
                    client.requireScope(item.scope)
                    if (known == true) return@runInterruptible null to true
                }
                val image = if (book) {
                    ReaderCovers.open(context, item.uri, item.name, item.size, item.modified).use { BitmapFactory.decodeStream(it) }
                } else if (item.mime.startsWith("image/") || item.mime.startsWith("video/")) {
                    val thumbnail = runCatching {
                        client.openThumbnail(item.path, item.parent, item.listingPage).use { BitmapFactory.decodeStream(it) }
                    }.getOrNull()
                    thumbnail ?: if (item.mime.startsWith("image/") && !item.mime.equals("image/gif", true)) {
                        FgRounderOriginalPreviews(context, client).openStill(item.path, item.size, item.modified)
                            .use { BitmapFactory.decodeStream(it) }
                    } else null
                } else null
                client.requireScope(item.scope)
                image to false
            }
            if (card) onCard?.invoke()
            preview
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        } catch (_: OutOfMemoryError) {
            // Keep the compact file entry; a preview allocation must not
            // terminate the entire Library.
            null
        }
    }
    return bitmap
}

private val cloudCardTypes = LruCache<String, Boolean>(8192)

@Composable
private fun CloudPoster(item: CloudMedia, bitmap: Bitmap?) {
    Box(Modifier.fillMaxSize().background(NexusVisual.imageBackdrop), contentAlignment = Alignment.Center) {
        if (bitmap != null) Image(bitmap.asImageBitmap(), item.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
        else Column(horizontalAlignment=Alignment.CenterHorizontally,modifier=Modifier.padding(16.dp)){
            Text(item.name,color=NexusVisual.text,maxLines=2,overflow=TextOverflow.Ellipsis)
            Text("Cover unavailable",color=NexusVisual.muted,fontSize=12.sp)
        }
    }
}

@OptIn(ExperimentalFoundationApi::class)
@Composable
private fun CloudVideo(item: CloudMedia, poster: Bitmap?, active: Boolean, onDetails: () -> Unit, onOpen: (Long) -> Unit) {
    key(item.key, item.modified, item.size, active) {
        var preview by remember { mutableStateOf<FgMediaPreview?>(null) }
        var ready by remember { mutableStateOf(false) }
        var unavailable by remember { mutableStateOf(false) }
        var ratio by remember { mutableFloatStateOf(16f / 9f) }
        LaunchedEffect(active, ready) {
            if (active && !ready) {
                delay(12_000L)
                unavailable = true
            }
        }
        BoxWithConstraints(Modifier.fillMaxSize().background(NexusVisual.imageBackdrop)
            .combinedClickable(onLongClick = onDetails, onClick = {
                val position = preview?.positionMs() ?: 0L
                preview?.pause()
                onOpen(position)
            }), contentAlignment = Alignment.Center) {
            CloudPoster(item, poster)
            if (active && !unavailable) {
                AndroidView(factory = { context ->
                    val player = FgMediaPreview(context, item.uri, { ready = true }, { unavailable = true }, { ratio = it })
                    preview = player
                    player.view
                }, modifier = Modifier.size(minOf(maxWidth, maxHeight * ratio), minOf(maxHeight, maxWidth / ratio)),
                    onReset = null, onRelease = { preview?.close(); preview = null }, update = {})
            }
            Row(Modifier.align(Alignment.BottomCenter).fillMaxWidth()
                .background(Brush.verticalGradient(listOf(Color.Transparent,Color.Black.copy(alpha=.94f))))
                .padding(start=18.dp,end=18.dp,top=48.dp,bottom=18.dp), verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text(item.name,color=Color.White,fontWeight=FontWeight.Medium,fontSize=16.sp,maxLines=2,overflow=TextOverflow.Ellipsis)
                    Text(if(ready&&!unavailable)"Muted preview" else "Open to play",color=NexusVisual.silver,style=MaterialTheme.typography.bodySmall)
                }
                Surface(color=Color.Black.copy(alpha=.55f),shape=RoundedCornerShape(50),border=BorderStroke(.7.dp,NexusVisual.silver.copy(alpha=.6f))){
                    Box(Modifier.size(44.dp),contentAlignment=Alignment.Center){Text("▶",color=Color.White,fontSize=19.sp)}
                }
            }
        }
    }
}
