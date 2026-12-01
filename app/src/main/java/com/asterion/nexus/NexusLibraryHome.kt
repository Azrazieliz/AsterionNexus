package com.asterion.nexus

import android.app.Activity
import android.content.Context
import android.net.Uri
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.sp
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.material3.Checkbox
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.azrael.pixivdumpsync.AsterionContentSuggestions
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private val homeShortcuts = linkedMapOf(
    "Folders" to "Browse folders",
    "Suggestions" to "Discover",
    "Review" to "Review",
    "Collections" to "Collections"
)

@Composable
internal fun NexusLibraryHome(
    modifier: Modifier,
    refresh: Boolean,
    onRoute: (String) -> Unit,
    onRead: (Uri, String, String, Int) -> Unit
) {
    val activity = LocalContext.current as Activity
    val registry = remember(activity) { NexusRegistry(activity) }
    val prefs = remember(activity) { activity.getSharedPreferences("nexus_home", Context.MODE_PRIVATE) }
    var customization by remember { mutableStateOf(false) }
    var shortcuts by remember { mutableStateOf(prefs.getStringSet("shortcuts", homeShortcuts.keys).orEmpty().toSet()) }
    var recommendations by remember { mutableStateOf(prefs.getBoolean("recommendations", true)) }
    var continuation by remember { mutableStateOf(prefs.getBoolean("continuation", true)) }
    var recommendationChanges by remember { mutableStateOf(0) }
    var status by remember { mutableStateOf("") }
    var active by remember { mutableStateOf<String?>(null) }
    var opening by remember { mutableStateOf(false) }
    val tasks = rememberCoroutineScope()
    val reading by produceState(emptyList<NexusRegistry.Continuation>(), refresh, continuation) {
        value = if (continuation) withContext(Dispatchers.IO) {
            runCatching { registry.recentContinuation(false, 4) }.getOrDefault(emptyList())
        } else emptyList()
    }
    val watching by produceState(emptyList<NexusRegistry.Continuation>(), refresh, continuation) {
        value = if (continuation) withContext(Dispatchers.IO) {
            runCatching { registry.recentContinuation(true, 4) }.getOrDefault(emptyList())
        } else emptyList()
    }
    val picks by produceState(emptyList<NexusUnifiedEntry>(), refresh, recommendations, recommendationChanges) {
        value = if (recommendations) withContext(Dispatchers.IO) {
            runCatching {
                AsterionContentSuggestions.homeRecommendations(activity).take(6).map {
                    NexusUnifiedEntry(it.title, it.reason, it.source, web = it.url,
                        preview = it.preview, area = it.area, kind = it.kind, origin = it.origin,
                        filename = it.filename, creators = it.creators)
                }
            }.getOrDefault(emptyList())
        } else emptyList()
    }
    LazyColumn(modifier, contentPadding = PaddingValues(horizontal = 16.dp, vertical = 10.dp),
        verticalArrangement = Arrangement.spacedBy(10.dp)) {
        item {
            Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                Spacer(Modifier.weight(1f))
                Column {
                    TextButton(onClick = { customization = true }) { Text("Customize") }
                    DropdownMenu(expanded = customization, onDismissRequest = { customization = false }) {
                        homeShortcuts.forEach { (key, label) ->
                            DropdownMenuItem(text = { Text(label) }, trailingIcon = {
                                Checkbox(checked = key in shortcuts, onCheckedChange = null)
                            }, onClick = {
                                shortcuts = if (key in shortcuts) shortcuts - key else shortcuts + key
                                prefs.edit().putStringSet("shortcuts", shortcuts).apply()
                            })
                        }
                        DropdownMenuItem(text = { Text("Continue reading and watching") }, trailingIcon = {
                            Checkbox(checked = continuation, onCheckedChange = null)
                        }, onClick = {
                            continuation = !continuation
                            prefs.edit().putBoolean("continuation", continuation).apply()
                        })
                        DropdownMenuItem(text = { Text("Recommendations") }, trailingIcon = {
                            Checkbox(checked = recommendations, onCheckedChange = null)
                        }, onClick = {
                            recommendations = !recommendations
                            prefs.edit().putBoolean("recommendations", recommendations).apply()
                        })
                    }
                }
            }
        }
        if (shortcuts.isNotEmpty()) item {
            LazyRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                items(homeShortcuts.keys.filter { it in shortcuts }) { route ->
                    OutlinedButton(onClick = { onRoute(route) }) { Text(homeShortcuts.getValue(route)) }
                }
            }
        }
        if (reading.isNotEmpty()) {
            item { Text("Continue reading", style = MaterialTheme.typography.titleMedium) }
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(reading, key = { "reading:${it.uri()}" }) { entry ->
                        ContinuationPreview(entry,false,true) {
                            onRead(entry.uri(),entry.mime(),entry.name(),entry.position().toInt())
                        }
                    }
                }
            }
        }
        if (watching.isNotEmpty()) {
            item { Text("Continue watching", style = MaterialTheme.typography.titleMedium) }
            item {
                LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(watching, key = { "watching:${it.uri()}" }) { entry ->
                        ContinuationPreview(entry,true,!opening) {
                    opening = true
                    status = ""
                    tasks.launch {
                        try {
                            withContext(Dispatchers.IO) { checkPlaybackSource(activity, entry) }
                            val original = NexusFileOpen.PlaybackItem(entry.uri(), entry.mime(), entry.name(), entry.identity())
                            NexusFileOpen.openPlaybackQueue(activity, listOf(original), 0, entry.position())
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            status = failure.message ?: "Could not resume this video"
                        } finally {
                            opening = false
                        }
                    }
                        }
                    }
                }
            }
        }
        if (picks.isNotEmpty()) {
            item { Text("Recommended", style = MaterialTheme.typography.titleMedium) }
            item {
                LazyRow(horizontalArrangement=Arrangement.spacedBy(10.dp)) {
                    items(picks,key={"pick:${it.web}"}){pick->
                        Box(Modifier.width(if(pick.area=="VIDEOS")252.dp else 164.dp)){
                            NexusSearchTile(pick,onDismissRecommendation={
                    pick.web?.let { AsterionContentSuggestions.noteRecommendation(activity,it,pick.title,false) }
                    recommendationChanges++
                }) {
                    if (active == null) tasks.launch {
                        active = pick.web
                        status = "Resolving original"
                        try {
                            status = withContext(Dispatchers.IO) {
                                pick.web?.let { AsterionContentSuggestions.noteRecommendation(activity,it,pick.title,true) }
                                acquireNexusEntry(activity, pick)
                            }
                            recommendationChanges++
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (failure: Exception) {
                            status = failure.message ?: "Acquisition unavailable"
                        } finally {
                            active = null
                        }
                    }
                            }
                        }
                    }
                }
            }
        }
        if (status.isNotBlank()) item { Text(status, style = MaterialTheme.typography.bodySmall) }
    }
}

