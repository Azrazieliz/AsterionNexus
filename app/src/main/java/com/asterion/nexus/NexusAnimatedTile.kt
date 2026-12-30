package com.asterion.nexus

import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.widget.ImageView
import androidx.compose.foundation.layout.*
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

internal val LocalNexusAnimatedTile=staticCompositionLocalOf{false}
internal val LocalNexusGifHandoff=staticCompositionLocalOf<(() -> Unit)?>{null}

/** Actual ImageDecoder playback, never an animated label on a bitmap poster.
 * The gallery admits one visible tile and owns cancellation offscreen. */
internal object NexusAnimatedTile{
    fun isGif(mime:String,title:String)=mime.equals("image/gif",true)||title.endsWith(".gif",true)
    private data class Result(val decoded:NexusOriginalImage.Decoded?=null,val error:String?=null)
    @Composable fun Render(uri:Uri,title:String,modifier:Modifier,onAspect:(Float)->Unit,
                           deviceImage:NexusObservedDeviceImage?=null){
        val context=LocalContext.current.applicationContext
        var retry by remember(uri){mutableIntStateOf(0)}
        val pin=remember(uri){NexusViewerOriginalPin()}
        BoxWithConstraints(modifier,contentAlignment=Alignment.Center){
            // Measuring the true aspect can reflow the row. Do not reopen
            // the same original or restart the animation on each remeasure.
            val density=LocalDensity.current
            val target=remember(uri,density){
                with(density){IntSize(maxWidth.roundToPx().coerceIn(1,640),maxHeight.roundToPx().coerceIn(1,640))}
            }
            val decoded by key(uri,retry,target,deviceImage){produceState(Result(),uri,retry,target,deviceImage){
                var opened:NexusOriginalImage.Decoded?=null
                try{
                    value=Result(runInterruptible(Dispatchers.IO){
                        NexusOriginalImage.decode(context,uri,target,pin,deviceImage).also{opened=it}
                    })
                    awaitDispose{}
                }catch(cancelled:CancellationException){throw cancelled}
                catch(failure:Exception){
                    value=Result(error=if(failure is android.graphics.ImageDecoder.DecodeException)
                        "Animation decode failed" else "Original unavailable")
                }catch(_:OutOfMemoryError){value=Result(error="Animation exceeds memory budget")}
                finally{
                    withContext(NonCancellable+Dispatchers.IO){runCatching{opened?.close()}}
                }
            }}
            val current=decoded.decoded
            val handoff=LocalNexusGifHandoff.current
            // The preview interval starts after decode, not during network
            // latency. Neither this turn nor the next rewrites GIF frame timing,
            // alpha or repeatCount. A bad first original cannot starve the row.
            LaunchedEffect(handoff,current,decoded.error){
                if(handoff!=null&&(current!=null||decoded.error!=null)){
                    kotlinx.coroutines.delay(if(current?.drawable is AnimatedImageDrawable)6000L else 2000L)
                    handoff()
                }
            }
            if(current!=null){
                SideEffect{onAspect(current.width.toFloat()/current.height.coerceAtLeast(1))}
                NexusAnimatedPixels(current.drawable,title,Modifier.fillMaxSize())
            }else if(decoded.error!=null){
                TextButton(onClick={retry++}){Text(decoded.error+" · Retry")}
            }else CircularProgressIndicator(Modifier.size(22.dp),strokeWidth=2.dp)
        }
    }
}

/** Both the full viewer and the admitted tile must attach the drawable before
 * starting it. In particular a late decode while paused cannot start playback.
 * Lifecycle replays ON_RESUME when an already-resumed owner gains an observer;
 * ordinary recomposition must never restart a finite-loop source. */
@Composable
internal fun NexusAnimatedPixels(pixels:Drawable,title:String,modifier:Modifier){
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    key(pixels,lifecycle){
        AndroidView(factory={context->OriginalImageView(context,lifecycle).apply{
            scaleType=ImageView.ScaleType.FIT_CENTER
            importantForAccessibility=android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
            setImageDrawable(pixels)
        }},modifier=modifier,onReset=null,onRelease={it.release()},update={it.contentDescription=title})
    }
}

private class OriginalImageView(context:android.content.Context,private val lifecycle:Lifecycle):
    ImageView(context),LifecycleEventObserver {
    override fun onAttachedToWindow(){
        super.onAttachedToWindow()
        lifecycle.addObserver(this)
    }
    override fun onStateChanged(source:LifecycleOwner,event:Lifecycle.Event){
        val moving=drawable as? Animatable?:return
        when(event){
            Lifecycle.Event.ON_RESUME->if(isAttachedToWindow)moving.start()
            Lifecycle.Event.ON_PAUSE,Lifecycle.Event.ON_STOP,Lifecycle.Event.ON_DESTROY->moving.stop()
            else->Unit
        }
    }
    private fun stopPlayback(){
        lifecycle.removeObserver(this)
        (drawable as? Animatable)?.stop()
    }
    override fun onDetachedFromWindow(){
        stopPlayback()
        super.onDetachedFromWindow()
    }
    fun release(){
        stopPlayback()
        setImageDrawable(null)
    }
}
