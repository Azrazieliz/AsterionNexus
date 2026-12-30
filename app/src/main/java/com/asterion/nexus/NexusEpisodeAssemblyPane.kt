package com.asterion.nexus

import android.app.Activity
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.runInterruptible
import java.util.UUID

@Composable
private fun EpisodeSource(entry:NexusRegistry.Item){
    val origin=when(entry.sourceKind){
        "cloud-verified"->"TeraBox"
        "nexus-assembly","nexus-video-edit"->"Assembled MP4"
        else->"Library"
    }
    val bytes=android.text.format.Formatter.formatShortFileSize(LocalContext.current,entry.length)
    Text("$origin · $bytes · Copy #${entry.locationId}",style=MaterialTheme.typography.bodySmall)
}

@Composable
fun NexusEpisodeAssemblyPane(onRefresh: () -> Unit) {
    val activity = LocalContext.current as Activity
    val app = activity.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val manager = remember(app) { WorkManager.getInstance(app) }
    val info by remember(manager) {
        manager.getWorkInfosForUniqueWorkFlow(NexusEpisodeAssemblyWorker.WORK)
    }.collectAsState(initial = emptyList())
    var submitted by rememberSaveable { mutableStateOf<String?>(null) }
    var saved by rememberSaveable { mutableStateOf(false) }
    var timelines by rememberSaveable { mutableStateOf(false) }
    val job = info.firstOrNull { !it.state.isFinished }
        ?: info.maxWithOrNull(compareBy<WorkInfo>({ NexusEpisodeAssemblyWorker.submissionTime(it.tags) }, { it.id.toString() == submitted }))
    val activeJob = job?.takeUnless { it.state.isFinished }
    val scope = rememberCoroutineScope()
    var title by rememberSaveable { mutableStateOf("") }
    var query by rememberSaveable { mutableStateOf("") }
    var anchor by rememberSaveable { mutableLongStateOf(0L) }
    var chosen by rememberSaveable(stateSaver=NexusEpisodePickerDraft.order(app)) { mutableStateOf(arrayListOf<String>()) }
    var beforeNumbers by rememberSaveable(stateSaver=NexusEpisodePickerDraft.order(app)) { mutableStateOf(arrayListOf<String>()) }
    var locations by rememberSaveable(stateSaver=NexusEpisodePickerDraft.locations(app)) { mutableStateOf(android.os.Bundle()) }
    var starting by remember { mutableStateOf(false) }
    var editing by remember { mutableStateOf(false) }
    var libraryProblem by remember { mutableStateOf("") }
    var operationProblem by remember { mutableStateOf("") }
    var selectionProblem by remember { mutableStateOf("") }
    var libraryReload by remember { mutableIntStateOf(0) }
    var selectionReload by remember { mutableIntStateOf(0) }
    var loadingVideos by remember { mutableStateOf(true) }
    var older by remember { mutableStateOf(false) }
    var newer by remember { mutableStateOf(false) }
    var videos by remember { mutableStateOf<List<NexusRegistry.Item>>(emptyList()) }
    var selected by remember { mutableStateOf<Map<String, NexusRegistry.Item>>(emptyMap()) }
    var checkedSelection by remember { mutableStateOf<Map<String,Long>?>(null) }
    var availableIds by remember { mutableStateOf<Set<String>>(emptySet()) }
    val selectionIds = chosen.toSet()
    val pickedLocations = selectionIds.associateWith{locations.getLong(it)}
    val selectionReady = checkedSelection == pickedLocations &&
        availableIds.containsAll(selectionIds) && selectionProblem.isBlank() &&
        selectionIds.all { sha ->
            val item=selected[sha]
            item!=null && item.locationId==pickedLocations[sha]
        }
    val missingSelection = checkedSelection == pickedLocations &&
        !availableIds.containsAll(selectionIds)
    val busy = starting || activeJob != null
    val availableVideos = videos.filter { it.sha256 !in selectionIds }

    fun enqueue(request:()->NexusAssemblyRequest) {
        if (starting || activeJob != null) return
        operationProblem = ""
        starting = true
        scope.launch {
            try {
                val selection = request()
                // For a registered selection the ordered hashes and the exact
                // Library copies are already known. Existing edits require a
                // foreground review, not a background job that can only fail.
                if (selection.cloud.isEmpty() && NexusAssemblyAdmission.sourceSelection(selection)) {
                    val modes = runInterruptible(Dispatchers.IO) { NexusTimelineDrafts.saved(app, selection.ids) }
                    if (modes.isNotEmpty()) {
                        if (lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) {
                            NexusVideoEditActivity.openSelection(activity, selection.ids, selection.title,
                                selection.locations, automatic = true in modes)
                        } else operationProblem = "Return to assembly to review your saved timeline."
                        return@launch
                    }
                }
                submitted = runInterruptible(Dispatchers.IO) {
                    NexusEpisodeAssemblyWorker.submit(app, selection, UUID.randomUUID(), true)
                }.toString()
            } catch (e: CancellationException) { throw e }
            catch (e: Exception) { operationProblem = e.cause?.message ?: e.message ?: "Assembly could not be queued" }
            finally { starting = false }
        }
    }

    // The stored order, not a fresh search or an unrelated form draft,
    // owns the live stage, previews, stop target and eventual receipt.
    if (activeJob != null) {
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(10.dp)) {
            AssemblyStatus(activeJob, onStop = { manager.cancelWorkById(activeJob.id) })
            if (operationProblem.isNotBlank()) Text(operationProblem, color = MaterialTheme.colorScheme.error)
        }
        return
    }

    if(saved){
        NexusSavedEpisodePage{saved=false;selectionReload++;libraryReload++}
        return
    }
    if(timelines){
        NexusTimelinePage{timelines=false;selectionReload++;libraryReload++}
        return
    }
    LaunchedEffect(query, anchor, libraryReload) {
        loadingVideos = true
        libraryProblem = ""
        videos = emptyList()
        older=false
        newer=false
        delay(180)
        try {
            val result = runInterruptible(Dispatchers.IO) {
                NexusRegistry(app).episodeSelectionPage(query.trim(),anchor,51)
            }
            // Advance with the page's actual location, not the count after
            // hiding already selected videos or the number of current rows.
            videos = result.take(50).let{if(anchor<0)it.reversed() else it}
            newer = if(anchor<0)result.size>50 else anchor>0
            older = if(anchor<0)true else result.size>50
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            libraryProblem = e.message ?: "Episode list unavailable"
        } finally {
            loadingVideos = false
        }
    }

    // Reordering a selection does not invalidate its identities. Newly added
    // entries retain their known names while the registry check runs.
    LaunchedEffect(pickedLocations,selectionReload) {
        checkedSelection = null
        selectionProblem = ""
        try {
            val resolved = runInterruptible(Dispatchers.IO) {
                NexusRegistry(app).episodeSelections(pickedLocations)
            }
            selected = selected.filterKeys { it in selectionIds } + resolved
            availableIds = resolved.keys
            checkedSelection = pickedLocations
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            selectionProblem = e.message ?: "Could not verify the selected episodes"
        }
    }
    LaunchedEffect(job?.id, job?.state) {
        if (job?.state == WorkInfo.State.SUCCEEDED) onRefresh()
    }

    Column(
        Modifier.fillMaxSize().padding(start = 10.dp, end = 10.dp, top = 6.dp, bottom = 8.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)
    ) {
        if (starting) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Queuing assembly", style = MaterialTheme.typography.bodySmall)
        }
        LazyColumn(
            Modifier.weight(1f).fillMaxWidth(),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            item{
                NexusEpisodeSuggestionCard(activity,libraryReload,!busy){libraryReload++}
            }
            item{
                Column{
                    TextButton(enabled=!busy && !editing,onClick={timelines=true}){Text("Saved timelines · resume editing")}
                    TextButton(enabled=!busy && !editing,onClick={saved=true}){Text("Saved MP4s · review edits and upload")}
                }
            }
            if (job != null && job.state.isFinished && !starting) item {
                AssemblyStatus(job, onStop = {}, onReview = { episodes, reviewTitle, automatic, selectedLocations ->
                    NexusVideoEditActivity.openSelection(activity,episodes,reviewTitle,selectedLocations,automatic)
                }, onRetry = { retained -> enqueue { retained } })
            }
            item {
                val badTitle=title.isNotBlank()&&!NexusEpisodeOrder.validTitle(title.trim())
                OutlinedTextField(title, { if(it.length<=150)title = it }, label = { Text("Series title") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = !busy,isError=badTitle)
                if(badTitle)Text("Use a title without slashes or control characters.",color=MaterialTheme.colorScheme.error)
            }
            if (chosen.isNotEmpty()) item {
                val plan=if(selectionReady&&chosen.size>=2)
                    remember(chosen,selected){NexusEpisodeOrder.plan(chosen.map{selected.getValue(it).displayName})}
                    else null
                Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically){
                    Text("Playback order · ${chosen.size} episodes",Modifier.weight(1f),style=MaterialTheme.typography.titleMedium)
                    if(plan?.changesOrder==true)TextButton(enabled=!busy,onClick={
                        beforeNumbers=ArrayList(chosen)
                        chosen=ArrayList(plan.indices.map{chosen[it]})
                        if(title.isBlank())title=plan.outputTitle.orEmpty()
                    }){Text("Use episode numbers")}
                    else if(beforeNumbers.isNotEmpty()&&beforeNumbers.size==chosen.size&&beforeNumbers.toSet()==selectionIds)
                        TextButton(enabled=!busy,onClick={
                            chosen=ArrayList(beforeNumbers);beforeNumbers=arrayListOf()
                        }){Text("Restore my order")}
                }
                if(title.isBlank())plan?.outputTitle?.let{suggestion->
                    TextButton(enabled=!busy,onClick={title=suggestion}){Text("Use title: $suggestion")}
                }
                plan?.notes?.forEach{Text(it,style=MaterialTheme.typography.bodyMedium)}
                if(plan!=null)Text(NexusEpisodeOrder.mp4Policy,style=MaterialTheme.typography.bodySmall)
            }
            if (chosen.size >= 2 && selectionReady) item {
                NexusEpisodeStrip(NexusAssemblyRequest("Selection",chosen.toList(),locations=chosen.map{selected.getValue(it).locationId}),0)
            }
            items(chosen, key = { "selected:$it" }) { sha ->
                val index = chosen.indexOf(sha)
                val entry = selected[sha]
                val unavailable = checkedSelection == pickedLocations && sha !in availableIds
                Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant) {
                    Column(Modifier.fillMaxWidth().padding(10.dp)) {
                        Row(verticalAlignment = Alignment.Top, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            Text("${index + 1}", style = MaterialTheme.typography.titleMedium)
                            Column(Modifier.weight(1f)) {
                                // The episode number often occurs at the end of
                                // the filename; do not ellipsize that identity.
                                Text(entry?.displayName ?: if (unavailable) "Episode unavailable" else "Checking episode…")
                                if(entry!=null)EpisodeSource(entry)
                                if (unavailable) Text("Restore this original or reconnect its TeraBox account.",
                                    color = MaterialTheme.colorScheme.error, style = MaterialTheme.typography.bodySmall)
                                else if (checkedSelection != pickedLocations && selectionProblem.isBlank())
                                    Text("Checking availability", style = MaterialTheme.typography.bodySmall)
                            }
                        }
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                            TextButton(enabled = !busy && index > 0, onClick = {
                                beforeNumbers=arrayListOf()
                                chosen = ArrayList(chosen).apply { removeAt(index); add(index - 1, sha) }
                            }) { Text("Move up") }
                            TextButton(enabled = !busy && index < chosen.lastIndex, onClick = {
                                beforeNumbers=arrayListOf()
                                chosen = ArrayList(chosen).apply { removeAt(index); add(index + 1, sha) }
                            }) { Text("Move down") }
                            TextButton(enabled = !busy, onClick = {
                                beforeNumbers=arrayListOf()
                                chosen = ArrayList(chosen).apply { remove(sha) }
                                selected = selected - sha
                                locations=android.os.Bundle(locations).apply{remove(sha)}
                            }) { Text("Remove") }
                        }
                    }
                }
            }
            if (selectionProblem.isNotBlank() || missingSelection) item {
                Text(selectionProblem.ifBlank { "One or more selected episodes are unavailable." },
                    color = MaterialTheme.colorScheme.error)
                TextButton(enabled = !busy, onClick = { selectionReload++ }) { Text("Retry verification") }
            }
            item {
                OutlinedTextField(query, { if(it.length<=256 && '\u0000' !in it){query = it; anchor = 0L} }, label = { Text("Find episodes") },
                    singleLine = true, modifier = Modifier.fillMaxWidth(), enabled = !busy)
                Text("Choose one copy per episode. Connect TeraBox to include cloud originals.",
                    style=MaterialTheme.typography.bodySmall)
            }
            if (loadingVideos) item {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("Searching episodes", style = MaterialTheme.typography.bodySmall)
            } else if (libraryProblem.isNotBlank()) item {
                Text(libraryProblem, color = MaterialTheme.colorScheme.error)
                TextButton(enabled = !busy, onClick = { libraryReload++ }) { Text("Retry search") }
            } else if (availableVideos.isEmpty()) item {
                Text(if (videos.isNotEmpty()) "All episodes on this page are already selected"
                    else if (query.isBlank()) "No episodes on this page" else "No episodes match this search",
                    style = MaterialTheme.typography.bodySmall)
            }
            if (!loadingVideos && libraryProblem.isBlank()) {
                items(availableVideos, key = { "video:${it.locationId}" }) { entry ->
                    TextButton(enabled = !busy,
                        onClick = {
                            if (entry.sha256 !in chosen) {
                                try{
                                    NexusEpisodeResources.rows(Math.addExact(chosen.size,1),768L,"Selected episode metadata")
                                    beforeNumbers=arrayListOf()
                                    locations=android.os.Bundle(locations).apply{putLong(entry.sha256,entry.locationId)}
                                    selected = selected + (entry.sha256 to entry)
                                    chosen = ArrayList(chosen).apply { add(entry.sha256) }
                                    operationProblem=""
                                }catch(e:IllegalArgumentException){operationProblem=e.message?:"Could not admit this episode."}
                            }
                        }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth()){
                                Text(entry.displayName)
                                EpisodeSource(entry)
                            }
                        }
                }
            }
            if(!loadingVideos)item {
                Row(Modifier.fillMaxWidth(),verticalAlignment = Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween) {
                    if(newer && videos.isNotEmpty())TextButton(enabled = !busy,onClick = { anchor = -videos.first().locationId }) { Text("Previous") }
                    TextButton(enabled = !busy,onClick = { anchor = 0L; libraryReload++; selectionReload++ }) { Text("Refresh list") }
                    if(older && videos.isNotEmpty())TextButton(enabled = !busy,onClick = { anchor = videos.last().locationId }) { Text("Next") }
                }
            }
        }
        if (operationProblem.isNotBlank()) {
            Text(operationProblem, color = MaterialTheme.colorScheme.error)
        }
        if (!busy) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                val automaticPlan=if(selectionReady&&chosen.size>=2)NexusEpisodeOrder.plan(chosen.map{selected.getValue(it).displayName}) else null
                val outputTitle=title.trim().ifBlank{automaticPlan?.outputTitle.orEmpty()}
                Button(enabled = NexusEpisodeOrder.validTitle(outputTitle) && chosen.size >= 2 && selectionReady,
                    onClick = {
                        val requestedTitle = outputTitle
                        val requestedOrder = if(automaticPlan?.recognized==true&&beforeNumbers.isEmpty())automaticPlan.indices.map{chosen[it]} else chosen.toList()
                        val requestedLocations=requestedOrder.map{selected.getValue(it).locationId}
                        enqueue { NexusAssemblyRequest(requestedTitle,requestedOrder,locations=requestedLocations) }
                    }) { Text("Assemble MP4") }
                Box {
                    TextButton(enabled = chosen.isNotEmpty() && selectionReady,
                        onClick = { editing = true }) { Text("Edit timeline") }
                    DropdownMenu(expanded = editing, onDismissRequest = { editing = false }) {
                        DropdownMenuItem(text = { Text("Trim and reorder") }, onClick = {
                            editing = false
                            NexusVideoEditActivity.openSelection(activity,chosen,title,chosen.map{selected.getValue(it).locationId})
                        })
                        if (chosen.size >= 2) DropdownMenuItem(text = { Text("Review repeated segments") }, onClick = {
                            editing = false
                            NexusVideoEditActivity.openSelection(activity,chosen,title,chosen.map{selected.getValue(it).locationId}, automatic = true)
                        })
                    }
                }
            }
        }
    }
}

