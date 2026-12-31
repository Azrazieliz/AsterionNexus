package com.asterion.nexus

import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.Animatable2
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.net.Uri
import android.widget.ImageView
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.sp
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

/** Timed decoders expose an actual finite end independently of decode latency. */
internal interface NexusTimedAnimation {
    fun animationEnded():Boolean
    fun animationFailed():Boolean
    fun animationWaiting():Boolean
    fun replayAnimation()
    fun durationMillis():Long=0L
    fun positionMillis():Long=0L
    fun seekable():Boolean=false
    fun seekAnimation(millis:Long)=Unit
}

/** Both viewers attach before starting; a lifecycle pause never becomes a
 * new deliberate play. User pause holds the real displayed frame and finite
 * endings remain stopped until an explicit Replay. */
@Composable
internal fun NexusAnimatedPixels(pixels:Drawable,title:String,modifier:Modifier,controls:Boolean=false){
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    key(pixels,lifecycle){
        var imageView by remember{mutableStateOf<OriginalImageView?>(null)}
        var state by remember{mutableStateOf(OriginalImageView.Playback.RUNNING)}
        val timed=pixels as? NexusTimedAnimation
        var position by remember{mutableLongStateOf(0L)}
        val duration=remember(timed){timed?.durationMillis()?:0L}
        LaunchedEffect(imageView,controls){
            if(controls)while(true){
                state=imageView?.playback()?:OriginalImageView.Playback.RUNNING
                position=timed?.positionMillis()?:0L
                kotlinx.coroutines.delay(100L)
            }
        }
        val render:@Composable ()->Unit={
            AndroidView(factory={context->OriginalImageView(context,lifecycle).apply{
                scaleType=ImageView.ScaleType.FIT_CENTER
                importantForAccessibility=android.view.View.IMPORTANT_FOR_ACCESSIBILITY_NO
                setImageDrawable(pixels)
                imageView=this
            }},modifier=modifier,onReset=null,onRelease={it.release();imageView=null},update={it.contentDescription=title})
        }
        if(!controls)render()
        else Box(Modifier.fillMaxSize()){
            render()
            val glyph=when(state){
                OriginalImageView.Playback.ENDED->"↻"
                OriginalImageView.Playback.PAUSED->"▶"
                OriginalImageView.Playback.FAILED->"!"
                else->"Ⅱ"
            }
            val description=when(state){
                OriginalImageView.Playback.ENDED->"Replay animation"
                OriginalImageView.Playback.PAUSED->"Resume animation"
                OriginalImageView.Playback.FAILED->"Animation interrupted"
                else->"Pause animation"
            }
            Column(Modifier.align(Alignment.BottomCenter).navigationBarsPadding().padding(bottom=18.dp).fillMaxWidth(.9f),
                horizontalAlignment=Alignment.CenterHorizontally){
                Row(verticalAlignment=Alignment.CenterVertically){
                    Box(Modifier.size(44.dp).background(Color.Black.copy(alpha=.28f),CircleShape)
                        .semantics{contentDescription=description}
                        .clickable(enabled=state!=OriginalImageView.Playback.FAILED){imageView?.toggle();state=imageView?.playback()?:state},
                        contentAlignment=Alignment.Center){Text(glyph,color=Color.White,fontSize=22.sp)}
                    if(duration>0L){
                        val seekModifier=if(timed?.seekable()==true)Modifier.pointerInput(timed,duration){
                            detectTapGestures{at->timed.seekAnimation((duration*at.x/size.width.coerceAtLeast(1)).toLong())}
                        }else Modifier
                        Canvas(Modifier.weight(1f).height(44.dp).padding(horizontal=12.dp).then(seekModifier)){
                            val y=size.height/2
                            val progress=(position.toDouble()/duration).coerceIn(0.0,1.0).toFloat()*size.width
                            drawLine(Color.White.copy(alpha=.35f),Offset(0f,y),Offset(size.width,y),1.dp.toPx())
                            drawLine(NexusVisual.accent,Offset(0f,y),Offset(progress,y),1.dp.toPx())
                            drawCircle(Color.White,3.dp.toPx(),Offset(progress,y))
                        }
                    }
                    // Ugoira's independent frames support explicit restart at any time.
                    if(timed?.seekable()==true)Box(Modifier.size(44.dp).semantics{contentDescription="Replay animation"}
                        .clickable{timed.replayAnimation()},contentAlignment=Alignment.Center){Text("↻",color=NexusVisual.accent,fontSize=23.sp)}
                }
                if(duration>0)Text("${animationClock(position)} / ${animationClock(duration)}",color=Color.White,fontSize=11.sp)
            }
        }
    }
}

private fun animationClock(ms:Long):String{
    val seconds=ms.coerceAtLeast(0L)/1000L
    return String.format(java.util.Locale.ROOT,"%02d:%02d",seconds/60,seconds%60)
}

private class OriginalImageView(context:android.content.Context,private val lifecycle:Lifecycle):
    ImageView(context),LifecycleEventObserver {
    enum class Playback{RUNNING,WAITING,PAUSED,ENDED,FAILED}
    private var userPaused=false
    private var nativeEnded=false
    private var foreground=false
    private val callback=object:Animatable2.AnimationCallback(){
        override fun onAnimationEnd(drawable:Drawable){
            if(foreground&&!userPaused)nativeEnded=true
        }
    }
    override fun onAttachedToWindow(){
        super.onAttachedToWindow()
        (drawable as? Animatable2)?.registerAnimationCallback(callback)
        lifecycle.addObserver(this)
    }
    fun playback():Playback{
        val timed=drawable as? NexusTimedAnimation
        return when{
            timed?.animationFailed()==true->Playback.FAILED
            nativeEnded||timed?.animationEnded()==true->Playback.ENDED
            userPaused->Playback.PAUSED
            timed?.animationWaiting()==true->Playback.WAITING
            else->Playback.RUNNING
        }
    }
    fun toggle(){
        val moving=drawable as? Animatable?:return
        when(playback()){
            Playback.ENDED->{userPaused=false;nativeEnded=false
                if(foreground){val timed=drawable as? NexusTimedAnimation
                    if(timed!=null)timed.replayAnimation() else moving.start()}}
            Playback.PAUSED->{userPaused=false;if(foreground)moving.start()}
            Playback.RUNNING,Playback.WAITING->{userPaused=true;moving.stop()}
            Playback.FAILED->Unit
        }
    }
    override fun onStateChanged(source:LifecycleOwner,event:Lifecycle.Event){
        val moving=drawable as? Animatable?:return
        when(event){
            Lifecycle.Event.ON_RESUME->{foreground=true
                if(isAttachedToWindow&&!userPaused&&playback()!=Playback.ENDED&&playback()!=Playback.FAILED)moving.start()}
            Lifecycle.Event.ON_PAUSE,Lifecycle.Event.ON_STOP,Lifecycle.Event.ON_DESTROY->{foreground=false;moving.stop()}
            else->Unit
        }
    }
    private fun stopPlayback(){
        foreground=false
        lifecycle.removeObserver(this)
        (drawable as? Animatable2)?.unregisterAnimationCallback(callback)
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
