package com.asterion.nexus

import android.app.Activity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext
import java.util.concurrent.TimeUnit

@Composable
fun NexusEpisodeAssemblyPane(onRefresh: () -> Unit) {
    val activity = LocalContext.current as Activity
    val app = activity.applicationContext
    val manager = remember(app) { WorkManager.getInstance(app) }
    val info by remember(manager) {
        manager.getWorkInfosForUniqueWorkFlow(NexusEpisodeAssemblyWorker.WORK)
    }.collectAsState(initial = emptyList())
    val job = info.firstOrNull { !it.state.isFinished }
        ?: info.maxByOrNull { NexusEpisodeAssemblyWorker.submissionTime(it.tags) }
    val scope = rememberCoroutineScope()
    var title by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var page by rememberSaveable { mutableIntStateOf(0) }
    var chosen by rememberSaveable { mutableStateOf(arrayListOf<String>()) }
    var starting by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var libraryProblem by remember { mutableStateOf("") }
    var operationProblem by remember { mutableStateOf("") }
    var videos by remember { mutableStateOf<List<NexusRegistry.Item>>(emptyList()) }
    var selected by remember { mutableStateOf<List<NexusRegistry.Item>>(emptyList()) }
    val busy = starting || job?.state?.isFinished == false
    LaunchedEffect(query, page) {
        delay(180)
        try {
            videos = withContext(Dispatchers.IO) {
                NexusRegistry(app).searchPage(query.trim(), page * 50, 50, "Videos").distinctBy { it.sha256 }
            }
            libraryProblem = ""
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            libraryProblem = e.message ?: "Episode list unavailable"
        }
    }
    LaunchedEffect(chosen) {
        selected = withContext(Dispatchers.IO) {
            val registry = NexusRegistry(app)
            chosen.mapNotNull { sha -> runCatching { registry.find(sha) }.getOrNull() }
        }
    }
    LaunchedEffect(job?.id, job?.state) {
        if (job?.state == WorkInfo.State.SUCCEEDED) onRefresh()
    }
    LazyColumn(
        Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start=14.dp, end=14.dp, top=10.dp, bottom=80.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (job != null) item {
            AssemblyStatus(job, onStop = { manager.cancelWorkById(job.id) }, onOpen = { sha ->
                NexusFileOpen.open(activity, NexusLibraryProvider.uriFor(activity, sha), "video/mp4", "Assembled episodes")
            })
        }
        item {
            OutlinedTextField(title, { title = it }, label = { Text("Series title") },
                singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = !busy)
        }
        if (chosen.isNotEmpty()) item {
            Text("Playback order", style = MaterialTheme.typography.titleMedium)
        }
        items(chosen, key = { "selected:$it" }) { sha ->
            val index = chosen.indexOf(sha)
            ListItem(
                headlineContent = { Text(selected.firstOrNull { it.sha256 == sha }?.displayName
                    ?: "Episode unavailable", maxLines = 2, overflow = TextOverflow.Ellipsis) },
                leadingContent = { Text("${index + 1}") },
                trailingContent = {
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        TextButton(enabled = !busy && index > 0, onClick = {
                            chosen = ArrayList(chosen).apply { removeAt(index); add(index - 1, sha) }
                        }) { Text("Move up") }
                        TextButton(enabled = !busy, onClick = {
                            chosen = ArrayList(chosen).apply { remove(sha) }
                        }) { Text("Remove") }
                    }
                }
            )
        }
        if (operationProblem.isNotBlank()) item {
            Text(operationProblem, color = MaterialTheme.colorScheme.error)
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(enabled = !busy && title.isNotBlank() && chosen.size >= 2 && selected.size == chosen.size,
                    onClick = {
                        operationProblem = ""
                        starting = true
                        scope.launch {
                            try {
                                runInterruptible(Dispatchers.IO) {
                                    NexusEpisodeAssemblyWorker.enqueue(app, title, chosen).result.get(10, TimeUnit.SECONDS)
                                }
                            } catch (e: CancellationException) { throw e }
                            catch (e: Exception) { operationProblem = e.cause?.message ?: e.message ?: "Assembly could not be queued" }
                            finally { starting = false }
                        }
                    }) { Text("Assemble MP4") }
                Box {
                    TextButton(enabled = !busy && chosen.isNotEmpty() && selected.size == chosen.size,
                        onClick = { editing = true }) { Text("Edit timeline") }
                    DropdownMenu(expanded = editing, onDismissRequest = { editing = false }) {
                        DropdownMenuItem(text = { Text("Trim and reorder") }, onClick = {
                            editing = false
                            NexusVideoEditActivity.open(activity, chosen, title)
                        })
                        if (chosen.size >= 2) DropdownMenuItem(text = { Text("Review repeated segments") }, onClick = {
                            editing = false
                            NexusVideoEditActivity.open(activity, chosen, title, automatic = true)
                        })
                    }
                }
            }
        }
        item {
            OutlinedTextField(query, { query = it; page = 0 }, label = { Text("Find episodes") },
                singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = !busy)
        }
        if (libraryProblem.isNotBlank()) item {
            Text(libraryProblem, color = MaterialTheme.colorScheme.error)
        }
        items(videos.filter { it.sha256 !in chosen }, key = { "video:${it.sha256}" }) { entry ->
            TextButton(enabled = !busy && chosen.size < 100,
                onClick = { chosen = ArrayList(chosen).apply { add(entry.sha256) } },
                modifier = Modifier.fillMaxWidth()) { Text(entry.displayName, maxLines = 2, overflow = TextOverflow.Ellipsis) }
        }
        if (page > 0 || videos.size == 50) item {
            Row {
                TextButton(enabled = page > 0 && !busy, onClick = { page-- }) { Text("Previous") }
                TextButton(enabled = videos.size == 50 && !busy, onClick = { page++ }) { Text("Next") }
            }
        }
    }
}

