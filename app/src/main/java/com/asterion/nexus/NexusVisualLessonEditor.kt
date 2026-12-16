package com.asterion.nexus

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawWithContent
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.asterion.nexus.NexusVisualLesson.Crop
import com.asterion.nexus.NexusVisualLessonSource.Preview
import kotlin.math.roundToInt

/** The thumbnail only locates the chosen detail. Map the touch in the
 * same letterbox used for drawing, not in the entire composable. */
private class Placement(val size: IntSize, val source: Preview) {
    private val scale = minOf(size.width.toFloat() / source.width, size.height.toFloat() / source.height)
    val extent = IntSize((source.width * scale).roundToInt().coerceAtLeast(1),
        (source.height * scale).roundToInt().coerceAtLeast(1))
    val origin = IntOffset((size.width - extent.width) / 2, (size.height - extent.height) / 2)
    fun crop(at: Offset): Crop? {
        val x = (at.x - origin.x) / extent.width
        val y = (at.y - origin.y) / extent.height
        if (x !in 0f..1f || y !in 0f..1f) return null
        return source.centered((x * source.width).toInt(), (y * source.height).toInt())
    }
}

@Composable
internal fun NexusVisualLessonLocator(source: Preview, crop: Crop, choose: (Crop) -> Unit) {
    val thumbnail = remember(source) { source.thumbnail.asImageBitmap() }
    val accent = MaterialTheme.colorScheme.primary
    val latest by rememberUpdatedState(choose)
    Canvas(Modifier.fillMaxWidth().height(228.dp).padding(3.dp)
        .background(MaterialTheme.colorScheme.surfaceContainer)
        .semantics {
            contentDescription = "Choose an area of the picture"
            stateDescription = "Detail starts at column " + (crop.x + 1) + ", row " + (crop.y + 1)
            fun move(dx: Int, dy: Int): Boolean {
                val area = source.centered(crop.x + crop.width / 2 + dx, crop.y + crop.height / 2 + dy)
                if (area == crop) return false
                latest(area)
                return true
            }
            customActions = listOf(
                CustomAccessibilityAction("Move left") { move(-crop.width, 0) },
                CustomAccessibilityAction("Move right") { move(crop.width, 0) },
                CustomAccessibilityAction("Move up") { move(0, -crop.height) },
                CustomAccessibilityAction("Move down") { move(0, crop.height) },
                CustomAccessibilityAction("Move to center") {
                    latest(source.centered(source.width / 2, source.height / 2))
                    true
                },
                CustomAccessibilityAction("Move to top left") { latest(source.centered(0, 0)); true },
                CustomAccessibilityAction("Move to bottom right") { latest(source.centered(source.width, source.height)); true })
        }.pointerInput(source) {
            detectTapGestures { point -> Placement(size, source).crop(point)?.let(latest) }
        }) {
        val lay = Placement(IntSize(size.width.roundToInt(), size.height.roundToInt()), source)
        drawImage(image = thumbnail, dstOffset = lay.origin, dstSize = lay.extent)
        val x = lay.extent.width.toFloat() / source.width
        val y = lay.extent.height.toFloat() / source.height
        val left = Offset(lay.origin.x + crop.x * x, lay.origin.y + crop.y * y)
        val box = Size(crop.width * x, crop.height * y)
        drawRect(Color.Black.copy(alpha = .8f), left, box, style = Stroke(4.dp.toPx()))
        drawRect(accent, left, box, style = Stroke(2.dp.toPx()))
    }
}

