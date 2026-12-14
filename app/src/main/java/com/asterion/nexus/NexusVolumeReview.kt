package com.asterion.nexus

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.azrael.pixivdumpsync.Mp4Candidate
import com.azrael.pixivdumpsync.Mp4Follow
import com.azrael.pixivdumpsync.Mp4OrderedCandidate
import com.azrael.pixivdumpsync.Mp4SeriesStore
import com.azrael.pixivdumpsync.Mp4SourcePage
import com.azrael.pixivdumpsync.Mp4VolumeDispatcher
import com.azrael.pixivdumpsync.Mp4VolumeLink
import com.azrael.pixivdumpsync.RounderInventoryIndex
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class VolumeSnapshot(
    val work: Mp4Follow, val number: Int, val latest: Int, val link: Mp4VolumeLink?,
    val hint: Boolean, val sources: Mp4SourcePage, val queued: Boolean
)

private sealed interface VolumeDecision {
    data class Match(val choice: NexusBookChoice) : VolumeDecision
    data class Retry(val source: Mp4OrderedCandidate) : VolumeDecision
    data object Unlink : VolumeDecision
    data object Order : VolumeDecision
}

@Composable
internal fun NexusVolumeReview(id: Long, close: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var number by rememberSaveable(id) { mutableIntStateOf(0) }
    var boundary by rememberSaveable(id) { mutableLongStateOf(0L) }
    var text by remember(id) { mutableStateOf("") }
    var revision by remember { mutableIntStateOf(0) }
    var page by remember { mutableStateOf<VolumeSnapshot?>(null) }
    var picking by remember { mutableStateOf(false) }
    var decision by remember { mutableStateOf<VolumeDecision?>(null) }
    var busy by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    fun jump(value: Int, sourceBoundary: Long = 0L) {
        number = value; boundary = sourceBoundary; message = ""; page = null; revision++
    }
    LaunchedEffect(id, revision) {
        val requested = number
        val from = boundary
        try {
            val result = withContext(Dispatchers.IO) {
                Mp4SeriesStore(app).use { db ->
                    val work = db.find(id) ?: error("Series no longer followed")
                    val chosen = requested.takeIf { it in 1..999 } ?: work.firstVolume
                    VolumeSnapshot(work, chosen, db.lastNumber(work), Mp4VolumeLink.find(db.readableDatabase, work, chosen),
                        RounderInventoryIndex.hasLegacyHint(app, work.name, chosen, work.type),
                        db.volumePage(work, chosen, from), db.queued(work, chosen))
                }
            }
            page = result; number = result.number; text = result.number.toString()
        } catch (cancel: CancellationException) { throw cancel }
        catch (_: Exception) { message = "This volume couldn’t be opened. Refresh the series." }
    }
    val row = page
    if (row != null && picking) {
        NexusBookPicker(row.work.type, row.work.name, onClose = { picking = false }) {
            decision = VolumeDecision.Match(it); picking = false
        }
        return
    }
    val action = decision
    if (row != null && action != null) {
        val title = when (action) {
            is VolumeDecision.Match -> if (row.link == null) "Link existing volume?" else "Replace this volume link?"
            is VolumeDecision.Retry -> "Retry this volume?"
            VolumeDecision.Unlink -> "Remove the volume link?"
            VolumeDecision.Order -> "Check all volumes in order?"
        }
        AlertDialog(onDismissRequest = { decision = null }, title = { Text(title) },
            text = {
                LazyColumn(Modifier.heightIn(max = 340.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    item { Text(row.work.family + " · " + row.work.name + " · " + row.work.type) }
                    if (action != VolumeDecision.Order) item { Text("Volume " + row.number) }
                    when (action) {
                        is VolumeDecision.Match -> {
                            val book = action.choice
                            row.link?.let { previous -> item { Text("Current: " + previous.book.title) } }
                            item { Text(book.title + "\n" + (book.remote?.let { "TeraBox · " + it.path } ?: "On device")) }
                            item { Text("SHA-256 " + book.sha) }
                            item { Text("Nexus reads this archive to verify it. The series skips this volume only while this copy can be verified. No transfer starts now.") }
                        }
                        is VolumeDecision.Retry -> item { Text(action.source.title +
                            "\nCheck the previous transfer first. If missing, request the original again without deleting an existing copy.") }
                        VolumeDecision.Unlink -> item { Text("Keep " + row.link?.book?.title +
                            " in the Library. Future authorized syncs may request this volume again.") }
                        VolumeDecision.Order -> item { Text("Recheck existing copies from volume " + row.work.firstVolume +
                            ". Sync or an approved backfill may continue with the next missing volume. This won’t turn sync on.") }
                    }
                }
            },
            confirmButton = { TextButton(enabled = !busy, onClick = {
                if (busy) return@TextButton
                busy = true; decision = null; message = ""
                scope.launch {
                    try {
                        message = withContext(Dispatchers.IO) {
                            when (action) {
                                is VolumeDecision.Match -> {
                                    Mp4VolumeDispatcher.changeMatch(app, row.work, row.number, row.link, action.choice)
                                    "Verified and linked. The Library original is unchanged."
                                }
                                is VolumeDecision.Retry -> {
                                    val hit = Mp4Candidate(action.source.url, id, action.source.title, row.number, row.work.type, action.source.state)
                                    if (Mp4VolumeDispatcher.retry(app, row.work, hit)) "Retry reviewed. Check the updated status."
                                    else "Check the existing download and refresh the series first."
                                }
                                VolumeDecision.Unlink -> {
                                    Mp4VolumeDispatcher.changeMatch(app, row.work, row.number, row.link, null)
                                    "Link removed. No file was deleted."
                                }
                                VolumeDecision.Order -> {
                                    Mp4VolumeDispatcher.checkOrder(app, row.work)
                                    "Order checked. See current series and transfer status."
                                }
                            }
                        }
                    } catch (cancel: CancellationException) { throw cancel }
                    catch (_: Exception) { message = "Couldn’t complete that change. Check the transfer, account and exact edition, then refresh." }
                    finally { busy = false; page = null; revision++ }
                }
            }) { Text(when (action) {
                is VolumeDecision.Match -> "Verify & link"
                is VolumeDecision.Retry -> "Retry"
                VolumeDecision.Unlink -> "Remove link"
                VolumeDecision.Order -> "Check order"
            }) } },
            dismissButton = { TextButton(onClick = { decision = null }) { Text("Cancel") } })
        return
    }

    AlertDialog(onDismissRequest = { if (!busy) close() }, title = { Text("Volume matches") },
        text = {
            Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                if (message.isNotBlank()) Text(message)
                if (busy || row == null && message.isBlank()) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (row != null) {
                    val work = row.work
                    val selected = text.toIntOrNull()
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        OutlinedTextField(text, { value -> if (value.length <= 3 && value.all { it in '0'..'9' }) text = value },
                            enabled = !busy, singleLine = true, modifier = Modifier.weight(1f),
                            keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number), label = { Text("Volume") })
                        TextButton(enabled = !busy && selected != null && selected in 1..999, onClick = { jump(requireNotNull(selected)) }) { Text("Go") }
                    }
                    key(row.number, revision) {
                        LazyColumn(Modifier.weight(1f, fill = false), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            item {
                                Text(work.name + " · " + work.type + " · volume " + row.number, style = MaterialTheme.typography.titleMedium)
                                Text("Starts at " + work.firstVolume + if (row.latest > 0) " · latest found " + row.latest else " · no numbered releases yet")
                                work.error?.let { Text(it.take(180), color = MaterialTheme.colorScheme.error) }
                            }
                            item {
                                Row {
                                    TextButton(enabled = !busy && row.number > 1, onClick = { jump(row.number - 1) }) { Text("Previous") }
                                    TextButton(enabled = !busy && row.number < 999, onClick = { jump(row.number + 1) }) { Text("Next") }
                                }
                            }
                            row.link?.let { previous ->
                                item {
                                    Text("Linked · " + previous.book.title)
                                    Text((previous.book.remote?.let { "TeraBox" } ?: "Device") + " · " + previous.book.sha.take(12))
                                    TextButton(enabled = !busy, onClick = { decision = VolumeDecision.Unlink }) { Text("Remove link") }
                                }
                            }
                            if (row.hint) item { Text("Rounder listed this volume. A listing alone never skips a download.") }
                            item {
                                TextButton(enabled = !busy && selected == row.number && !row.queued,
                                    onClick = { picking = true }) { Text(if (row.link == null) "Link a Library copy" else "Choose a different copy") }
                                TextButton(enabled = !busy, onClick = { decision = VolumeDecision.Order }) { Text("Check series order") }
                            }
                            if (row.sources.rows.isEmpty()) item { Text("No source links for this number.") }
                            row.sources.previous?.let { previous ->
                                item {
                                    TextButton(enabled = !busy && selected == row.number, onClick = { jump(row.number, previous) }) {
                                        Text("Earlier source links")
                                    }
                                }
                            }
                            items(row.sources.rows, key = { it.rowId }) { source ->
                                Column {
                                    Text(source.title)
                                    Text(when (source.state) {
                                        "PRESENT" -> "Recorded · checked again before advancing"
                                        "QUEUED" -> "In Downloads"
                                        "FAILED" -> "Needs review"
                                        "REVIEW" -> "Not queued"
                                        else -> "Waiting"
                                    }, style = MaterialTheme.typography.bodySmall)
                                    if (source.state == "FAILED" && row.link == null)
                                        TextButton(enabled = !busy && selected == row.number, onClick = { decision = VolumeDecision.Retry(source) }) { Text("Retry") }
                                }
                            }
                            row.sources.next?.let { next ->
                                item {
                                    TextButton(enabled = !busy && selected == row.number, onClick = { jump(row.number, next) }) {
                                        Text("More source links")
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }, confirmButton = { TextButton(enabled = !busy, onClick = close) { Text("Close") } },
        dismissButton = { TextButton(enabled = !busy, onClick = { jump(number, boundary) }) { Text("Refresh") } })
}