/** Actual existing media covers, never a downloaded library duplicate. */
@Composable
private fun ContinuationPreview(entry:NexusRegistry.Continuation,video:Boolean,enabled:Boolean,onOpen:()->Unit){
    val context=LocalContext.current
    val preview by produceState<Bitmap?>(null,entry.identity(),entry.uri(),entry.position()){
        value=withContext(Dispatchers.IO){
            runCatching{
                val uri=entry.uri()
                if(uri.authority==FgTeraboxDocumentsProvider.AUTHORITY){
                    val file=FgTeraboxDocumentsProvider.scopedFile(uri)
                    val client=FgTeraboxClient.forScope(context,file.scope)
                    client.requireScope(file.scope)
                    val parent=file.path.substringBeforeLast('/').ifEmpty{"/"}
                    if(video)client.openThumbnail(file.path,parent,1).use{BitmapFactory.decodeStream(it)}
                    else com.openlocal.office.core.ReaderCovers.open(context,uri,entry.name(),file.size,0L)
                        .use{BitmapFactory.decodeStream(it)}
                }else {
                    val item=NexusRegistry(context).find(uri.lastPathSegment)
                    item?.let{NexusContentThumbnail.load(context,it)}
                }
            }.getOrNull()
        }
    }
    Column(Modifier.width(if(video)252.dp else 142.dp).clip(RoundedCornerShape(10.dp))
        .clickable(enabled=enabled,onClick=onOpen)){
        Box(Modifier.fillMaxWidth().aspectRatio(if(video)16f/9f else .70f)
            .background(NexusVisual.imageBackdrop),contentAlignment=Alignment.Center){
            if(preview!=null)Image(preview!!.asImageBitmap(),entry.name(),Modifier.fillMaxSize(),contentScale=ContentScale.Fit)
            else Text(if(video)"Video" else entry.name().substringAfterLast('.',"Book").uppercase(),
                color=NexusVisual.muted,fontSize=12.sp)
            if(video)Text("▶",Modifier.align(Alignment.Center),color=androidx.compose.ui.graphics.Color.White,fontSize=26.sp)
        }
        val progress=(entry.position().toDouble()/entry.total().coerceAtLeast(1L)).coerceIn(0.0,1.0).toFloat()
        if(entry.total()>0)LinearProgressIndicator(progress={progress},modifier=Modifier.fillMaxWidth().height(2.dp),
            color=NexusVisual.silver,trackColor=NexusVisual.panel)
        Text(entry.name(),Modifier.padding(horizontal=2.dp,vertical=5.dp),fontWeight=FontWeight.Medium,
            fontSize=13.sp,maxLines=2,overflow=TextOverflow.Ellipsis,color=NexusVisual.text)
    }
}

private fun checkPlaybackSource(context: Context, entry: NexusRegistry.Continuation) {
    val uri = entry.uri()
    if (uri.authority != FgTeraboxDocumentsProvider.AUTHORITY) return
    val file = FgTeraboxDocumentsProvider.scopedFile(uri)
    val client = FgTeraboxClient.forScope(context, file.scope)
    val metadata = client.fileDetails(file.path)
    val expected = entry.identity().split(':')
    val revisionMatches = if (expected.size == 4 && expected[0] == file.scope) {
        val modified = metadata.optLong("server_mtime", 0L)
        metadata.optString("fs_id") == expected[1] &&
            (modified == 0L || expected[3] == "0" || modified.toString() == expected[3])
    } else true
    client.requireScope(file.scope)
    check(metadata.optString("path") == file.path && metadata.optInt("isdir", 0) == 0 &&
        metadata.optLong("size", -1L) == file.size && revisionMatches) {
        "The original changed. Open the current file from Library."
    }
}