@Composable
internal fun NexusVisualLessonPixels(crop: Crop, pixels: IntArray, label: String, modifier: Modifier = Modifier,
                                     point: Int? = null, select: ((Int) -> Unit)? = null) {
    val image = remember(pixels, crop) {
        Bitmap.createBitmap(pixels, crop.width, crop.height, Bitmap.Config.ARGB_8888).asImageBitmap()
    }
    val callback by rememberUpdatedState(select)
    val accent = MaterialTheme.colorScheme.primary
    var cursor by remember(crop) { mutableIntStateOf(crop.height / 2 * crop.width + crop.width / 2) }
    var moving by remember(crop) { mutableStateOf(false) }
    fun move(x: Int, y: Int): Boolean {
        val next = crop.move(cursor, x, y)
        if (next == cursor) return false
        cursor = next
        moving = true
        return true
    }
    fun mark(): Boolean {
        val choose = callback ?: return false
        choose(cursor)
        return true
    }
    val touch = if (select == null) Modifier else Modifier.semantics {
        role = Role.Button
        val argb = pixels[cursor]
        stateDescription = "Column " + (cursor % crop.width + 1) + " of " + crop.width +
            ", row " + (cursor / crop.width + 1) + " of " + crop.height +
            ". Red " + (argb ushr 16 and 255) + ", green " + (argb ushr 8 and 255) +
            ", blue " + (argb and 255) + ", opacity " + (argb ushr 24) + " of 255."
        onClick("Choose this pixel") { mark() }
        customActions = listOf(
            CustomAccessibilityAction("One pixel left") { move(-1, 0) },
            CustomAccessibilityAction("One pixel right") { move(1, 0) },
            CustomAccessibilityAction("One pixel up") { move(0, -1) },
            CustomAccessibilityAction("One pixel down") { move(0, 1) },
            CustomAccessibilityAction("Jump left") { move(-crop.width / 4, 0) },
            CustomAccessibilityAction("Jump right") { move(crop.width / 4, 0) },
            CustomAccessibilityAction("Jump up") { move(0, -crop.height / 4) },
            CustomAccessibilityAction("Jump down") { move(0, crop.height / 4) })
    }.onPreviewKeyEvent { event ->
        if (event.type != KeyEventType.KeyDown) false else when (event.key) {
            Key.DirectionLeft -> move(-1, 0)
            Key.DirectionRight -> move(1, 0)
            Key.DirectionUp -> move(0, -1)
            Key.DirectionDown -> move(0, 1)
            Key.Enter, Key.DirectionCenter, Key.Spacebar -> mark()
            else -> false
        }
    }.focusable().pointerInput(crop) {
        detectTapGestures { tap ->
            val x = (tap.x * crop.width / size.width).toInt().coerceIn(0, crop.width - 1)
            val y = (tap.y * crop.height / size.height).toInt().coerceIn(0, crop.height - 1)
            moving = false
            cursor = y * crop.width + x
            mark()
        }
    }
    // Never crop a corner off a teaching grid. Bound the longest dimension
    // so a tall/narrow acquired grid still fits the phone as one picture.
    Box(modifier, contentAlignment = Alignment.Center) {
        Image(image, label, Modifier.sizeIn(maxWidth = 420.dp, maxHeight = 420.dp)
            .aspectRatio(crop.width.toFloat() / crop.height)
            .background(MaterialTheme.colorScheme.surfaceContainer)
            .then(touch).drawWithContent {
                drawContent()
                fun spot(i: Int) = Offset((i % crop.width + .5f) * size.width / crop.width,
                    (i / crop.width + .5f) * size.height / crop.height)
                if (point != null) {
                    drawCircle(Color.Black, 8.dp.toPx(), spot(point), style = Stroke(4.dp.toPx()))
                    drawCircle(Color.White, 8.dp.toPx(), spot(point), style = Stroke(2.dp.toPx()))
                }
                if (select != null && moving) {
                    drawCircle(Color.Black, 5.dp.toPx(), spot(cursor), style = Stroke(4.dp.toPx()))
                    drawCircle(accent, 5.dp.toPx(), spot(cursor), style = Stroke(2.dp.toPx()))
                }
            }, contentScale = ContentScale.FillBounds, filterQuality = FilterQuality.None)
    }
}

@Composable
internal fun NexusVisualLessonPair(crop: Crop, pair: NexusVisualLesson.Pairing) {
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        for ((name, pixels) in listOf("Before" to pair.before, "Your edit" to pair.after)) {
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Text(name, style = MaterialTheme.typography.labelLarge)
                NexusVisualLessonPixels(crop, pixels, name, Modifier.fillMaxWidth())
            }
        }
    }
}

internal const val VISUAL_INK = -12343315 // #43a7ed

@Composable
internal fun NexusVisualLessonInks(ink: Int, select: (Int) -> Unit) {
    val colors = listOf("Sky blue" to VISUAL_INK, "Ivory" to 0xfffff7df.toInt(), "Ink" to 0xff181920.toInt(),
        "Gold" to 0xffffbc55.toInt(), "Coral" to 0xffff605e.toInt(), "Mint" to 0xff56d8ac.toInt())
    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(4.dp)) {
        for ((name, value) in colors) {
            val active = ink == value
            Box(Modifier.size(48.dp).clip(CircleShape).clickable { select(value) }.semantics {
                contentDescription = name
                selected = active
                role = Role.RadioButton
            }, contentAlignment = Alignment.Center) {
                Box(Modifier.size(40.dp).border(if (active) 2.dp else 1.dp,
                    if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant, CircleShape)
                    .padding(5.dp).background(Color(value), CircleShape))
            }
        }
    }
}
