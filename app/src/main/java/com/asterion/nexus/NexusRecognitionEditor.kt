package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.asterion.nexus.NexusRecognitionDrawing.Region
import com.asterion.nexus.NexusRecognitionDrawing.Tool
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.ByteArrayOutputStream
import java.nio.ByteBuffer
import kotlin.math.sqrt

/** Activity-local only. Retaining a draft through rotation does not retain
 * a grant or an inspection, nor continue a save interrupted by leaving. */
internal class NexusRecognitionForm : androidx.lifecycle.ViewModel() {
    val image = mutableStateOf<Uri?>(null)
    val sheet = mutableStateOf<Uri?>(null)
    val expected = mutableStateOf<Pair<String, String>?>(null)
    val choosing = mutableStateOf<String?>(null)
    val limits = mutableStateOf("")
    val storageMiB = mutableStateOf((NexusCreatorSpans.LEGACY_BYTES / (1L shl 20)).toString())
    val drawing = mutableStateOf<Drawing?>(null)
    val restored = mutableStateOf(false)

    class Drawing(val original: Uri, val source: String, val preview: Bitmap) {
        val observations = mutableStateOf(NexusRecognitionDrawing.Draft())
        val page = mutableIntStateOf(0)
        val choosingOutput = mutableStateOf<String?>(null)
        val measuredDepth = mutableStateOf(false)
    }

    companion object {
        private fun original(c: Context, uri: Uri, signal: CancellationSignal, collect: ByteArrayOutputStream?): String {
            require(NexusCreatorWriting.local(c, uri))
            return NexusBaselineDocuments.reading(c, uri, signal) { input ->
                NexusBaselineDocuments.copy(input, collect, NexusRecognitionIntake.IMAGE_LIMIT.toLong(), signal::throwIfCanceled).first
            }
        }

        /** Preview only after an explicit local read. The native learner will
         * receive the full original, never the displayed bitmap or a crop. */
        fun open(c: Context, uri: Uri, signal: CancellationSignal): Drawing {
            val bytes = ByteArrayOutputStream()
            val sha = original(c, uri, signal, bytes)
            signal.throwIfCanceled()
            val bitmap = ImageDecoder.decodeBitmap(ImageDecoder.createSource(ByteBuffer.wrap(bytes.toByteArray()))) { decoder, info, _ ->
                require(!info.isAnimated && info.mimeType in setOf("image/png", "image/jpeg", "image/webp"))
                val w = info.size.width
                val h = info.size.height
                require(w > 0 && h > 0 && w.toLong() * h <= (1L shl 24))
                val side = minOf(c.resources.displayMetrics.widthPixels, sqrt(NexusDecodeBudget.region().perDecodePixels.toDouble()).toInt())
                require(side >= 8)
                val scale = minOf(1.0, side.toDouble() / maxOf(w, h))
                decoder.allocator = ImageDecoder.ALLOCATOR_SOFTWARE
                decoder.setTargetSize((w * scale).toInt().coerceAtLeast(1), (h * scale).toInt().coerceAtLeast(1))
            }
            signal.throwIfCanceled()
            return Drawing(uri, sha, bitmap)
        }

        fun save(c: Context, drawing: Drawing, text: String, uri: Uri, previous: Uri?, signal: CancellationSignal): String {
            require(NexusCreatorWriting.local(c, uri))
            require(original(c, drawing.original, signal, null) == drawing.source)
            NexusRecognitionIntake.observations(drawing.source, NexusCorpusProtocol.utf8(text))
            NexusBaselineDocuments.export(c, uri, listOfNotNull(drawing.original, previous), text, signal)
            require(original(c, drawing.original, signal, null) == drawing.source)
            return NexusCorpusProtocol.digest(text)
        }

        fun savePrivate(c: Context, drawing: Drawing, text: String, signal: CancellationSignal): NexusAuthoredLearningOriginals.Saved {
            require(original(c, drawing.original, signal, null) == drawing.source)
            NexusRecognitionIntake.observations(drawing.source, NexusCorpusProtocol.utf8(text))
            // Explicit Save keeps read access to this selected original;
            // no picker result, annotation or locator is learning consent.
            NexusRetainedRead.retain(c, drawing.original)
            val saved = NexusAuthoredLearningOriginals.saveText(c, "E08", "observations", text, signal)
            require(original(c, drawing.original, signal, null) == drawing.source)
            return saved
        }
    }
}

