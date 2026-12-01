package com.asterion.nexus

import android.content.Context
import android.os.Handler
import android.os.Looper
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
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

private data class FolderMatch(
    val account: FgTeraboxClient.Account,
    val path: String,
    val name: String,
    val mime: String,
    val size: Long,
    val directory: Boolean
) {
    val key get() = account.scope + ":" + path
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
        emptyPages = 0
        refreshPending = false
        unavailable = false
        request(0)
    }

    private fun request(offset: Int) {
        loading = true
        if (offset == 0) lastRefreshMs = android.os.SystemClock.elapsedRealtime()
        index.search(term, "all", offset, ++generation)
    }

    fun more() {
        if (hasMore && !loading) request(next)
    }

    override fun onSearch(response: String) {
        val result = runCatching { JSONObject(response) }.getOrNull() ?: return
        main.post {
            if (closed || result.optInt("token") != generation || result.optString("scope") != account.scope) return@post
            loading = false
            building = result.optBoolean("building")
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
                        add(FolderMatch(account, path, name, mime, size, folder))
                }
            }
            if (unavailable) {
                // A failed refresh must not erase the last usable catalogue results.
                refreshPending = false
                return@post
            }
            val page = result.optInt("offset")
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
            val problem = status.optString("error").isNotBlank()
            val state = status.optBoolean("building")
            val count = status.optLong("indexed", observedCount)
            val changed = building != state || observedCount != count
            building = state
            observedCount = count
            unavailable = problem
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
    val results = searches.flatMap { it.rows }
    val building = searches.any { it.building }
    val searching = searches.any { it.loading }
    val failed = searches.size != accounts.size || searches.any { it.unavailable }
    Column(Modifier.fillMaxSize().padding(horizontal = 12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            TextButton(onClick = onBackToFolder) { Text("Current folder") }
            Spacer(Modifier.weight(1f))
            if (failed) TextButton(onClick = { searches.forEach { it.search(query.trim()) } }) { Text("Retry") }
        }
        if (building || searching) {
            LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp))
            Text(if (building) "Searching indexed folders as the catalog builds" else "Searching TeraBox folders",
                color = NexusVisual.muted, style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
        }
        if (failed) Text("Some accounts are unavailable", color = NexusVisual.muted,
            style = MaterialTheme.typography.bodySmall, modifier = Modifier.padding(8.dp))
        if (results.isEmpty() && !searching && !building && !failed) {
            Text("No matching files", color = NexusVisual.muted, modifier = Modifier.padding(12.dp))
        }
        LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(3.dp)) {
            items(results, key = { it.key }) { match ->
                Surface(
                    modifier = Modifier.fillMaxWidth().heightIn(min = 58.dp).clickable {
                        if (match.directory) onFolder(match.path, match.account.scope)
                        else onOpen(FgTeraboxDocumentsProvider.uriForAccount(match.account.scope, match.path, match.size),
                            match.mime, match.name, -1)
                    },
                    color = NexusVisual.panel
                ) {
                    Column(Modifier.padding(10.dp)) {
                        Text(match.name, color = NexusVisual.text, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(match.account.label + "  ·  " + match.path.substringBeforeLast('/').ifEmpty { "/" },
                            color = NexusVisual.muted, style = MaterialTheme.typography.bodySmall,
                            maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
            if (searches.any { it.hasMore && !it.loading }) item {
                TextButton(onClick = { searches.forEach(ScopedFolderSearch::more) }) { Text("Load more results") }
            }
        }
    }
}
