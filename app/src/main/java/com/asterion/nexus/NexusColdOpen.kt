package com.asterion.nexus

import android.animation.ValueAnimator
import android.content.Intent
import android.graphics.BitmapFactory
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.FilterQuality
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.colorResource
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntSize
import com.azrael.pixivdumpsync.R
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.min
import kotlin.math.roundToInt
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

/** Only a process's first launcher entry can reveal the identity. No replays over
 * a restored destination, notification, document handoff or a return from a viewer. */
internal object NexusColdLaunch {
    private val first = AtomicBoolean(true)
    fun claim(intent: Intent?, restored: Boolean, section: String): Boolean =
        first.getAndSet(false) && !restored && section == "Home" &&
            intent?.action == Intent.ACTION_MAIN && intent.hasCategory(Intent.CATEGORY_LAUNCHER) &&
            ValueAnimator.areAnimatorsEnabled()
}

private data class LaunchArt(val emblem: ImageBitmap, val lettering: ImageBitmap)

private fun DrawScope.reveal(source: ImageBitmap, width: Float, y: Float, opacity: Float) {
    if (opacity <= 0f || width < 1f) return
    val height = width * source.height / source.width
    drawImage(
        image = source,
        dstOffset = IntOffset((center.x - width / 2).roundToInt(), (y - height / 2).roundToInt()),
        dstSize = IntSize(width.roundToInt(), height.roundToInt().coerceAtLeast(1)),
        alpha = opacity, blendMode = BlendMode.Screen, filterQuality = FilterQuality.Medium
    )
}

/** Draw over the already composing Home, never before it. Completion of the
 * local shelf read disposes this effect, including a pending decode or frame.
 * No cloud responses, delayed navigation or blocking startup work. */
@Composable
internal fun NexusColdOpen(onDismiss: () -> Unit) {
    val resources = LocalContext.current.resources
    val done by rememberUpdatedState(onDismiss)
    val progress = remember { Animatable(0f) }
    var art by remember { mutableStateOf<LaunchArt?>(null) }
    BackHandler { done() }
    LaunchedEffect(resources) {
        try {
            // Hard upper bound even when the OS animator scale is very high.
            withTimeoutOrNull(1_600L) {
                val decoded = withContext(Dispatchers.IO) {
                    val emblem = BitmapFactory.decodeResource(resources, R.drawable.ic_asterion_nexus)
                        ?: return@withContext null
                    val lettering = BitmapFactory.decodeResource(resources, R.drawable.nexus_wordmark)
                        ?: return@withContext null
                    LaunchArt(emblem.asImageBitmap(), lettering.asImageBitmap())
                } ?: return@withTimeoutOrNull
                art = decoded
                progress.animateTo(1f, tween(1_400, easing = LinearEasing))
            }
        } catch (_: android.content.res.Resources.NotFoundException) {
            // Fall through to the real interface after the static platform mark.
        } catch (_: OutOfMemoryError) {
            // Identity art is expendable under memory pressure.
        }
        done()
    }
    Canvas(
        Modifier.fillMaxSize().background(colorResource(R.color.nexus_obsidian))
            .clickable(onClickLabel = "Open Library") { done() }.safeDrawingPadding()
    ) {
        val images = art ?: return@Canvas
        val width = min(size.width, size.height * 9f / 16f)
        if (width <= 0f) return@Canvas
        val t = progress.value
        fun phase(start: Float, end: Float) =
            FastOutSlowInEasing.transform(((t - start) / (end - start)).coerceIn(0f, 1f))
        val light = phase(0f, .43f)
        val mark = phase(.08f, .57f)
        val lettering = phase(.38f, .94f)
        val focus = Offset(center.x, center.y - width * .136f)
        val violet = Color(0xFF6439BD)
        drawCircle(
            Brush.radialGradient(listOf(violet.copy(alpha = light * .33f), Color.Transparent),
                center = focus, radius = width * .48f),
            radius = width * .48f, center = focus
        )
        reveal(images.emblem, width * .58f, focus.y, mark)
        reveal(images.lettering, width * .60f, center.y + width * .31f, lettering)
    }
}
