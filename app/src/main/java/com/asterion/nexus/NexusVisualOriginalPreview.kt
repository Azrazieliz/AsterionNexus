package com.asterion.nexus

import android.graphics.Bitmap
import android.os.CancellationSignal
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.*
import androidx.compose.material3.Button
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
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
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.ui.window.SecureFlagPolicy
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
    val fallback = IntOffset(source.width / 2, source.height / 2)
    val selected = crop?.let { IntOffset(it.x + it.width / 2, it.y + it.height / 2) } ?: fallback
    var focus by remember(source, selected) { mutableStateOf(selected) }
    var viewingDetail by remember(source) { mutableStateOf(false) }

    Text("Original picture · ${source.width} × ${source.height}",
        style = MaterialTheme.typography.titleMedium)
    TextButton(enabled = enabled, onClick = { viewingDetail = true }) { Text("View actual size") }
    // Overview remains an ordinary part of the scrollable lesson. Only
    // the separate picture window takes over one-finger drag gestures.
    if (crop == null) {
        Image(remember(source) { source.thumbnail.asImageBitmap() }, "Whole original overview",
            Modifier.fillMaxWidth().height(228.dp).background(MaterialTheme.colorScheme.surfaceContainer),
            contentScale = ContentScale.Fit)
    } else NexusVisualLessonLocator(source, crop) { if (enabled) choose(it) }
    if (!viewingDetail) return

    val dismiss = { viewingDetail = false }
    Dialog(onDismissRequest = dismiss, properties = DialogProperties(usePlatformDefaultWidth = false,
        dismissOnClickOutside = false, securePolicy = SecureFlagPolicy.SecureOn)) {
        Surface(Modifier.fillMaxSize()) {
            Column(Modifier.fillMaxSize().safeDrawingPadding().padding(horizontal = 16.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Text("Actual size", Modifier.weight(1f), style = MaterialTheme.typography.titleLarge)
                    TextButton(onClick = dismiss) { Text("Back to overview") }
                }
                NexusVisualOriginalDetail(source, focus, enabled, retained,
                    panel = Modifier.weight(1f).fillMaxWidth(), detailAction = detailAction, onFocus = { focus = it },
                    applyCrop = crop?.let {
                        { location: Crop ->
                            choose(location)
                            dismiss()
                        }
                    })
            }
        }
    }
}

