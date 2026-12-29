package com.asterion.nexus

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.text.format.Formatter
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.asterion.nexus.NexusCreatorTask.Original
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

/** No requested write grant, arbitrary File URI, web intent or input plan.
 * A local document result is a draft selection, not consent to process it. */
internal class NexusCreatorDocuments : ActivityResultContracts.OpenMultipleDocuments() {
    override fun createIntent(context: Context, input: Array<String>): Intent =
        super.createIntent(context, input).putExtra(Intent.EXTRA_LOCAL_ONLY, true)
}

private fun cleanName(value: String?, fallback: String): String =
    value.orEmpty().filterNot { it.isISOControl() || it in '\u202a'..'\u202e' || it in '\u2066'..'\u2069' }
        .trim().take(120).ifBlank { fallback }

internal fun creatorDocuments(c: Context, selected: List<Uri>): List<Original> {
    require(selected.isNotEmpty())
    return selected.distinct().mapIndexed { index, uri ->
        require(uri.scheme == "content" && !uri.authority.isNullOrBlank() &&
            c.packageManager.resolveContentProvider(uri.authority!!, 0)?.packageName != c.packageName)
        val name = runCatching {
            c.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
                if (it.moveToFirst()) it.getString(0) else null
            }
        }.getOrNull()
        Original(uri.toString(), cleanName(name, "Document " + (index + 1)))
    }
}

private data class CreatorLibraryRow(val original: Original, val detail: String)

@Composable
internal fun CreatorLibrary(selected: List<Original>, max: Int, onChoose: (List<Original>) -> Unit, close: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val pageSize = 24
    var choice by remember { mutableStateOf(selected) }
    var query by remember { mutableStateOf("") }
    var anchors by remember { mutableStateOf<List<NexusRegistry.CreatorAnchor?>>(listOf(null)) }
    val anchor=anchors.last()
    var refresh by remember { mutableIntStateOf(0) }
    var page by remember { mutableStateOf<List<CreatorLibraryRow>?>(null) }
    var nextAnchor by remember { mutableStateOf<NexusRegistry.CreatorAnchor?>(null) }
    var error by remember { mutableStateOf(false) }
    LaunchedEffect(query, anchor, refresh) {
        page = null
        error = false
        nextAnchor = null
        val term = query
        val skip = anchor
        delay(140)
        try {
            val (items, next) = withContext(Dispatchers.IO) {
                val registry = NexusRegistry(app)
                val hits = registry.creatorDevicePage(term, skip, pageSize)
                val rows = hits.items.filter { it.sourceKind != "cloud-verified" && registry.localPresent(it) }.map {
                    val uri = NexusLibraryProvider.uriForItem(app, it)
                    val label = cleanName(it.displayName, "Library original") + " · " + it.sha256.take(10)
                    CreatorLibraryRow(Original(uri.toString(), label),
                        Formatter.formatFileSize(app, it.length) + " · Location " + it.locationId)
                }
                rows to hits.next
            }
            page = items
            nextAnchor = next
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) { error = true }
    }
    AlertDialog(
        onDismissRequest = close,
        title = { Text("On this device") },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedTextField(query, { query = it; anchors = listOf(null); nextAnchor=null },
                    label = { Text("Search Library") }, singleLine = true, modifier = Modifier.fillMaxWidth())
                Text("Selected " + choice.size + if(max==Int.MAX_VALUE)"" else " / " + max, style = MaterialTheme.typography.labelLarge)
                val current = page
                when {
                    error -> TextButton(onClick = { refresh++ }) { Text("Couldn’t read this page. Retry") }
                    current == null -> LinearProgressIndicator(Modifier.fillMaxWidth())
                    current.isEmpty() -> Text("No local originals on this page.")
                    else -> LazyColumn(Modifier.heightIn(max = 320.dp).weight(1f, fill = false)) {
                        items(current, key = { it.original.uri }) { row ->
                            val checked = choice.any { it.uri == row.original.uri }
                            val enabled = checked || choice.size < max
                            Row(Modifier.fillMaxWidth().clickable(enabled = enabled) {
                                choice = if (checked) choice.filterNot { it.uri == row.original.uri } else choice + row.original
                            }.padding(vertical = 8.dp)) {
                                Checkbox(checked, onCheckedChange = null, enabled = enabled, modifier = Modifier.padding(end = 10.dp))
                                Column(Modifier.weight(1f)) {
                                    Text(row.original.label, style = MaterialTheme.typography.bodyMedium)
                                    Text(row.detail, style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
                if (nextAnchor!=null || anchors.size>1) Row {
                    TextButton(onClick = { anchors=anchors.dropLast(1) }, enabled = anchors.size>1) { Text("Previous") }
                    TextButton(onClick = { nextAnchor?.let{anchors=anchors+it;nextAnchor=null} }, enabled = nextAnchor!=null) { Text("Next") }
                }
            }
        },
        confirmButton = { TextButton(onClick = { onChoose(choice) }) { Text("Use selection") } },
        dismissButton = { TextButton(onClick = close) { Text("Cancel") } }
    )
}
