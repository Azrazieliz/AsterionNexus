package com.asterion.nexus

import android.graphics.Bitmap
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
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
    Canvas(Modifier.fillMaxWidth().height(228.dp).clip(RoundedCornerShape(18.dp))
        .background(MaterialTheme.colorScheme.surfaceContainer)
        .semantics {
            contentDescription = "Selected detail at " + crop.x + ", " + crop.y + ". Tap another part of the picture to move it."
            fun move(dx: Int, dy: Int): Boolean {
                latest(source.centered(crop.x + crop.width / 2 + dx, crop.y + crop.height / 2 + dy))
                return true
            }
            customActions = listOf(
                CustomAccessibilityAction("Move left") { move(-crop.width, 0) },
                CustomAccessibilityAction("Move right") { move(crop.width, 0) },
                CustomAccessibilityAction("Move up") { move(0, -crop.height) },
                CustomAccessibilityAction("Move down") { move(0, crop.height) })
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
    val touch = if (select == null) Modifier else Modifier.pointerInput(crop) {
        detectTapGestures { tap ->
            val x = (tap.x * crop.width / size.width).toInt().coerceIn(0, crop.width - 1)
            val y = (tap.y * crop.height / size.height).toInt().coerceIn(0, crop.height - 1)
            callback?.invoke(y * crop.width + x)
        }
    }
    Image(image, label, modifier.aspectRatio(crop.width.toFloat() / crop.height)
        .clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceContainer)
        .then(touch).drawWithContent {
            drawContent()
            if (point != null) {
                val marker = Offset((point % crop.width + .5f) * size.width / crop.width,
                    (point / crop.width + .5f) * size.height / crop.height)
                drawCircle(Color.Black, 8.dp.toPx(), marker, style = Stroke(4.dp.toPx()))
                drawCircle(Color.White, 8.dp.toPx(), marker, style = Stroke(2.dp.toPx()))
            }
        }, contentScale = ContentScale.FillBounds, filterQuality = FilterQuality.None)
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