@Composable
private fun RegionGrid(bitmap: Bitmap, region: Region, update: (Region) -> Unit) {
    var tool by remember { mutableStateOf(Tool.REGION) }
    Text("The grid shows the entire image stretched to the learner’s 8 × 8 mask coordinates. Mark only what you can see. Untouched cells stay unobserved.")
    for (pair in Tool.entries.chunked(2)) Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        pair.forEach { action ->
            FilterChip(selected = tool == action, onClick = { tool = action }, label = { Text(action.title) })
        }
    }
    Box(Modifier.fillMaxWidth().aspectRatio(1f)) {
        Image(bitmap.asImageBitmap(), "Selected original", Modifier.fillMaxSize(), contentScale = ContentScale.FillBounds)
        Column(Modifier.fillMaxSize()) {
            repeat(8) { y ->
                Row(Modifier.fillMaxWidth().weight(1f)) {
                    repeat(8) { x ->
                        val index = y * 8 + x
                        val (label, color, symbol) = when {
                            region.point == index -> Triple("visible point", Color(0x99EBC769), "◆")
                            region.cells[index] == 1 -> Triple("inside", Color(0x77098770), "+")
                            region.cells[index] == 0 -> Triple("outside", Color(0x7773264B), "−")
                            else -> Triple("unobserved", Color.Transparent, "")
                        }
                        Box(Modifier.weight(1f).fillMaxHeight().background(color)
                            .border(.5.dp, Color.White.copy(alpha = .7f))
                            .semantics { contentDescription = "Row " + (y + 1) + ", column " + (x + 1) + ", " + label }
                            .clickable(onClickLabel = tool.title) { update(region.mark(index, tool)) },
                            contentAlignment = Alignment.Center) {
                            if (symbol.isNotEmpty()) Text(symbol, color = Color.White, modifier = Modifier.background(Color.Black.copy(alpha = .5f)))
                        }
                    }
                }
            }
        }
    }
    Text("Inside " + region.cells.count { it == 1 } + " · outside " + region.cells.count { it == 0 } +
        " · unobserved " + region.cells.count { it == -1 })
    Text("Grid bounds: " + region.box().takeIf { it.isNotEmpty() }?.joinToString().orEmpty() +
        (region.point?.let { "\nVisible point: row " + (it / 8 + 1) + ", column " + (it % 8 + 1) } ?: "\nNo visible point yet."))
}

@Composable
private fun RegionControls(bitmap: Bitmap, region: Region, measuredDepth: Boolean, update: (Region) -> Unit) {
    RegionGrid(bitmap, region, update)
    Text("Mark at least one inside and one outside cell, then one visible point inside the region. The outside edge of your inside marks forms its box.")
    Text("Put similar regions in the same group across your lessons. These local groups do not assign an identity.")
    for (groups in (0..3).chunked(2)) Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (i in groups) FilterChip(selected = region.category == i, onClick = { update(region.copy(category = i)) },
            label = { Text("Group " + (i + 1)) })
    }
    Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        for (known in listOf(true, false)) FilterChip(selected = region.known == known,
            onClick = { update(region.copy(known = known)) }, label = { Text(if (known) "Known" else "Unknown") })
    }
    if (measuredDepth) {
        Text("Use recorded values, not guesses. A new measurement is needed when a mark changes. Leave this option off for an ordinary 2D lesson.")
        OutlinedTextField(region.variance, { update(region.copy(variance = it.take(32))) }, singleLine = true,
            label = { Text("Box edge variance") }, enabled = region.box().isNotEmpty())
        OutlinedTextField(region.depth, { update(region.copy(depth = it.take(32))) }, singleLine = true,
            label = { Text("Inverse depth") }, enabled = region.point != null)
        OutlinedTextField(region.depthVariance, { update(region.copy(depthVariance = it.take(32))) }, singleLine = true,
            label = { Text("Depth variance") }, enabled = region.point != null)
    }
}

