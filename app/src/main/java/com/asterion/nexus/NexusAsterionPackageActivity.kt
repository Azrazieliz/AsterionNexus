package com.asterion.nexus

import android.net.Uri
import android.content.Intent
import android.os.Bundle
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible

/** Package inspection stays on the authorized source URI and reads one block at a time. */
class NexusAsterionPackageActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val uri = intent.data ?: run { finish(); return }
        val title = intent.getStringExtra("title").orEmpty()
        setContent { NexusSkin { PackageViewer(uri, title) } }
    }

    private fun readIndex(uri: Uri): NexusAsterionPackage.Index? {
        val length = contentResolver.query(uri, arrayOf(OpenableColumns.SIZE), null, null, null)
            ?.use { cursor -> if (cursor.moveToFirst() && !cursor.isNull(0)) cursor.getLong(0) else -1L } ?: -1L
        val source = contentResolver.openInputStream(uri) ?: error("Cannot read the selected package")
        return source.buffered().use { input ->
            if (NexusAsterionPackage.wire(input) == NexusAsterionPackage.Wire.INDEXED) {
                NexusAsterionPackage.requireRuntime()
                null
            } else NexusAsterionPackage.read(input, length)
        }
    }

    @Composable
    private fun PackageViewer(uri: Uri, title: String) {
        var index by remember(uri) { mutableStateOf<NexusAsterionPackage.Index?>(null) }
        var problem by remember(uri) { mutableStateOf("") }
        var selected by remember(uri) { mutableStateOf<NexusAsterionPackage.Entry?>(null) }
        var selectedText by remember { mutableStateOf("") }
        var section by remember { mutableStateOf("Objects") }
        var limit by remember(section) { mutableIntStateOf(40) }
        LaunchedEffect(uri) {
            try {
                val parsed = runInterruptible(Dispatchers.IO) { readIndex(uri) }
                if (parsed == null) {
                    startActivity(Intent(this@NexusAsterionPackageActivity, NexusAsterionWorkspaceActivity::class.java)
                        .setData(uri).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    finish()
                } else index = parsed
            }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { problem = e.message ?: "Package could not be read" }
        }
        LaunchedEffect(uri, index, selected) {
            val item = selected ?: return@LaunchedEffect
            selectedText = ""
            val block = index?.blocks?.get(item.hash)
            if (section == "Dependencies") {
                selectedText = "Pinned package SHA-256\n" + item.hash
            } else if (block != null) {
                try {
                    selectedText = runInterruptible(Dispatchers.IO) {
                        val fd = contentResolver.openFileDescriptor(uri, "r") ?: error("Package range unavailable")
                        ParcelFileDescriptor.AutoCloseInputStream(fd).use { input ->
                            input.channel.position(block.offset)
                            NexusAsterionPackage.inspectBlock(input, block, item, section == "Objects")
                        }
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { selectedText = e.message ?: "Block verification failed" }
            }
        }
        val manifest = index
        val rows = when (section) {
            "Resources" -> manifest?.resources
            "Dependencies" -> manifest?.dependencies
            else -> manifest?.objects
        }.orEmpty()
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Text(manifest?.let { it.title.ifBlank { it.id } } ?: title.ifBlank { "Asterion package" },
                    style = MaterialTheme.typography.headlineSmall)
                if (manifest != null) {
                    Text("${manifest.id} · ${manifest.profile.replaceFirstChar(Char::uppercase)} · Format 0.1.0",
                        style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (manifest.description.isNotBlank()) Text(manifest.description, style = MaterialTheme.typography.bodyMedium)
                    manifest.parent?.let { Text("Revision of $it", style = MaterialTheme.typography.bodySmall) }
                } else if (problem.isBlank()) LinearProgressIndicator(Modifier.fillMaxWidth().padding(top=8.dp))
                if (problem.isNotBlank()) Text(problem, color = MaterialTheme.colorScheme.error)
            }
            if (manifest != null) item {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Objects", "Resources", "Dependencies").forEach { label ->
                        FilterChip(selected = section == label, onClick = { selected = null; section = label },
                            label = { Text(label) })
                    }
                }
            }
            items(rows.take(limit), key = { it.id }) { row ->
                TextButton(onClick = { selected = row }, modifier = Modifier.fillMaxWidth()) {
                    Column(Modifier.fillMaxWidth()) {
                        Text(row.id, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        val entrypoint = manifest?.entrypoints?.contains(row.id) == true && section == "Objects"
                        Text(if (entrypoint) "${row.type} · entrypoint" else row.type,
                            style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                HorizontalDivider()
            }
            if (manifest != null && rows.isEmpty()) item {
                Text("No ${section.lowercase()} in this package", style = MaterialTheme.typography.bodyMedium)
            }
            if (limit < rows.size) item {
                TextButton(onClick = { limit += 40 }) { Text("Show more") }
            }
        }
        selected?.let { row ->
            AlertDialog(onDismissRequest = { selected = null }, title = { Text(row.id) },
                text = {
                    if (selectedText.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else LazyColumn(Modifier.heightIn(max = 400.dp)) {
                        items(selectedText.lineSequence().take(4000).toList()) { line ->
                            Text(line, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }, confirmButton = { TextButton(onClick = { selected = null }) { Text("Close") } })
        }
    }
}
