package com.asterion.nexus

import android.graphics.Bitmap
import android.os.CancellationSignal
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.asterion.nexus.NexusVisualLesson.Crop
import com.asterion.nexus.NexusVisualLessonSource.Preview
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.runInterruptible
import kotlin.math.roundToInt

/** Picture viewing, not a feature tensor. The whole-image locator comes from
 * the verified file preview; original-pixel mode decodes only one 1:1 window.
 * Panning never changes what a lesson uses until the owner selects a location. */
@Composable
internal fun NexusVisualOriginalPreview(source: Preview, crop: Crop?, enabled: Boolean,
                                        choose: (Crop) -> Unit, retained: Boolean = false,
                                        detailAction: String = "Use this location") {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    val fallback = IntOffset(source.width / 2, source.height / 2)
    val selected = crop?.let { IntOffset(it.x + it.width / 2, it.y + it.height / 2) } ?: fallback
    var focus by remember(source, selected) { mutableStateOf(selected) }
    var originalPixels by remember(source) { mutableStateOf(false) }
    var viewport by remember(source) { mutableStateOf(IntSize.Zero) }
    var retry by remember(source) { mutableIntStateOf(0) }
    var dragging by remember(source) { mutableStateOf(Offset.Zero) }

    Text("Original picture · ${source.width} × ${source.height}",
        style = MaterialTheme.typography.titleMedium)
    if (!originalPixels) {
        if (crop == null) {
            Image(remember(source) { source.thumbnail.asImageBitmap() }, "Whole original overview",
                Modifier.fillMaxWidth().height(228.dp).background(MaterialTheme.colorScheme.surfaceContainer),
                contentScale = ContentScale.Fit)
        } else NexusVisualLessonLocator(source, crop) { if (enabled) choose(it) }
        TextButton(enabled = enabled, onClick = { focus = selected; originalPixels = true }) {
            Text("Inspect original pixels")
        }
        return
    }

    val budget = remember(source, viewport, retry) { NexusDecodeBudget.region().perDecodePixels }
    val request = NexusVisualViewportWindow.at(source.width, source.height, viewport.width, viewport.height,
        focus.x, focus.y, budget)
    val stop = remember(source, request, retained, retry) { CancellationSignal() }
    DisposableEffect(stop) { onDispose { stop.cancel() } }
    var shown by remember(stop) { mutableStateOf<Bitmap?>(null) }
    var problem by remember(stop) { mutableStateOf<String?>(null) }
    LaunchedEffect(stop) {
        val window = request ?: return@LaunchedEffect
        var pending: Bitmap? = null
        try {
            // Let a continuous pan settle before rehashing and opening the
            // held original. No result from a cancelled window may appear.
            delay(110)
            runInterruptible(Dispatchers.IO) {
                pending = NexusVisualLessonSource.viewport(context, source, window, stop, retained)
            }
            stop.throwIfCanceled()
            shown = checkNotNull(pending)
            pending = null
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) {
            if (!stop.isCanceled) problem = "This exact detail couldn’t be read. Try again or return to the overview."
        } finally { pending?.recycle() }
    }

    fun move(dx: Int, dy: Int): Boolean {
        if (!enabled) return false
        val window = request ?: return false
        // Advance from the actual displayed region center, including
        // source-edge clamp, not from a continuing off-panel touch.
        val next = IntOffset(
            (window.left.toLong() + window.width / 2 + dx).coerceIn(0L, (source.width - 1).toLong()).toInt(),
            (window.top.toLong() + window.height / 2 + dy).coerceIn(0L, (source.height - 1).toLong()).toInt())
        val changed = NexusVisualViewportWindow.at(source.width, source.height, viewport.width, viewport.height,
            next.x, next.y, budget) != window
        if (changed) focus = next
        return changed
    }

    val colors = MaterialTheme.colorScheme
    val pan by rememberUpdatedState<(Int, Int) -> Boolean>(::move)
    val image = remember(shown) { shown?.asImageBitmap() }
    Canvas(Modifier.fillMaxWidth().height(228.dp).background(colors.surfaceContainer)
        .clipToBounds().onSizeChanged { viewport = it }
        .semantics {
            contentDescription = "Original pixels"
            customActions = listOf(
                CustomAccessibilityAction("Pan left") { move(-(request?.width ?: 1) / 2, 0) },
                CustomAccessibilityAction("Pan right") { move((request?.width ?: 1) / 2, 0) },
                CustomAccessibilityAction("Pan up") { move(0, -(request?.height ?: 1) / 2) },
                CustomAccessibilityAction("Pan down") { move(0, (request?.height ?: 1) / 2) })
        }.onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) false
            else when (event.key) {
                Key.DirectionLeft -> move(-(request?.width ?: 1) / 2, 0)
                Key.DirectionRight -> move((request?.width ?: 1) / 2, 0)
                Key.DirectionUp -> move(0, -(request?.height ?: 1) / 2)
                Key.DirectionDown -> move(0, (request?.height ?: 1) / 2)
                else -> false
            }
        }.focusable(enabled).pointerInput(source, enabled) {
            if (enabled) {
                detectDragGestures(onDragStart = { dragging = Offset.Zero },
                    onDragEnd = {
                        pan(-dragging.x.roundToInt(), -dragging.y.roundToInt())
                        dragging = Offset.Zero
                    }, onDragCancel = { dragging = Offset.Zero }) { change, amount ->
                    change.consume()
                    dragging += amount
                }
            }
        }) {
        image?.let {
            drawImage(it, topLeft = Offset((((size.width - it.width) / 2) + dragging.x).roundToInt().toFloat(),
                (((size.height - it.height) / 2) + dragging.y).roundToInt().toFloat()))
        }
    }
    when {
        problem != null -> {
            Text(checkNotNull(problem), color = colors.error)
            TextButton(enabled = enabled, onClick = { retry++ }) { Text("Retry detail") }
        }
        request == null && viewport != IntSize.Zero -> Text("Not enough working memory for this detail.")
        shown == null -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Opening the original detail…")
        }
        else -> checkNotNull(request).let { window ->
            Text("1:1 · ${window.width} × ${window.height} source pixels. Drag to move around the picture.",
                style = MaterialTheme.typography.bodySmall)
        }
    }
    Row {
        TextButton(enabled = enabled, onClick = { originalPixels = false }) { Text("Picture overview") }
        if (crop != null && request != null && shown != null) {
            TextButton(enabled = enabled, onClick = {
                choose(source.centered(request.left + request.width / 2, request.top + request.height / 2))
            }) { Text(detailAction) }
        }
    }
}