@Composable
private fun AssemblyStatus(job: WorkInfo, onStop: () -> Unit, onOpen: (String) -> Unit) {
    val data = job.progress
    val stage = data.getString("stage")
    val episode = data.getInt("episode", 0)
    val total = data.getInt("total", 0)
    val sampleSeconds = data.getLong("time_us", 0) / 1_000_000L
    val progress = when (job.state) {
        WorkInfo.State.SUCCEEDED -> "Assembly complete"
        WorkInfo.State.FAILED -> "Assembly needs attention"
        WorkInfo.State.CANCELLED -> "Assembly stopped"
        WorkInfo.State.RUNNING -> assemblyStageLabel(stage, episode, total)
        else -> "Assembly queued"
    }
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(progress, style = MaterialTheme.typography.titleMedium)
            if (!job.state.isFinished) {
                if (stage == "assembling" && total > 0) {
                    LinearProgressIndicator(progress = { ((episode - 1f) / total).coerceIn(0f,1f) },
                        modifier = Modifier.fillMaxWidth())
                    Text("${sampleSeconds / 60}m ${sampleSeconds % 60}s read from this episode",
                        style = MaterialTheme.typography.bodySmall)
                } else LinearProgressIndicator(Modifier.fillMaxWidth())
                TextButton(onClick = onStop) { Text("Stop") }
            }
            job.outputData.getString("problem")?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            job.outputData.getString("publication")?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            job.outputData.getString("original")?.let { sha ->
                TextButton(onClick = { onOpen(sha) }) { Text("Open assembled video") }
            }
        }
    }
}

internal fun assemblyStageLabel(stage: String?, episode: Int, total: Int): String = when (stage) {
    "checking" -> "Checking episode $episode of $total"
    "boundaries" -> "Checking repeated opening and ending segments"
    "assembling" -> "Assembling episode $episode of $total"
    "verifying" -> "Verifying the completed output"
    "saving" -> "Saving the verified MP4"
    else -> "Preparing original episodes"
}
