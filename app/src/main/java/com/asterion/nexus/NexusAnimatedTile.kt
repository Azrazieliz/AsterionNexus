package com.asterion.nexus

import android.graphics.drawable.AnimatedImageDrawable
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
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.runInterruptible
import kotlinx.coroutines.withContext

internal val LocalNexusAnimatedTile=staticCompositionLocalOf{false}

/** Actual ImageDecoder playback, never an animated label on a bitmap poster.
 * The gallery admits one visible tile and owns cancellation offscreen. */
internal object NexusAnimatedTile{
    fun isGif(mime:String,title:String)=mime.equals("image/gif",true)||title.endsWith(".gif",true)
    private data class Result(val decoded:NexusOriginalImage.Decoded?=null,val error:String?=null)
    @Composable fun Render(uri:Uri,title:String,modifier:Modifier,onAspect:(Float)->Unit){
        val context=LocalContext.current.applicationContext
        var retry by remember(uri){mutableIntStateOf(0)}
        val pin=remember(uri){NexusViewerOriginalPin()}
        BoxWithConstraints(modifier,contentAlignment=Alignment.Center){
            val target=with(LocalDensity.current){
                IntSize(maxWidth.roundToPx().coerceIn(1,640),maxHeight.roundToPx().coerceIn(1,640))
            }
            val decoded by key(uri,retry,target){produceState(Result(),uri,retry,target){
                var opened:NexusOriginalImage.Decoded?=null
                try{
                    value=Result(runInterruptible(Dispatchers.IO){
                        NexusOriginalImage.decode(context,uri,target,pin).also{opened=it}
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
            if(current!=null){
                SideEffect{onAspect(current.width.toFloat()/current.height.coerceAtLeast(1))}
                AndroidView(factory={ctx->ImageView(ctx).apply{
                    scaleType=ImageView.ScaleType.FIT_CENTER
                    contentDescription=title
                    importantForAccessibility=android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                }},modifier=Modifier.fillMaxSize(),onReset=null,onRelease={view->
                    (view.drawable as? AnimatedImageDrawable)?.stop()
                    view.setImageDrawable(null)
                },update={view->
                    if(view.drawable!==current.drawable){
                        (view.drawable as? AnimatedImageDrawable)?.stop()
                        view.setImageDrawable(current.drawable)
                        // Preserve the source loop count and frame timing.
                        val animation=current.drawable as? AnimatedImageDrawable
                        view.post{if(view.isAttachedToWindow&&view.drawable===animation)animation?.start()}
                    }
                })
            }else if(decoded.error!=null){
                TextButton(onClick={retry++}){Text(decoded.error+" · Retry")}
            }else CircularProgressIndicator(Modifier.size(22.dp),strokeWidth=2.dp)
        }
    }
}