@Composable
private fun NexusVisualOriginalDetail(source: Preview, focus: IntOffset, enabled: Boolean,
                                      retained: Boolean, panel: Modifier, detailAction: String,
                                      onFocus: (IntOffset) -> Unit, applyCrop: ((Crop) -> Unit)?) {
    val context = androidx.compose.ui.platform.LocalContext.current.applicationContext
    var viewport by remember(source) { mutableStateOf(IntSize.Zero) }
    var retry by remember(source) { mutableIntStateOf(0) }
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
            if (!stop.isCanceled) problem = "This detail couldn’t be read."
        } catch (_: OutOfMemoryError) {
            if (!stop.isCanceled) problem = "Not enough working memory for this detail."
        } finally { pending?.recycle() }
    }

    val shownRequest = request.takeIf { shown != null }
    val canPan = enabled && shownRequest != null &&
        (shownRequest.width < source.width || shownRequest.height < source.height)
    fun possible(dx: Int, dy: Int): NexusVisualViewportWindow? = shownRequest?.takeIf { enabled }
        ?.let { window -> window.panBy(source.width, source.height, dx, dy).takeUnless { it == window } }

    fun move(dx: Int, dy: Int): Boolean {
        val next = possible(dx, dy) ?: return false
        onFocus(IntOffset(next.left + next.width / 2, next.top + next.height / 2))
        return true
    }

    val stepX = ((shownRequest?.width ?: 0) / 2).coerceAtLeast(1)
    val stepY = ((shownRequest?.height ?: 0) / 2).coerceAtLeast(1)
    val directions = listOf(
        Triple("Pan left", -stepX, 0), Triple("Pan right", stepX, 0),
        Triple("Pan up", 0, -stepY), Triple("Pan down", 0, stepY))
    val colors = MaterialTheme.colorScheme
    val pan by rememberUpdatedState<(Int, Int) -> Boolean>(::move)
    val dragTranslation by rememberUpdatedState<(Offset) -> Offset>({ distance ->
        // The drag preview must not move away from a real image edge.
        // Leave part of the exact prior tile visible until release opens
        // the adjacent tile; never stretch or invent the missing pixels.
        val w = shownRequest
        val shifted = w?.let {
            it.panBy(source.width, source.height,
                -distance.x.roundToInt().coerceIn(-stepX, stepX),
                -distance.y.roundToInt().coerceIn(-stepY, stepY))
        }
        if (w == null || shifted == null) Offset.Zero
        else Offset((w.left - shifted.left).toFloat(), (w.top - shifted.top).toFloat())
    })
    var displacement by remember(stop) { mutableStateOf(Offset.Zero) }
    val image = remember(shown) { shown?.asImageBitmap() }
    Canvas(panel.background(colors.surfaceContainer)
        .clipToBounds().onSizeChanged { viewport = it }
        .semantics {
            contentDescription = "Original picture at actual size"
            customActions = directions.mapNotNull { (label, dx, dy) ->
                if (possible(dx, dy) == null) null else CustomAccessibilityAction(label) { move(dx, dy) }
            }
        }.onPreviewKeyEvent { event ->
            if (event.type != KeyEventType.KeyDown) false
            else when (event.key) {
                Key.DirectionLeft -> move(-stepX, 0)
                Key.DirectionRight -> move(stepX, 0)
                Key.DirectionUp -> move(0, -stepY)
                Key.DirectionDown -> move(0, stepY)
                else -> false
            }
        }.focusable(enabled).pointerInput(source, canPan) {
            if (canPan) {
                var drag = Offset.Zero
                detectDragGestures(onDragStart = { drag = Offset.Zero; displacement = Offset.Zero },
                    onDragEnd = {
                        pan(-displacement.x.roundToInt(), -displacement.y.roundToInt())
                        displacement = Offset.Zero
                    }, onDragCancel = { displacement = Offset.Zero }) { change, amount ->
                    change.consume()
                    drag += amount
                    displacement = dragTranslation(drag)
                }
            }
        }) {
        image?.let {
            drawImage(it, topLeft = Offset((((size.width - it.width) / 2) + displacement.x).roundToInt().toFloat(),
                (((size.height - it.height) / 2) + displacement.y).roundToInt().toFloat()))
        }
    }

    val status = Modifier.semantics { liveRegion = LiveRegionMode.Polite }
    when {
        problem != null -> Row(verticalAlignment = Alignment.CenterVertically) {
            Text(checkNotNull(problem), status.weight(1f), style = MaterialTheme.typography.bodySmall, color = colors.error)
            TextButton(enabled = enabled, onClick = { retry++ }) { Text("Try again") }
        }
        request == null && viewport != IntSize.Zero ->
            Text("Not enough working memory for this detail.", status, style = MaterialTheme.typography.bodySmall)
        shown == null -> {
            LinearProgressIndicator(Modifier.fillMaxWidth())
            Text("Opening original picture…", style = MaterialTheme.typography.bodySmall)
        }
        else -> Text(if (canPan) "Drag to move around the picture." else "Shown at actual size.",
            style = MaterialTheme.typography.bodySmall)
    }
    if (applyCrop != null) {
        val window = shownRequest
        Button(enabled = enabled && window != null, onClick = {
            if (window != null)
                applyCrop(source.centered(window.left + window.width / 2, window.top + window.height / 2))
        }, modifier = Modifier.fillMaxWidth()) { Text(detailAction) }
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
