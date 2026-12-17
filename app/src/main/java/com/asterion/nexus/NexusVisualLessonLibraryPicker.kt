package com.asterion.nexus

import android.net.Uri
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
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay

private const val VISUAL_LIBRARY_PAGE = 50
private const val VISUAL_LIBRARY_MAX_START = 1_000_000

/** Browsing only reads bounded owner-visible local metadata. No bitmap is
 * decoded and no reservation, retained read or lesson is created here. */
@Composable
internal fun NexusVisualLessonLibraryPicker(close: () -> Unit, selected: (Uri, String) -> Unit) {
    val context = LocalContext.current.applicationContext
    var query by remember { mutableStateOf("") }
    var start by remember { mutableIntStateOf(0) }
    var shown by remember { mutableStateOf<List<NexusRegistry.Item>>(emptyList()) }
    var more by remember { mutableStateOf(false) }
    var loading by remember { mutableStateOf(true) }
    var failed by remember { mutableStateOf(false) }
    var retry by remember { mutableIntStateOf(0) }

    fun reload(offset: Int) {
        shown = emptyList()
        more = false
        loading = true
        failed = false
        start = offset
        retry++
    }

    LaunchedEffect(query, start, retry) {
        val phrase = query
        val offset = start
        try {
            if (phrase.isNotBlank()) delay(160)
            val page = NexusRetainedRead.await(8_000L) {
                val registry = NexusRegistry(context)
                val candidates = registry.searchDevicePage(phrase, offset, VISUAL_LIBRARY_PAGE, "Images")
                (candidates.size == VISUAL_LIBRARY_PAGE) to candidates.filter {
                    NexusVisualLessonLibrary.candidate(it) && registry.localPresent(it)
                }
            }
            if (page == null) failed = true else {
                more = page.first && offset < VISUAL_LIBRARY_MAX_START
                shown = page.second
            }
        } catch (e: CancellationException) { throw e }
        catch (_: Exception) { failed = true }
        loading = false
    }

    Dialog(onDismissRequest = close, properties = DialogProperties(usePlatformDefaultWidth = false,
        securePolicy = SecureFlagPolicy.SecureOn)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().padding(20.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Choose a Library picture", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = close) { Text("Close") }
                }
                Text("Choose a PNG or JPEG saved on this phone. Selecting a picture doesn’t start learning.",
                    style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                OutlinedTextField(query, { next ->
                    if (next != query) {
                        query = next.take(256).replace("\u0000", "")
                        reload(0)
                    }
                }, modifier = Modifier.fillMaxWidth(), label = { Text("Search pictures") }, singleLine = true)
                if (loading) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (failed) {
                    Text("Couldn’t open saved pictures.")
                    TextButton(onClick = { reload(start) }) { Text("Try again") }
                } else if (!loading && shown.isEmpty()) {
                    Text(if (more || start > 0) "No available PNG or JPEG on this page."
                         else "No available PNG or JPEG found.")
                }
                LazyColumn(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(shown, key = { it.locationId }) { item ->
                        TextButton(onClick = {
                            selected(NexusLibraryProvider.uriForLocalReceipt(context, item), item.displayName)
                        }, enabled = !loading, modifier = Modifier.fillMaxWidth()) {
                            Text(item.displayName, Modifier.fillMaxWidth(), maxLines = 2,
                                overflow = TextOverflow.Ellipsis)
                        }
                    }
                }
                if (!loading && !failed && (start > 0 || more)) Row {
                    if (start > 0) TextButton(onClick = { reload(start - VISUAL_LIBRARY_PAGE) }) { Text("Previous") }
                    if (more) TextButton(onClick = { reload(start + VISUAL_LIBRARY_PAGE) }) { Text("More pictures") }
                }
            }
        }
    }
}