/** Reopen a saved lesson's source as the exact recipe-bound original.
 * Never revive access or display the edited lattice as a substitute. */
@Composable
internal fun NexusVisualRetainedOriginal(recipe: NexusVisualLesson.Recipe, current: Preview?,
                                          retained: Boolean, enabled: Boolean) {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    var open by remember(recipe, retained) { mutableStateOf(false) }
    var failure by remember(recipe, retained, open) { mutableStateOf(false) }
    TextButton(enabled = enabled, onClick = { open = !open }) {
        val label = if (recipe.light != null) "palette original" else "original picture"
        Text((if (open) "Hide " else "Show ") + label)
    }
    if (!open) return
    val reusable = current?.takeIf { it.uri.toString() == recipe.reference && it.sha == recipe.original }
    val stop = remember(recipe, retained) { CancellationSignal() }
    DisposableEffect(stop) { onDispose { stop.cancel() } }
    var reopened by remember(stop) { mutableStateOf<Preview?>(null) }
    LaunchedEffect(stop, reusable) {
        // A saved approval always reopens the currently authorized bytes,
        // even when a thumbnail still exists from before signing.
        if (reusable != null && !retained) return@LaunchedEffect
        var pending: Preview? = null
        try {
            runInterruptible(Dispatchers.IO) {
                pending = NexusVisualLessonSource.preview(context, android.net.Uri.parse(recipe.reference),
                    recipe.profile.code, stop, fixed = recipe.crop, retained = retained)
            }
            stop.throwIfCanceled()
            val exact = checkNotNull(pending)
            if (exact.sha != recipe.original) throw NexusVisualLesson.Problem("Original changed")
            reopened = exact
            pending = null
        } catch (cancelled: CancellationException) { throw cancelled }
        catch (_: Exception) { if (!stop.isCanceled) failure = true }
        finally { pending?.thumbnail?.recycle() }
    }
    val preview = reopened ?: reusable.takeUnless { retained }
    if (preview != null) NexusVisualOriginalPreview(preview, null, enabled, {}, retained)
    else if (failure) Text("The exact original is no longer available. Restore it, then reopen this detail.",
        color = MaterialTheme.colorScheme.error)
    else LinearProgressIndicator(Modifier.fillMaxWidth())
}
