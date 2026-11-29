package com.asterion.nexus

import android.graphics.Bitmap
import android.graphics.ImageDecoder
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import androidx.compose.ui.viewinterop.AndroidView
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.rememberTransformableState
import androidx.compose.foundation.gestures.transformable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.openlocal.office.core.FgTeraboxClient
import com.openlocal.office.core.FgTeraboxDocumentsProvider
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runInterruptible
import java.io.File
import java.io.IOException
import java.io.InterruptedIOException
import java.util.UUID
import kotlin.math.sqrt

/**
 * Integrated original image viewer. Safe bounded decode, pinch/double-tap zoom,
 * native Back and responsive control targets. Original files are never altered.
 */
class NexusImageViewerActivity : ComponentActivity() {
    private var animation:AnimatedImageDrawable?=null
    override fun onStart(){super.onStart();animation?.start()}
    override fun onStop(){animation?.stop();super.onStop()}
    override fun onCreate(savedInstanceState:Bundle?){
        super.onCreate(savedInstanceState)
        window.statusBarColor=0xff0e1013.toInt()
        window.navigationBarColor=0xff0e1013.toInt()
        val source=intent.data
        if(source==null){finish();return}
        val title=intent.getStringExtra("title") ?: "Image"
        setContent {
            NexusSkin {
                var reload by remember { mutableIntStateOf(0) }
                val opened by produceState<ImageOpen>(ImageOpen.Loading, source, reload) {
                    value = ImageOpen.Loading
                    val staging = File(cacheDir, "nexus-image-" + UUID.randomUUID() + ".part")
                    try {
                        value = ImageOpen.Ready(runInterruptible(Dispatchers.IO) { decodeOriginal(source, staging) })
                        awaitDispose { }
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (failure: Exception) {
                        value = ImageOpen.Failed(
                            if (failure is ImageDecoder.DecodeException) "Original image format could not be opened"
                            else "Original image is unavailable"
                        )
                    } finally {
                        staging.delete()
                    }
                }
                val drawable = (opened as? ImageOpen.Ready)?.drawable
                val moving = drawable as? AnimatedImageDrawable
                val bitmap = (drawable as? BitmapDrawable)?.bitmap
                DisposableEffect(moving) {
                    animation = moving
                    moving?.repeatCount = AnimatedImageDrawable.REPEAT_INFINITE
                    if (lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) moving?.start()
                    onDispose { moving?.stop(); if (animation === moving) animation = null }
                }
                var scale by remember(source,reload){ mutableFloatStateOf(1f) }
                var pan by remember(source,reload){ mutableStateOf(Offset.Zero) }
                Column(Modifier.fillMaxSize().background(NexusVisual.canvas)
                    .systemBarsPadding()){
                    Row(Modifier.fillMaxWidth().heightIn(min=56.dp)
                        .padding(horizontal=8.dp),
                        verticalAlignment=Alignment.CenterVertically){
                        TextButton(onClick={finish()},
                            modifier=Modifier.heightIn(min=48.dp).widthIn(min=56.dp)){
                            Text("←",fontSize=24.sp,color=NexusVisual.silver)
                        }
                        Text(title,color=NexusVisual.text,fontSize=15.sp,
                            maxLines=1,overflow=TextOverflow.Ellipsis,
                            modifier=Modifier.weight(1f))
                        TextButton(onClick={NexusFileDetails.show(this@NexusImageViewerActivity,source,intent.type?:"image/*",title)}){
                            Text("Details",color=NexusVisual.silver,fontSize=12.sp)
                        }
                        Text((scale*100f).toInt().toString()+"%",
                            color=NexusVisual.muted,fontSize=12.sp,
                            modifier=Modifier.padding(horizontal=10.dp))
                    }
                    BoxWithConstraints(Modifier.fillMaxWidth().weight(1f)
                        .clipToBounds().background(NexusVisual.imageBackdrop),
                        contentAlignment=Alignment.Center){
                        val boundsX=constraints.maxWidth.toFloat()
                        val boundsY=constraints.maxHeight.toFloat()
                        val transform=rememberTransformableState{zoomChange,panChange,_->
                            val next=(scale*zoomChange).coerceIn(1f,6f)
                            val limitX=((next-1f)*boundsX/2f).coerceAtLeast(0f)
                            val limitY=((next-1f)*boundsY/2f).coerceAtLeast(0f)
                            scale=next
                            pan=if(next<=1.01f)Offset.Zero else Offset(
                                (pan.x+panChange.x).coerceIn(-limitX,limitX),
                                (pan.y+panChange.y).coerceIn(-limitY,limitY))
                        }
                        when {
                            moving!=null->AndroidView(
                                factory={ctx->android.widget.ImageView(ctx).apply{scaleType=android.widget.ImageView.ScaleType.FIT_CENTER}},
                                update={it.setImageDrawable(moving)},
                                modifier=Modifier.fillMaxSize().graphicsLayer(scaleX=scale,scaleY=scale,translationX=pan.x,translationY=pan.y)
                                    .transformable(transform).pointerInput(source){detectTapGestures(onDoubleTap={
                                        scale=if(scale>1.1f)1f else 2f;pan=Offset.Zero
                                    })})
                            bitmap!=null->Image(
                                bitmap=bitmap.asImageBitmap(),
                                contentDescription=title,
                                contentScale=ContentScale.Fit,
                                modifier=Modifier.fillMaxSize()
                                    .graphicsLayer(
                                        scaleX=scale,scaleY=scale,
                                        translationX=pan.x,translationY=pan.y)
                                    .transformable(transform)
                                    .pointerInput(source){
                                        detectTapGestures(onDoubleTap={
                                            scale=if(scale>1.1f)1f else 2f
                                            pan=Offset.Zero
                                        })
                                    })
                            opened is ImageOpen.Failed->Column(
                                horizontalAlignment=Alignment.CenterHorizontally){
                                Text((opened as ImageOpen.Failed).message,
                                    color=NexusVisual.text,fontSize=14.sp)
                                Spacer(Modifier.height(12.dp))
                                Button(onClick={reload++},
                                    shape=RoundedCornerShape(12.dp)){
                                    Text("Retry")
                                }
                            }
                            else->CircularProgressIndicator(color=NexusVisual.silver)
                        }
                    }
                }
            }
        }
    }

    private sealed interface ImageOpen {
        data object Loading : ImageOpen
        data class Ready(val drawable: Drawable) : ImageOpen
        data class Failed(val message: String) : ImageOpen
    }

    private fun decodeOriginal(uri: Uri, staging: File): Drawable {
        val input = if (uri.authority == FgTeraboxDocumentsProvider.AUTHORITY) {
            val client = FgTeraboxDocumentsProvider.clientForUri(this, uri)
            val scope = client.metadataScope()
            val path = FgTeraboxDocumentsProvider.cloudPath(uri)
            val sizeHint = FgTeraboxDocumentsProvider.sizeHint(uri)
            val size = if (sizeHint > 0) sizeHint else client.fileDetails(path).optLong("size", -1)
            if (size < 1) throw IOException("Original size unavailable")
            client.requireScope(scope)
            if (size <= 128L * 1024L * 1024L) {
                if (cacheDir.usableSpace < size + 16L * 1024L * 1024L)
                    throw IOException("Temporary image space unavailable")
                client.open(path).use { source ->
                    staging.outputStream().use { output ->
                        val buffer = ByteArray(128 * 1024)
                        var received = 0L
                        while (true) {
                            if (Thread.currentThread().isInterrupted) throw InterruptedIOException()
                            val count = source.read(buffer)
                            if (count < 0) break
                            if (count > size - received) throw IOException("Cloud file length changed")
                            output.write(buffer, 0, count)
                            received += count
                        }
                        if (received != size) throw IOException("Incomplete cloud original")
                    }
                }
                client.requireScope(scope)
                ImageDecoder.createSource(staging)
            } else ImageDecoder.createSource(contentResolver, uri)
        } else ImageDecoder.createSource(contentResolver, uri)

        return ImageDecoder.decodeDrawable(input) { decoder, info, _ ->
            val width = info.size.width
            val height = info.size.height
            val maxPixels = if (info.isAnimated) 3_500_000.0 else 14_000_000.0
            val maxDimension = if (info.isAnimated) 2304.0 else 6000.0
            val ratio = minOf(1.0, maxDimension / maxOf(width, height),
                sqrt(maxPixels / (width.toDouble() * height)))
            if (ratio < 1.0) decoder.setTargetSize(maxOf(1,(width*ratio).toInt()), maxOf(1,(height*ratio).toInt()))
        }
    }
}
