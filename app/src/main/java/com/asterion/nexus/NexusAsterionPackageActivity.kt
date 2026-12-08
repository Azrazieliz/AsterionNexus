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
import androidx.compose.runtime.saveable.rememberSaveable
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

    private data class Admission(val legacy:NexusAsterionPackage.Index?, val neutral:Boolean)
    private fun readIndex(uri: Uri): Admission {
        // No provider size query or whole-file preparation for neutral
        // packages. Only the historical inline manifest reader needs size.
        val source = contentResolver.openInputStream(uri) ?: error("Cannot read the selected package")
        return source.buffered(128).use { input ->
            when(NexusAsterionPackage.wire(input)){
                NexusAsterionPackage.Wire.INDEXED->{
                    NexusAsterionPackage.requireRuntime()
                    Admission(null,false)
                }
                NexusAsterionPackage.Wire.NEUTRAL->{
                    NexusAsterionPackage.requireRuntime()
                    Admission(null,true)
                }
                NexusAsterionPackage.Wire.LEGACY->{
                    val length=contentResolver.query(uri,arrayOf(OpenableColumns.SIZE),null,null,null)
                        ?.use{cursor->if(cursor.moveToFirst()&&!cursor.isNull(0))cursor.getLong(0)else -1L}?:-1L
                    Admission(NexusAsterionPackage.read(input,length),false)
                }
                null->throw java.io.IOException("Invalid Asterion package header")
            }
        }
    }

    private fun inspect(uri:Uri,block:NexusAsterionPackage.Block,item:NexusAsterionPackage.Entry,isObject:Boolean):String{
        // Prefer native range access. Sequential-only external documents may
        // use a bounded prefix fallback, never a full-file staging copy.
        val fd=contentResolver.openFileDescriptor(uri,"r")?:error("Package range unavailable")
        ParcelFileDescriptor.AutoCloseInputStream(fd).use{input->
            val positioned=try{input.channel.position(block.offset);true}catch(_:java.io.IOException){false}
            if(positioned)return NexusAsterionPackage.inspectBlock(input,block,item,isObject)
        }
        require(block.offset<=16L*1024*1024){"Provider does not support selective access to this block"}
        val stream=contentResolver.openInputStream(uri)?:error("Package source unavailable")
        return stream.use{input->
            var remaining=block.offset
            val buffer=ByteArray(64*1024)
            while(remaining>0){
                if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException()
                val count=input.read(buffer,0,minOf(remaining,buffer.size.toLong()).toInt())
                if(count<=0)throw java.io.EOFException("Package ended before indexed block")
                remaining-=count
            }
            NexusAsterionPackage.inspectBlock(input,block,item,isObject)
        }
    }

    @Composable
    private fun PackageViewer(uri: Uri, title: String) {
        var index by remember(uri) { mutableStateOf<NexusAsterionPackage.Index?>(null) }
        var problem by remember(uri) { mutableStateOf("") }
        var selected by remember(uri) { mutableStateOf<NexusAsterionPackage.Entry?>(null) }
        var selectedText by remember { mutableStateOf("") }
        var section by rememberSaveable(uri.toString()) { mutableStateOf("Objects") }
        var query by rememberSaveable(uri.toString()) { mutableStateOf("") }
        var retry by remember { mutableIntStateOf(0) }
        var indexRetry by remember { mutableIntStateOf(0) }
        var blockProblem by remember { mutableStateOf("") }
        var limit by remember(section,query) { mutableIntStateOf(40) }
        LaunchedEffect(uri,indexRetry) {
            problem=""
            try {
                val parsed = runInterruptible(Dispatchers.IO) { readIndex(uri) }
                if (parsed.legacy == null) {
                    val destination=if(parsed.neutral)NexusNativeAsterionActivity::class.java
                        else NexusAsterionWorkspaceActivity::class.java
                    startActivity(Intent(this@NexusAsterionPackageActivity,destination)
                        .setData(uri).putExtra("title",title).addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
                    finish()
                } else index = parsed.legacy
            }
            catch (e: CancellationException) { throw e }
            catch (e: Exception) { problem = e.message ?: "Package could not be read" }
        }
        LaunchedEffect(uri, index, selected,section,retry) {
            val item = selected ?: return@LaunchedEffect
            selectedText = ""
            blockProblem=""
            val block = index?.blocks?.get(item.hash)
            if (section == "Dependencies") {
                selectedText = "Pinned package SHA-256\n" + item.hash
            } else if (block != null) {
                try {
                    selectedText = runInterruptible(Dispatchers.IO) {
                        inspect(uri,block,item,section=="Objects")
                    }
                } catch (e: CancellationException) { throw e }
                catch (e: Exception) { blockProblem = e.message ?: "Block verification failed" }
            }else blockProblem="Indexed block unavailable"
        }
        val manifest = index
        val rows = when (section) {
            "Resources" -> manifest?.resources
            "Dependencies" -> manifest?.dependencies
            else -> manifest?.objects
        }.orEmpty()
        val filtered=remember(rows,query){if(query.isBlank())rows else rows.filter{
            it.id.contains(query.trim(),ignoreCase=true)||it.type.contains(query.trim(),ignoreCase=true)||
                it.hash.contains(query.trim(),ignoreCase=true)
        }}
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
                if (problem.isNotBlank()){
                    Text(problem,color=MaterialTheme.colorScheme.error)
                    TextButton(onClick={indexRetry++}){Text("Retry package")}
                }
            }
            if (manifest != null) item {
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    listOf("Objects", "Resources", "Dependencies").forEach { label ->
                        FilterChip(selected = section == label, onClick = { selected = null; section = label },
                            label = { Text(label) })
                    }
                }
            }
            if(manifest!=null)item{
                OutlinedTextField(query,{query=it},label={Text("Find by ID, type or hash")},singleLine=true,
                    modifier=Modifier.fillMaxWidth())
                Text("${filtered.size} of ${rows.size} entries",style=MaterialTheme.typography.bodySmall)
            }
            items(filtered.take(limit), key = { it.id }) { row ->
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
            if (manifest!=null&&rows.isNotEmpty()&&filtered.isEmpty())item{Text("No matching entries")}
            if (limit < filtered.size) item {
                TextButton(onClick = { limit += 40 }) { Text("Show more") }
            }
        }
        selected?.let { row ->
            AlertDialog(onDismissRequest = { selected = null }, title = { Text(row.id) },
                text = {
                    if(blockProblem.isNotEmpty()){
                        Column{
                            Text(blockProblem,color=MaterialTheme.colorScheme.error)
                            TextButton(onClick={retry++}){Text("Retry verification")}
                        }
                    }else if (selectedText.isEmpty()) LinearProgressIndicator(Modifier.fillMaxWidth())
                    else LazyColumn(Modifier.heightIn(max = 400.dp)) {
                        items(selectedText.lineSequence().take(4000).toList()) { line ->
                            Text(line, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }, confirmButton = { TextButton(onClick = { selected = null }) { Text("Close") } })
        }
    }
}
