package com.asterion.nexus

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** Shared by legacy bookmark recovery and work-specific volume matching.
 * Choosing a row is a preview; the owner reviews the exact edition next. */
@Composable
internal fun NexusBookPicker(format: String, initial: String, onClose: () -> Unit, requiredSha: String? = null, choose: (NexusBookChoice) -> Unit) {
    val app = LocalContext.current.applicationContext
    var text by remember { mutableStateOf(initial.take(180)) }
    var query by remember { mutableStateOf(text) }
    var boundary by remember { mutableLongStateOf(0L) }
    var newer by remember { mutableStateOf(false) }
    var attempt by remember { mutableIntStateOf(0) }
    var shown by remember { mutableStateOf<NexusBookChoice.Page?>(null) }
    var failure by remember { mutableStateOf(false) }
    fun go(id: Long = 0L, previous: Boolean = false) {
        shown = null; failure = false
        query = text; boundary = id; newer = previous
        attempt++
    }
    LaunchedEffect(attempt) {
        val request = Triple(query, boundary, newer)
        try {
            shown = withContext(Dispatchers.IO) {
                NexusBookChoice.page(app, format, request.first, request.second, request.third, requiredSha)
            }
        } catch (cancel: CancellationException) {
            throw cancel
        } catch (_: Exception) { failure = true }
    }
    val page = shown
    AlertDialog(onDismissRequest = onClose, title = { Text("Find a " + if (format == "ZIP") "comic archive" else "book · EPUB") },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                requiredSha?.let { Text("Only copies of the linked edition · " + it.take(12)) }
                OutlinedTextField(text, { text = it.take(180) }, label = { Text("Title or part of the filename") }, singleLine = true)
                Row {
                    TextButton(onClick = { go() }) { Text("Search") }
                    TextButton(onClick = { text = ""; go() }) { Text("Show all") }
                }
                when {
                    failure -> Text("Library unavailable. Search again.")
                    page == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    text != query -> Text("Search to apply the edited title.")
                    else -> {
                        Text(if (page.connected) "Registered copies. A cloud match needs a current verification."
                            else "Device copies only. Connect TeraBox to include verified cloud books.",
                            style = MaterialTheme.typography.bodySmall)
                        if (page.rows.isEmpty()) Text("No books here. Clear the title or refresh the list.")
                        key(boundary, query) {
                            LazyColumn(Modifier.weight(1f, fill = false)) {
                                items(page.rows, key = { it.item.locationId }) { row ->
                                    val book = row.choice
                                    TextButton(modifier = Modifier.fillMaxWidth(), enabled = book != null,
                                        onClick = { book?.let(choose) }) {
                                        Column(Modifier.fillMaxWidth()) {
                                            Text(row.item.displayName)
                                            Text((if (book == null) "Unavailable" else if (book.remote != null) "TeraBox" else "On device") +
                                                " · " + row.item.sha256.take(12), style = MaterialTheme.typography.bodySmall)
                                        }
                                    }
                                }
                            }
                        }
                        if (page.rows.isNotEmpty() && (page.newer || page.older)) Row {
                            TextButton(enabled = page.newer, onClick = { go(page.rows.first().item.locationId, true) }) { Text("Previous") }
                            TextButton(enabled = page.older, onClick = { go(page.rows.last().item.locationId) }) { Text("Next") }
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(onClick = onClose) { Text("Back") } })
}
