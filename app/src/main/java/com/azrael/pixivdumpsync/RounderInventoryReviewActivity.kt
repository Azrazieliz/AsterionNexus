package com.azrael.pixivdumpsync

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.os.CancellationSignal
import android.os.ParcelFileDescriptor
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.asterion.nexus.NexusSkin
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

class RounderInventoryReviewActivity : ComponentActivity() {
    companion object {
        fun open(activity: Activity) = activity.startActivity(Intent(activity, RounderInventoryReviewActivity::class.java))
        fun volumes(activity: Activity, id: Long) = activity.startActivity(
            Intent(activity, RounderInventoryReviewActivity::class.java).putExtra("series", id))
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val series = intent.getLongExtra("series", 0L)
        setContent {
            NexusSkin {
                if (series > 0L) com.asterion.nexus.NexusVolumeReview(series) { finish() }
                else InventoryReview { finish() }
            }
        }
    }
}

@Composable
private fun InventoryReview(close: () -> Unit) {
    val app = LocalContext.current.applicationContext
    val scope = rememberCoroutineScope()
    var state by remember { mutableStateOf<RounderInventoryIndex.View?>(null) }
    var revision by remember { mutableIntStateOf(0) }
    var importing by remember { mutableStateOf<CancellationSignal?>(null) }
    var committing by remember { mutableStateOf(false) }
    var message by remember { mutableStateOf("") }

    DisposableEffect(Unit) { onDispose { importing?.cancel() } }
    LaunchedEffect(revision) {
        try { state = withContext(Dispatchers.IO) { RounderInventoryIndex.status(app) } }
        catch (e: CancellationException) { throw e }
        catch (_: Exception) { message = "Inventory review unavailable. Refresh to try again." }
    }

    fun decide(shown: RounderInventoryIndex.View, replace: Boolean) {
        if (committing || importing != null) return
        committing = true
        scope.launch {
            try {
                withContext(Dispatchers.IO) { RounderInventoryIndex.decide(app, shown, replace) }
                message = if (replace) "Updated the review hints. No books were linked or skipped."
                    else "Kept the existing hints."
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) { message = "The selection changed or there wasn’t enough space. Check the current counts." }
            finally { state = null; committing = false; revision++ }
        }
    }

    val pick = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri == null) return@rememberLauncherForActivityResult
        if (uri.scheme != "content" || uri.authority.isNullOrBlank() || importing != null || committing) {
            message = "Choose a single readable JSON document."
            return@rememberLauncherForActivityResult
        }
        val signal = CancellationSignal()
        importing = signal; message = ""
        scope.launch {
            try {
                withContext(Dispatchers.IO) {
                    val fd = app.contentResolver.openFileDescriptor(uri, "r", signal) ?: error("Missing inventory")
                    ParcelFileDescriptor.AutoCloseInputStream(fd).use {
                        RounderInventoryIndex.prepare(app, it, signal)
                    }
                }
            } catch (e: CancellationException) { throw e }
            catch (_: Exception) {
                message = if (signal.isCanceled) "Stopped. Active hints weren’t changed."
                    else "Review failed. Check storage and choose a Rounder v1 inventory with confirmed EPUB or comic rows."
            } finally { importing = null; state = null; revision++ }
        }
    }

    Column(Modifier.fillMaxSize().windowInsetsPadding(WindowInsets.safeDrawing).verticalScroll(rememberScrollState())
        .padding(20.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
        Text("BOOKS    /    ROUNDER", style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
        Text("Volume hints", style = MaterialTheme.typography.headlineMedium)
        Text("A Rounder inventory can help you spot a volume you might own. It never skips a download. Match an exact Library copy under the series to do that.")
        val shown = state
        val active = importing
        if (message.isNotBlank()) Text(message, color = MaterialTheme.colorScheme.primary)
        when {
            active != null -> {
                LinearProgressIndicator(Modifier.fillMaxWidth())
                Text("Checking the selected inventory")
                OutlinedButton(onClick = { active.cancel() }) { Text("Stop reading") }
            }
            committing || (shown == null && message.isEmpty()) -> CircularProgressIndicator()
            shown == null -> OutlinedButton(onClick = { message = ""; revision++ }) { Text("Refresh") }
            else -> {
                Text(shown.active.toString() + " current volume hints", style = MaterialTheme.typography.titleMedium)
                val review = shown.review
                if (review == null) {
                    Text("Review a JSON inventory, not reader bookmarks. No account access or write permission is requested.")
                    Button(onClick = { pick.launch(arrayOf("application/json", "text/json")) }) { Text("Choose inventory") }
                } else {
                    Card(Modifier.fillMaxWidth()) {
                        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            Text("Ready to review", style = MaterialTheme.typography.titleLarge)
                            Text(DateFormat.getDateTimeInstance().format(Date(review.created)))
                            Text(review.distinct.toString() + " different volume hints")
                            Text(review.seen.toString() + " rows · " + (review.seen - review.eligible) +
                                " not eligible · " + (review.eligible - review.distinct) + " repeated")
                        }
                    }
                    Text("Only the series, volume and format are kept. Applying this snapshot replaces the previous list, not your books or existing matches.")
                    Button(onClick = { decide(shown, true) }) {
                        Text(if (shown.active > 0) "Replace previous hints" else "Use these hints")
                    }
                    OutlinedButton(onClick = { decide(shown, false) }) { Text("Discard this review") }
                }
            }
        }
        TextButton(enabled = !committing, onClick = close) { Text(if (active == null) "Back" else "Stop and go back") }
    }
}