@Composable
internal fun NexusRecognitionEditor(drawing: NexusRecognitionForm.Drawing, previous: Uri?,
                                    cancel: () -> Unit, saved: (Uri, String) -> Unit) {
    val app = LocalContext.current.applicationContext
    val lifecycle = LocalLifecycleOwner.current.lifecycle
    val scope = rememberCoroutineScope()
    val scroll = rememberScrollState()
    var page by drawing.page
    var observations by drawing.observations
    var pending by drawing.choosingOutput
    var signal by remember { mutableStateOf<CancellationSignal?>(null) }
    var problem by remember { mutableStateOf("") }
    var discarding by remember { mutableStateOf(false) }
    var review by remember { mutableStateOf<String?>(null) }
    var measuredDepth by drawing.measuredDepth
    var exportOptions by remember { mutableStateOf(false) }
    val idle = pending == null && signal == null
    DisposableEffect(lifecycle) {
        val observer = LifecycleEventObserver { _, event -> if (event == Lifecycle.Event.ON_STOP) signal?.cancel() }
        lifecycle.addObserver(observer)
        onDispose { lifecycle.removeObserver(observer); signal?.cancel() }
    }
    LaunchedEffect(page, review) { scroll.scrollTo(0) }
    val save = rememberLauncherForActivityResult(remember { NexusNewStudyDocument("application/json") }) { uri ->
        val text = pending
        pending = null
        if (text != null && signal == null) {
            if (uri == null) problem = "No local destination selected."
            else {
                val task = CancellationSignal()
                signal = task
                scope.launch {
                    try {
                        val digest = withContext(Dispatchers.IO) {
                            NexusRecognitionForm.save(app, drawing, text, uri, previous, task)
                        }
                        task.throwIfCanceled()
                        if (signal === task) saved(uri, digest)
                    } catch (cancelled: CancellationException) { task.cancel(); throw cancelled }
                    catch (_: Exception) {
                        problem = "The original or saved observations could not be verified. Check the original and choose a new empty local file. A partial file may remain."
                    } finally { if (signal === task) signal = null }
                }
            }
        }
    }
    fun saveHere(text: String) {
        if (!idle || review != text || !lifecycle.currentState.isAtLeast(Lifecycle.State.RESUMED)) return
        val task = CancellationSignal()
        signal = task
        problem = ""
        scope.launch {
            try {
                val document = withContext(Dispatchers.IO) { NexusRecognitionForm.savePrivate(app, drawing, text, task) }
                task.throwIfCanceled()
                if (signal === task && review == text) saved(document.uri, document.sha)
            } catch (cancelled: CancellationException) { task.cancel(); throw cancelled }
            catch (_: Exception) {
                problem = "Could not recheck the selected original and save its observations. Existing originals and saved observations remain unchanged."
            } finally { if (signal === task) signal = null }
        }
    }
    fun close() {
        when {
            !idle -> signal?.cancel()
            review != null -> review = null
            else -> discarding = true
        }
    }
    Dialog(onDismissRequest = ::close, properties = DialogProperties(usePlatformDefaultWidth = false, dismissOnClickOutside = false)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().imePadding().verticalScroll(scroll).padding(18.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)) {
                TextButton(onClick = ::close, enabled = pending == null) {
                    Text(if (signal != null) "Stop saving" else if (review != null) "Edit measurements" else "Close")
                }
                Text("Identification · observations", style = MaterialTheme.typography.titleLarge)
                val frozen = review
                if (frozen == null && idle) {
                    Text(if (measuredDepth) "Measured 3D observations" else "2D observations · depth and uncertainty stay unobserved")
                    TextButton(onClick = { measuredDepth = !measuredDepth; problem = "" }) {
                        Text(if (measuredDepth) "Use ordinary 2D observations" else "Include recorded depth measurements")
                    }
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                        listOf("Region 1", "Region 2", "Answers").forEachIndexed { index, title ->
                            FilterChip(selected = page == index, onClick = { page = index; problem = "" }, label = { Text(title) })
                        }
                    }
                    if (page < 2) key(page) {
                        RegionControls(drawing.preview, observations.regions[page], measuredDepth) { next ->
                            observations = observations.copy(regions = observations.regions.toMutableList().apply { set(page, next) })
                        }
                        Button(onClick = { page++ }) { Text(if (page == 0) "Second region" else "Record answers") }
                    } else {
                        Text("Use your own observations. Enter a direct answer, one conditional answer and a correction of a prior answer.")
                        NexusRecognitionDrawing.questions.forEachIndexed { i, (name, maximum) ->
                            val line = observations.text[i]
                            val bytes = NexusCorpusProtocol.utf8(line).size
                            OutlinedTextField(line, { value ->
                                if (value.length <= 256) observations = observations.copy(
                                    text = observations.text.toMutableList().apply { set(i, value) })
                            }, Modifier.fillMaxWidth(), singleLine = true, label = { Text(name) },
                                supportingText = { Text(bytes.toString() + " / " + maximum + " UTF-8 bytes") },
                                isError = bytes > maximum)
                        }
                        Button(onClick = {
                            try {
                                review = if (measuredDepth) NexusRecognitionDrawing.encode(drawing.source, observations)
                                    else NexusRecognitionDrawing.encode2d(drawing.source, observations)
                                problem = ""
                            } catch (failure: IllegalArgumentException) {
                                problem = failure.message?.takeIf { it.startsWith("Region ") || it.startsWith("Check ") ||
                                    it.startsWith("Enter ") || it.startsWith("Mark ") || it.startsWith("Answers ") }
                                    ?: "Check measured values and remove control characters."
                            } catch (_: Exception) { problem = "The observations could not be encoded." }
                        }) { Text("Review observations") }
                    }
                } else if (frozen != null) {
                    observations.regions.forEachIndexed { i, region ->
                        Text("Region " + (i + 1) + " · group " + (checkNotNull(region.category) + 1) + (if (region.known == true) " · known" else " · unknown"))
                        Text("Observed box and visible point retained from your marks.")
                        if (measuredDepth) {
                            Text("Box variance " + region.variance)
                            Text("Inverse depth " + region.depth + " · variance " + region.depthVariance)
                        }
                    }
                    Text("The inside marks must span each visible box. Only marked cells and one visible point per region are supervised." +
                        if (measuredDepth) " Recorded depth and variance are included." else " Depth and uncertainty are not supplied or learned in this lesson.")
                    Text("Saving retains read access to this exact selected picture and keeps your observations privately in Nexus, outside Library search, Suggestions and upload queues. Learning requires separate approval.")
                    Button(enabled = idle, onClick = { saveHere(frozen) }) { Text("Save observations in Nexus") }
                    TextButton(enabled = idle, onClick = { exportOptions = !exportOptions }) {
                        Text(if (exportOptions) "Hide export option" else "Export an observation sheet instead")
                    }
                    if (exportOptions) OutlinedButton(enabled = idle, onClick = {
                        pending = frozen
                        try { save.launch("Identification-observations.json") }
                        catch (_: Exception) { pending = null; problem = "The document picker is unavailable." }
                    }) { Text("Save as a new Device file") }
                }
                if (!idle) LinearProgressIndicator(Modifier.fillMaxWidth())
                if (problem.isNotBlank()) Text(problem, color = MaterialTheme.colorScheme.error)
            }
        }
    }
    if (discarding) AlertDialog(onDismissRequest = { discarding = false },
        title = { Text("Discard these unsaved marks?") },
        confirmButton = { TextButton(onClick = cancel) { Text("Discard") } },
        dismissButton = { TextButton(onClick = { discarding = false }) { Text("Keep editing") } })
}