@Composable
internal fun AssemblyStatus(job: WorkInfo, onStop: () -> Unit,
                           onReview: ((List<String>, String, Boolean,List<Long>) -> Unit)? = null,
                           onRetry: ((NexusAssemblyRequest) -> Unit)? = null) {
    val app = LocalContext.current.applicationContext
    val pin = NexusEpisodeAssemblyWorker.requestPin(job.tags)
    val retained by key(job.id) { produceState<NexusAssemblyRequest?>(null, job.id) {
        if (pin != null) {
            try { value = runInterruptible(Dispatchers.IO) { NexusAssemblyRequests.read(app, pin) } }
            catch (e: CancellationException) { throw e }
            catch (_: Exception) { value = null }
        }
    } }
    val output = NexusAssemblyAdmission.output(job.state == WorkInfo.State.SUCCEEDED, pin,
        job.outputData.getString("order"), job.outputData.getString("original"))
    val data = job.progress
    val stage = data.getString("stage")
    val episode = data.getInt("episode", 0)
    val total = data.getInt("total", 0)
    val sampleSeconds = data.getLong("time_us", 0) / 1_000_000L
    val percent = data.getInt("percent", -1)
    val progress = when (job.state) {
        WorkInfo.State.SUCCEEDED -> if (output != null) "Assembly complete" else "Output receipt unavailable"
        WorkInfo.State.FAILED -> "Assembly needs attention"
        WorkInfo.State.CANCELLED -> "Assembly stopped"
        WorkInfo.State.RUNNING -> assemblyStageLabel(stage, episode, total)
        else -> if (stage in setOf("source_retry","source_cooldown")) assemblyStageLabel(stage,episode,total)
            else "Assembly queued"
    }
    Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.surfaceVariant) {
        Column(Modifier.fillMaxWidth().padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(progress, style = MaterialTheme.typography.titleMedium)
            retained?.let { selection ->
                Text("${selection.title} · ${selection.count} episodes", style = MaterialTheme.typography.bodyMedium)
                NexusEpisodeStrip(selection, if (job.state == WorkInfo.State.RUNNING &&
                    total == selection.count && stage !in setOf("saving", "verifying", "transcoding")) episode else 0)
            }
            if (!job.state.isFinished) {
                val retryAt = data.getLong("retry_at",0L)
                if(stage=="source_cooldown"&&retryAt>System.currentTimeMillis()){
                    val after=java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT,
                        java.text.DateFormat.SHORT).format(java.util.Date(retryAt))
                    Text("The saved episode order will retry after "+after,style=MaterialTheme.typography.bodySmall)
                }
                if (stage == "assembling" && total > 0) {
                    LinearProgressIndicator(progress = { ((episode - 1f) / total).coerceIn(0f,1f) },
                        modifier = Modifier.fillMaxWidth())
                    Text("${sampleSeconds / 60}m ${sampleSeconds % 60}s read from this episode",
                        style = MaterialTheme.typography.bodySmall)
                } else if (stage in setOf("checking_bytes","staging_bytes") && total > 0) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("${data.getLong("time_us",0)/1048576L} MiB "+if(stage=="checking_bytes")"hashed from this original" else "received from this original",
                        style=MaterialTheme.typography.bodySmall)
                } else if (stage == "verifying" && sampleSeconds > 0) {
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                    Text("${sampleSeconds/60}m ${sampleSeconds%60}s of output packets checked",style=MaterialTheme.typography.bodySmall)
                } else if (stage == "transcoding" && percent >= 0) {
                    LinearProgressIndicator(progress = { (percent / 100f).coerceIn(0f,1f) },
                        modifier = Modifier.fillMaxWidth())
                    Text("$percent% · originals retained; re-encoding compatible output",
                        style = MaterialTheme.typography.bodySmall)
                } else LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("You can leave this screen. Reopen Episode assembly to follow this job.",
                    style = MaterialTheme.typography.bodySmall)
                TextButton(onClick = onStop) { Text("Stop assembly") }
            }
            job.outputData.getString("problem")?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            val selectedLocations=job.outputData.getLongArray("source_locations")?.toList().orEmpty()
            val resolvedPin=job.outputData.getString("review_order")
            val legacyEpisodes=job.outputData.getStringArray("review_episodes")
            if(onReview!=null && (resolvedPin!=null || !legacyEpisodes.isNullOrEmpty())){
                // Reload exactly the checked sources, never resolve a failed
                // cloud review by count, title or an arbitrary same-SHA copy.
                val chosen=retained
                val review by key(job.id,resolvedPin,chosen){produceState<Pair<NexusAssemblyRequest,List<Boolean>>?>(null){
                    if(pin!=null && chosen==null)return@produceState
                    try {
                        value=runInterruptible(Dispatchers.IO){
                            val request=if(resolvedPin!=null){
                                require(pin==job.outputData.getString("order"))
                                NexusAssemblyRequests.read(app,resolvedPin).also{
                                    require(it.locations.isNotEmpty() && it.ids.isNotEmpty())
                                }
                            }else {
                                require(chosen==null || chosen.cloud.isEmpty())
                                NexusAssemblyRequest(job.outputData.getString("review_title").orEmpty(),
                                    requireNotNull(legacyEpisodes).toList(),locations=selectedLocations)
                            }
                            if(chosen!=null)NexusAssemblyAdmission.requireReview(chosen,request)
                            request to NexusTimelineDrafts.saved(app,request.ids).ifEmpty{listOf(true)}
                        }
                    }catch(e:CancellationException){throw e}
                    catch(_:Exception){value=null}
                }}
                val ready=review
                if(ready==null){
                    Text("Review requires the original episode order and locations. If unavailable, reopen the selection.")
                    if(onRetry!=null && chosen!=null && NexusAssemblyAdmission.sourceSelection(chosen))
                        TextButton(onClick={onRetry(chosen)}){Text("Retry same order")}
                }else ready.second.forEach{automatic->
                    val request=ready.first
                    TextButton(onClick={onReview(request.ids,request.title,automatic,request.locations)}){
                        Text(if(automatic)"Review timeline and tracks" else "Review manual edit and tracks")
                    }
                }
            } else if (onRetry != null && job.state in setOf(WorkInfo.State.CANCELLED, WorkInfo.State.FAILED)) {
                retained?.let { selection ->
                    if(NexusAssemblyAdmission.sourceSelection(selection)) {
                        Text("Verified stages can be reused. Unfinished encoding may restart.",
                            style = MaterialTheme.typography.bodySmall)
                        Button(onClick = { onRetry(selection) }) { Text("Retry same order") }
                    } else Text("This earlier order has no original-location receipt. Choose each original again below. The saved order is retained.",
                        style = MaterialTheme.typography.bodySmall)
                }
            }
            if(output==null)job.outputData.getString("publication")?.let { Text(it, style = MaterialTheme.typography.bodySmall) }
            if(output!=null)key(job.id,job.outputData){
                val activity=LocalContext.current as Activity
                var checkAgain by remember{mutableIntStateOf(0)}
                var checking by remember{mutableStateOf(true)}
                var issued by remember{mutableStateOf<Pair<NexusRegistry.Item,Boolean>?>(null)}
                LaunchedEffect(checkAgain){
                    checking=true
                    try{
                        issued=runInterruptible(Dispatchers.IO){
                            val result=NexusEpisodeOutput.resolve(NexusRegistry(app),job)
                            result to NexusMediaEditionUpload.available(app,result)
                        }
                    }catch(e:CancellationException){throw e}
                    catch(_:Exception){issued=null}
                    finally{checking=false}
                }
                val item=issued?.first
                val selected=retained
                val journal=job.outputData.getString("assembly_journal")
                when {
                    checking -> Text("Checking saved MP4…",style=MaterialTheme.typography.bodySmall)
                    item==null -> {
                        Text("This job can’t identify its saved MP4. Look in Library under the series title before assembling again.")
                        TextButton(onClick={checkAgain++}){Text("Check saved file again")}
                    }
                    else -> {
                        val currentPublication by produceState(job.outputData.getString("publication").orEmpty(),item.sha256,item.locationId){
                            while(true){
                                value=withContext(Dispatchers.IO){
                                    runCatching{
                                        if(NexusEpisodePublication.read(app,item)!=null)NexusEpisodePublication.status(app,item)
                                        else listOfNotNull(NexusCloudPublication.status(app,item),NexusEpisodeRetirement.status(app,item)).joinToString(" · ")
                                    }.getOrElse{value}
                                }
                                kotlinx.coroutines.delay(3000L)
                            }
                        }
                        if(currentPublication.isNotBlank())Text(currentPublication,style=MaterialTheme.typography.bodySmall)
                        if(job.outputData.getBoolean("retirement_requested",false)&&!job.outputData.getBoolean("retirement_admitted",false))
                            Text("Originals retained: exact incorporation or retirement evidence is not established.",style=MaterialTheme.typography.bodySmall)
                        if(selected!=null && journal!=null)
                            NexusEpisodeJoinPanel(journal,job.outputData.getBoolean("transcoded",false),item,selected,
                                selectedLocations,job.outputData.getString("join_binding"))
                        TextButton(onClick={
                            NexusFileOpen.open(activity,NexusLibraryProvider.uriForItem(activity,item),"video/mp4",item.displayName)
                        }) { Text("Open assembled video") }
                        if(issued?.second==true)TextButton(onClick={
                            NexusEpisodePublication.offer(activity,item)
                        }) { Text("Upload this MP4 to TeraBox") }
                    }
                }
            }
        }
    }
}

internal fun assemblyStageLabel(stage: String?, episode: Int, total: Int): String = when (stage) {
    "checking" -> "Checking episode $episode of $total"
    "checking_bytes" -> "Verifying episode $episode of $total"
    "staging_bytes" -> "Reading cloud episode $episode of $total"
    "source_retry" -> "Connection interrupted while reading episode $episode of $total; waiting to retry"
    "source_cooldown" -> "Waiting for TeraBox’s cooldown"
    "decoded_scene_scan" -> "Comparing decoded episode scenes ($episode/$total)"
    "decoded_scene_verify" -> "Verifying matching audio and frames ($episode/$total)"
    "edge_scan" -> "Checking opening and ending of episode $episode of $total"
    "boundaries" -> "Validating proposed cut in episode $episode of $total"
    "transcode_preparing" -> "Preparing episode $episode of $total for transcoding"
    "transcoding" -> "Transcoding combined timeline"
    "assembling" -> "Assembling episode $episode of $total"
    "verifying" -> "Verifying the completed output"
    "saving" -> "Saving the verified MP4"
    else -> "Preparing original episodes"
}
