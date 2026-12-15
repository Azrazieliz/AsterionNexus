package com.asterion.nexus

import android.graphics.Bitmap
import android.os.CancellationSignal
import androidx.compose.runtime.*
import androidx.compose.ui.platform.LocalContext
import kotlinx.coroutines.*

internal data class E04FrameView(val picture:Bitmap,val rgbaSha:String,val apngSha:String,val ordinal:Int)
internal data class E04FrameRead(val visible:E04FrameView?=null,val error:Boolean=false)

/** Reuse the full-take proof across frame changes, never across a change
 * of shot, immutable plan, edition or composition lifetime. */
@Composable internal fun animationFrame(pin:NexusPrivateReviewSource.Binding,plan:String,
        shot:E04Shot,frame:Int,enabled:Boolean):E04FrameRead{
    if(!enabled)return E04FrameRead()
    val app=LocalContext.current.applicationContext
    val signal=remember(pin,plan,shot.id,shot.frames){CancellationSignal()}
    var source by remember(signal){mutableStateOf<Pair<NexusAnimationStrip,String>?>(null)}
    var unavailable by remember(signal){mutableStateOf(false)}
    DisposableEffect(signal){onDispose{signal.cancel()}}
    LaunchedEffect(signal){
        try{
            source=withContext(Dispatchers.IO){
                val saved=NexusIntegratedResults.sequence(app,pin,plan)
                val n=saved.take.shots.indexOfFirst{it.id==shot.id}
                require(n>=0&&saved.take.shots[n].frames==shot.frames)
                val first=saved.take.shots.take(n).sumOf{it.frames}
                NexusIntegratedResults.verify(saved.file,saved.saved,signal)
                val table=NexusAnimationStrip.index(saved.codec,saved.file,saved.digest,first,shot.frames){
                    ensureActive();signal.throwIfCanceled()
                }
                table to saved.saved.sha
            }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){unavailable=true}
        catch(_:OutOfMemoryError){unavailable=true}
    }
    val rows=source?:return E04FrameRead(error=unavailable)
    var visible by remember(rows,frame){mutableStateOf(E04FrameRead())}
    LaunchedEffect(rows,frame){
        try{
            visible=withContext(Dispatchers.IO){
                val (strip,apng)=rows
                val bytes=strip.frame(frame){ensureActive();signal.throwIfCanceled()}.rgba
                val pixels=IntArray(bytes.size/4){i->
                    val at=i*4
                    ((bytes[at+3].toInt() and 255) shl 24) or ((bytes[at].toInt() and 255) shl 16) or
                        ((bytes[at+1].toInt() and 255) shl 8) or (bytes[at+2].toInt() and 255)
                }
                ensureActive()
                val bitmap=Bitmap.createBitmap(pixels,strip.clock.w,strip.clock.h,Bitmap.Config.ARGB_8888)
                E04FrameRead(E04FrameView(bitmap,NexusAnimationSequence.sha(bytes),apng,strip.first+frame))
            }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){visible=E04FrameRead(error=true)}
        catch(_:OutOfMemoryError){visible=E04FrameRead(error=true)}
    }
    return visible
}
