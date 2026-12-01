package com.asterion.nexus

import android.content.Context
import android.graphics.Bitmap
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.aspectRatio
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.ViewCompositionStrategy
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.sync.Semaphore
import kotlinx.coroutines.sync.withPermit

/** Virtualized native scrolling with one shared bounded page decoder. */
internal class NexusContinuousReader(
    context: Context,
    count: Int,
    initial: Int,
    initialOffset: Int,
    horizontal: Boolean,
    decoder: Decoder,
    onPosition: PositionListener
) {
    fun interface Decoder {
        fun page(index: Int, viewportPixels: Int): Bitmap
    }

    fun interface PositionListener {
        fun changed(index: Int)
    }

    private val slots = Semaphore(2)
    private val list = LazyListState(initial, initialOffset)
    private var target by mutableStateOf(initial to 0)
    val view = ComposeView(context).apply {
        setViewCompositionStrategy(ViewCompositionStrategy.DisposeOnDetachedFromWindow)
        setContent {
            LaunchedEffect(target) {
                if (target.second != 0) list.scrollToItem(target.first)
            }
            LaunchedEffect(list) {
                snapshotFlow { list.firstVisibleItemIndex }.collect { onPosition.changed(it) }
            }
            BoxWithConstraints(Modifier.fillMaxSize().background(NexusVisual.imageBackdrop)) {
                val viewportPixels = with(LocalDensity.current) {
                    if (horizontal) maxHeight.roundToPx() else maxWidth.roundToPx()
                }
                if (horizontal) {
                    LazyRow(state = list, modifier = Modifier.fillMaxSize()) {
                        items(count) { index -> Page(index, viewportPixels, true, decoder) }
                    }
                } else {
                    LazyColumn(state = list, modifier = Modifier.fillMaxSize()) {
                        items(count) { index -> Page(index, viewportPixels, false, decoder) }
                    }
                }
            }
        }
    }

    fun jump(index: Int) {
        target = index to target.second + 1
    }

    fun scrollOffset() = list.firstVisibleItemScrollOffset

    @Composable
    private fun Page(index: Int, viewportPixels: Int, horizontal: Boolean, decoder: Decoder) {
        var retries by remember { mutableIntStateOf(0) }
        val result by produceState<Result<Bitmap>?>(null, index, viewportPixels, retries) {
            value = null
            value = try {
                Result.success(slots.withPermit {
                    runInterruptible(Dispatchers.IO) { decoder.page(index, viewportPixels.coerceAtLeast(1)) }
                })
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (failure: Exception) {
                Result.failure(failure)
            } catch (memory: OutOfMemoryError) {
                Result.failure(memory)
            }
        }
        val bitmap = result?.getOrNull()
        val ratio = bitmap?.let { it.width.toFloat() / it.height }
            ?: if (horizontal) 0.68f else 0.78f
        val dimensions = if (horizontal) Modifier.fillMaxHeight().aspectRatio(ratio, matchHeightConstraintsFirst = true)
            else Modifier.fillMaxWidth().aspectRatio(ratio)
        Box(dimensions, contentAlignment = Alignment.Center) {
            when {
                bitmap != null -> Image(bitmap.asImageBitmap(), "Page ${index + 1}",
                    modifier = Modifier.fillMaxSize(), contentScale = ContentScale.Fit)
                result?.isFailure == true -> TextButton(onClick = { retries++ }) {
                    Text("Retry page ${index + 1}", color = NexusVisual.silver)
                }
                else -> Text("Page ${index + 1}", color = NexusVisual.muted)
            }
        }
    }
}
