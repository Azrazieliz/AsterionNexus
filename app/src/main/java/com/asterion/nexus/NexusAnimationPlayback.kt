package com.asterion.nexus

import android.graphics.Bitmap
import android.os.CancellationSignal
import android.os.SystemClock
import androidx.compose.foundation.Image
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.platform.LocalContext
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlinx.coroutines.*

/** Only displays retained, owner-selected E04 output. Do not rely on the
 * platform PNG decoder to play an APNG, or re-run synthesis for comparison. */
@Composable internal fun AnimationPlayback(pin:NexusPrivateReviewSource.Binding,plan:String,shot:Int,enabled:Boolean){
    val app=LocalContext.current.applicationContext
    var playback by remember(plan){mutableIntStateOf(0)}
    var running by remember(plan){mutableStateOf(false)}
    var onlyShot by remember(plan){mutableStateOf<Int?>(null)}
    var picture by remember(plan){mutableStateOf<Bitmap?>(null)}
    var message by remember(plan){mutableStateOf("")}
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle,plan){
        val observer=LifecycleEventObserver{_,event->
            if(event==Lifecycle.Event.ON_PAUSE&&running){running=false;playback++;message="Preview stopped"}
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer)}
    }
    LaunchedEffect(plan,playback,enabled){
        if(!enabled){running=false;return@LaunchedEffect}
        if(!running)return@LaunchedEffect
        val signal=CancellationSignal()
        try{
            message="Verifying the retained animation…"
            val saved=withContext(Dispatchers.IO){
                val result=NexusIntegratedResults.sequence(app,pin,plan)
                NexusIntegratedResults.verify(result.file,result.saved,signal)
                result
            }
            val target=onlyShot
            val clock=saved.codec
            val start=if(target==null)0 else saved.take.shots.take(target).sumOf{it.frames}
            val end=if(target==null)clock.count else start+saved.take.shots[target].frames
            val movie=if(saved.take.cues.isEmpty())null else withContext(Dispatchers.IO){
                NexusAnimationMovie.verified(NexusAnimationTakes.base(app,pin),saved,signal)
            }
            val rate=saved.take.mixRate
            val begin=E04Cue.tick(start,clock.fps,rate)
            val stop=E04Cue.tick(end,clock.fps,rate)
            var shown=0
            withContext(Dispatchers.Default){
                val audio=movie?.let{
                    require(stop>begin){"Choose a longer section for sound playback"}
                    val offset=saved.record.getJSONObject("movie").getLong("audioOffset")
                    NexusAnimationMixClock(it,offset+begin*4,rate,stop-begin)
                }
                audio.use{mix->
                  coroutineScope{
                    clock.open(saved.file,saved.digest).use{reader->
                    var origin=0L
                    repeat(clock.count){n->
                        ensureActive()
                        val rgba=reader.next()
                        if(n<start||n>=end)return@repeat
                        if(n==start){
                            origin=SystemClock.elapsedRealtime()
                            if(mix!=null){mix.play();launch{mix.stream()}}
                        }
                        val due=origin+(n-start)*1000L/clock.fps
                        val now=SystemClock.elapsedRealtime()
                        // Drop presentation frames only. Every stored frame
                        // is still decoded and verified, including the tail.
                        if(mix!=null){
                            val position=mix.await(E04Cue.tick(n,clock.fps,rate)-begin)
                            if(n>start&&n+1<end&&position>=E04Cue.tick(n+1,clock.fps,rate)-begin)return@repeat
                        }else if(n>start&&n+1<end&&now>due+1000L/clock.fps)return@repeat
                        val pixels=IntArray(rgba.size/4){i->
                            val j=i*4
                            ((rgba[j+3].toInt() and 255) shl 24) or ((rgba[j].toInt() and 255) shl 16) or
                                ((rgba[j+1].toInt() and 255) shl 8) or (rgba[j+2].toInt() and 255)
                        }
                        val frame=Bitmap.createBitmap(pixels,clock.w,clock.h,Bitmap.Config.ARGB_8888)
                        if(mix==null)delay((due-SystemClock.elapsedRealtime()).coerceAtLeast(0))
                        withContext(Dispatchers.Main){
                            picture=frame
                            message="Frame ${n+1} / ${clock.count} · ${clock.w} × ${clock.h} · ${clock.fps} fps"
                            shown++
                        }
                    }
                    reader.finish()
                    mix?.finish()
                    }
                  }
                }
            }
            message=buildString{
                append("Checked all ${clock.count} frames · displayed $shown of ${end-start} · ")
                append(if(movie==null)"no audio" else "timed stereo")
                if(target!=null){
                    val shotEvidence=saved.record.getJSONArray("shotEvidence").getJSONObject(target)
                    shotEvidence.optJSONObject("repair")?.let{scope->
                        append("\n"+scope.getLong("changed")+" changed pixels · "+scope.getLong("protected")+" protected")
                        append("\nVisibility figures below describe the candidate before the region lock.")
                    }
                    shotEvidence.optJSONObject("surface")?.let{surface->
                        append("\n3D "+surface.getString("id").take(6)+" · ")
                        if(surface.getLong("sampled")==0L)append("no visible face samples")
                        else append(surface.getLong("unblocked").toString()+" of "+surface.getLong("sampled")+" samples unblocked")
                    }
                    val stage=shotEvidence.optJSONArray("stage")
                    if(stage!=null)for(i in 0 until stage.length()){
                        val row=stage.getJSONObject(i)
                        append("\n"+row.getString("id").take(6)+" · ")
                        if(row.getLong("unblocked")==0L)append("no unblocked samples")
                        else append("first/last unblocked "+row.getInt("first")+" / "+row.getInt("last")+
                            " · "+row.getLong("unblocked")+" of "+row.getLong("sampled")+" samples")
                    }
                }
            }
        }catch(e:CancellationException){throw e}
        catch(e:Exception){message=e.message?:"Saved animation unavailable";picture=null}
        finally{signal.cancel();if(playback>0&&currentCoroutineContext().isActive)running=false}
    }
    Row{
        if(running)TextButton(onClick={running=false;playback++;message="Preview stopped"}){Text("Stop preview")}
        else {
            TextButton(enabled=enabled,onClick={onlyShot=null;running=true;playback++}){Text("Play saved take")}
            TextButton(enabled=enabled,onClick={onlyShot=shot;running=true;playback++}){Text("Play saved shot")}
        }
    }
    picture?.let{Image(it.asImageBitmap(),"Saved Animation frame",Modifier.fillMaxWidth().aspectRatio(it.width.toFloat()/it.height))}
    if(message.isNotBlank())Text(message,style=MaterialTheme.typography.bodySmall)
}
