package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.ExperimentalFoundationApi
import androidx.compose.foundation.Image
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
    val mime get() = FgTeraboxClient.mime(name)
    val uri get() = FgTeraboxDocumentsProvider.uriForAccount(scope, path, size)
    fun playbackItem() = NexusFileOpen.PlaybackItem(uri, mime, name,
        objectId.takeIf { it.isNotBlank() }?.let { "$scope:$it:$size:$modified" } ?: uri.toString())
}

private class CloudDirectory {
    val pages = mutableStateMapOf<Pair<String, Int>, List<CloudMedia>>()
    val next = mutableStateMapOf<String, Int>()
    val errors = mutableStateMapOf<String, Int>()
    var busy by mutableStateOf(false)

    fun update(account: String, path: String, page: Int, raw: JSONArray) {
        pages[account to page] = buildList {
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
        next[account] = if (raw.length() >= FgTeraboxClient.pageSize()) page + 1 else 0
    }

    fun rows(accounts: List<FgTeraboxClient.Account>): List<CloudMedia> =
        accounts.flatMap { account ->
            pages.entries.filter { it.key.first == account.scope }
                .sortedBy { it.key.second }.flatMap { it.value }
        }.distinctBy { it.key }
}

@OptIn(ExperimentalFoundationApi::class, kotlinx.coroutines.ExperimentalCoroutinesApi::class)
@Composable
internal fun NexusCloudMediaPane(
    category: String,
    query: String,
    previewEnabled: Boolean,
    accountScope: String,
    onOpen: (Uri, String, String, Int) -> Unit,
    onManageSources: () -> Unit
) {
    val context = LocalContext.current
    val activity = context as Activity
    val accounts = remember(context, previewEnabled) { FgTeraboxClient.accounts(context) }
    val preferences = remember(context) { context.getSharedPreferences("nexus_folder_views", Context.MODE_PRIVATE) }
    val folderKey = "folder:$category:$accountScope"
    val ownerKey = "scope:$category:$accountScope"
    var folder by rememberSaveable(category, accountScope) {
        mutableStateOf(preferences.getString(folderKey, "/") ?: "/")
    }
    var folderScope by rememberSaveable(category, accountScope) {
        mutableStateOf(preferences.getString(ownerKey, "") ?: "")
    }
    var density by rememberSaveable { mutableIntStateOf(3) }
    val accountIds = accounts.map { it.scope }
    val activeAccount = folderScope.takeIf { it in accountIds }.orEmpty()
    val path = folder.takeIf { activeAccount.isNotEmpty() } ?: "/"
    val selected = accounts.filter {
        (accountScope.isEmpty() || it.scope == accountScope) &&
            (activeAccount.isEmpty() || it.scope == activeAccount)
    }
    val selectedIds = selected.map { it.scope }
    val labels = selected.associate { it.scope to it.label }
    val directory = remember(path, selectedIds) { CloudDirectory() }
    val clients = remember(context, accountIds) { ConcurrentHashMap<String, FgTeraboxClient>() }
    val previewDispatcher = remember { Dispatchers.IO.limitedParallelism(4) }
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
                    if (page !in 1..100_000) continue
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
                            if (refresh && page == 1) directory.pages.keys.toList()
                                .filter { it.first == id && it.second > 1 }.forEach { directory.pages.remove(it) }
                            directory.update(id, path, page, result)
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

    val allRows by remember(directory) { derivedStateOf { directory.rows(selected) } }
    val folders = remember(allRows, query, category) {
        allRows.filter { it.folder && (query.isBlank() || it.name.contains(query, true)) }
            .sortedByDescending { NexusFolderPolicy.preferredFolder(category, it.path) }
    }
    val rows = remember(allRows, query, category) {
        allRows.filter {
            !it.folder && NexusFolderPolicy.visible(category, it.path, it.mime, false) &&
                (query.isBlank() || it.name.contains(query, true))
        }
    }
    val hasMore = directory.next.any { (id, page) -> page > 0 && id !in directory.errors }
    val failed = directory.errors.isNotEmpty()
    val busy = directory.busy
    fun requestMore(refresh: Boolean = false) {
        if (paging?.isActive != true) paging = scope.launch { loadPages(refresh = refresh) }
    }
    fun more() = requestMore()
    fun open(item: CloudMedia) { onOpen(item.uri, item.mime, item.name, -1) }
    fun details(item: CloudMedia) { NexusFileDetails.show(activity, item.uri, item.mime, item.name) }

    // Avoid scanning an unrelated large directory just because this shelf is empty.
    LaunchedEffect(directory, busy, hasMore, rows.isEmpty(), folders.isEmpty()) {
        if (!busy && hasMore && !failed && rows.isEmpty() && folders.isEmpty() &&
            directory.next.values.maxOrNull() == 2) more()
    }

    key(directory) {
        Column(Modifier.fillMaxSize()) {
            if (accounts.isNotEmpty()) {
                Row(Modifier.fillMaxWidth().padding(start = if (path == "/") 16.dp else 4.dp, end = 6.dp),
                    verticalAlignment = Alignment.CenterVertically) {
                    if (path != "/") IconButton(onClick = ::up) {
                        NexusActionMark("Back", NexusVisual.silver, 20, "Parent folder")
                    }
                    Text(if (path == "/") "Folders" else path.substringAfterLast('/'),
                        Modifier.weight(1f), color = NexusVisual.text, style = MaterialTheme.typography.titleSmall,
                        maxLines = 1, overflow = TextOverflow.Ellipsis)
                    if (category == "Gallery") {
                        TextButton(onClick = { density = if (density >= 5) 2 else density + 1 }) { Text("$density columns") }
                    }
                    if (failed) TextButton(onClick = { requestMore(refresh = true) }) { Text("Retry") }
                }
                if (busy && allRows.isNotEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp),
                    color = NexusVisual.silver, trackColor = NexusVisual.panel)
                if (failed && allRows.isNotEmpty()) {
                    Text("Some folders could not be refreshed", color = NexusVisual.muted,
                        style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(horizontal = 16.dp))
                }
            }
            if (folders.isNotEmpty() && rows.isNotEmpty()) {
                val rail = rememberLazyListState()
                val last by remember { derivedStateOf { rail.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 } }
                LaunchedEffect(last, folders.size, hasMore, busy) {
                    if (hasMore && !busy && last > 0 && last >= folders.lastIndex - 2) more()
                }
                LazyRow(state = rail, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 4.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    rowItems(folders, key = { it.key }) { item ->
                        FolderTile(item, labels[item.scope].takeIf { selected.size > 1 }, Modifier.width(154.dp)) {
                            navigate(item.path, item.scope)
                        }
                    }
                }
            }
            if (rows.isEmpty() && folders.isNotEmpty()) {
                val grid = rememberLazyGridState()
                val last by remember { derivedStateOf { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 } }
                LaunchedEffect(last, folders.size, hasMore, busy) {
                    if (hasMore && !busy && last >= folders.lastIndex - 3) more()
                }
                LazyVerticalGrid(state = grid, columns = GridCells.Adaptive(148.dp), modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp),
                    verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    items(folders, key = { it.key }) { item ->
                        FolderTile(item, labels[item.scope].takeIf { selected.size > 1 }, Modifier.fillMaxWidth()) {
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
            } else if (category == "Gallery") {
                val grid = rememberLazyStaggeredGridState()
                val last by remember { derivedStateOf { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 } }
                LaunchedEffect(last, rows.size, hasMore, busy) {
                    if (hasMore && !busy && last >= rows.lastIndex - 5) more()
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
                    }, contentPadding = PaddingValues(2.dp),
                    horizontalArrangement = Arrangement.spacedBy(2.dp), verticalItemSpacing = 2.dp) {
                    staggeredItems(rows, key = { it.key }) { item ->
                        val bitmap = cloudPreview(item, clients, previewDispatcher, book = false)
                        val ratio = bitmap?.let { it.width.toFloat() / it.height }?.coerceIn(0.35f, 3f) ?: 0.8f
                        Box(Modifier.fillMaxWidth().aspectRatio(ratio).background(NexusVisual.imageBackdrop)
                            .combinedClickable(onLongClick = { details(item) }, onClick = { open(item) }),
                            contentAlignment = Alignment.Center) {
                            if (bitmap != null) Image(bitmap.asImageBitmap(), item.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                            else Text(item.name, color = NexusVisual.muted, style = MaterialTheme.typography.labelSmall,
                                maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(6.dp))
                        }
                    }
                }
            } else if (category == "Books") {
                val pager = rememberPagerState(pageCount = { rows.size })
                LaunchedEffect(pager.settledPage, rows.size, hasMore, busy) {
                    if (hasMore && !busy && pager.settledPage >= rows.lastIndex - 2) more()
                }
                HorizontalPager(state = pager, contentPadding = PaddingValues(horizontal = 18.dp), pageSpacing = 10.dp,
                    modifier = Modifier.weight(1f).fillMaxWidth(), key = { rows[it].key }) { index ->
                    val item = rows[index]
                    Column(Modifier.fillMaxSize().combinedClickable(onLongClick = { details(item) }, onClick = { open(item) }),
                        horizontalAlignment = Alignment.CenterHorizontally) {
                        Box(Modifier.weight(1f).fillMaxWidth(), contentAlignment = Alignment.Center) {
                            CloudPoster(item, cloudPreview(item, clients, previewDispatcher, book = true))
                        }
                        Text(item.name, color = NexusVisual.text, maxLines = 2, overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.padding(10.dp))
                    }
                }
            } else if (category == "Videos") {
                val pager = rememberPagerState(pageCount = { rows.size })
                LaunchedEffect(pager.settledPage, rows.size, hasMore, busy) {
                    if (hasMore && !busy && pager.settledPage >= rows.lastIndex - 2) more()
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
            } else {
                val grid = rememberLazyGridState()
                val last by remember { derivedStateOf { grid.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: -1 } }
                LaunchedEffect(last, rows.size, hasMore, busy) {
                    if (hasMore && !busy && last >= rows.lastIndex - 5) more()
                }
                LazyVerticalGrid(state = grid, columns = GridCells.Adaptive(140.dp), modifier = Modifier.weight(1f),
                    contentPadding = PaddingValues(8.dp), horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(rows, key = { it.key }) { item ->
                        Column(Modifier.fillMaxWidth().combinedClickable(onLongClick = { details(item) }, onClick = { open(item) })) {
                            Box(Modifier.fillMaxWidth().height(116.dp), contentAlignment = Alignment.Center) {
                                CloudPoster(item, cloudPreview(item, clients, previewDispatcher, book = false))
                            }
                            Text(item.name, maxLines = 2, overflow = TextOverflow.Ellipsis, color = NexusVisual.text)
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun FolderTile(item: CloudMedia, account: String?, modifier: Modifier, onOpen: () -> Unit) {
    Surface(modifier = modifier.heightIn(min = 74.dp).clickable(onClick = onOpen),
        color = NexusVisual.panel, shape = RoundedCornerShape(10.dp)) {
        Column(Modifier.padding(horizontal = 14.dp, vertical = 10.dp), verticalArrangement = Arrangement.Center) {
            Text(item.name, color = NexusVisual.text, style = MaterialTheme.typography.titleSmall,
                maxLines = 2, overflow = TextOverflow.Ellipsis)
            if (account != null) Text(account, color = NexusVisual.muted, style = MaterialTheme.typography.bodySmall)
        }
    }
}

@Composable
private fun cloudPreview(
    item: CloudMedia,
    clients: ConcurrentHashMap<String, FgTeraboxClient>,
    dispatcher: kotlinx.coroutines.CoroutineDispatcher,
    book: Boolean
): Bitmap? {
    val context = LocalContext.current
    val bitmap by produceState<Bitmap?>(null, item.key, item.modified, item.size) {
        value = null
        value = try {
            runInterruptible(dispatcher) {
                val client = clients.computeIfAbsent(item.scope) { FgTeraboxClient.forScope(context, item.scope) }
                client.requireScope(item.scope)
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
                image
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            null
        }
    }
    return bitmap
}

@Composable
private fun CloudPoster(item: CloudMedia, bitmap: Bitmap?) {
    Box(Modifier.fillMaxSize().background(NexusVisual.imageBackdrop), contentAlignment = Alignment.Center) {
        if (bitmap != null) Image(bitmap.asImageBitmap(), item.name, Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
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
            Column(Modifier.align(Alignment.BottomCenter).fillMaxWidth().background(NexusVisual.panel).padding(12.dp)) {
                Text(item.name, color = NexusVisual.text, maxLines = 2, overflow = TextOverflow.Ellipsis)
                if (unavailable) Text("Open to play", color = NexusVisual.muted, style = MaterialTheme.typography.bodySmall)
            }
        }
    }
}
