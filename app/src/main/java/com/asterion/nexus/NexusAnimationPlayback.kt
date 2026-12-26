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
@Composable internal fun AnimationPlayback(pin:NexusPrivateReviewSource.Binding,plan:String,shot:Int,enabled:Boolean,
        draft:NexusAnimationDraft.Saved?=null,repeatCut:NexusAnimationLoop.Artifact?=null,
        soundExpected:Boolean=false,expectedSaved:NexusIntegratedResults.Saved?=null,
        expectedSelection:NexusDirectorResultOpen.Selection?=null,
        onVerifiedShot:((NexusAnimationEditorial.View)->Unit)?=null){
    // Changing the selected cut can leave the plan unchanged. Dispose the old
    // audio session, decoder, observer, displayed frame and completion message
    // together, without auto-playing the newly selected source.
    key(pin,plan,shot,draft?.receipt,repeatCut?.edit,repeatCut?.sha,expectedSaved,expectedSelection){
        BoundAnimationPlayback(pin,plan,shot,enabled,draft,repeatCut,soundExpected,expectedSaved,expectedSelection,onVerifiedShot)
    }
}

@Composable private fun BoundAnimationPlayback(pin:NexusPrivateReviewSource.Binding,plan:String,shot:Int,enabled:Boolean,
        draft:NexusAnimationDraft.Saved?,repeatCut:NexusAnimationLoop.Artifact?,soundExpected:Boolean,
        expectedSaved:NexusIntegratedResults.Saved?,expectedSelection:NexusDirectorResultOpen.Selection?,onVerifiedShot:((NexusAnimationEditorial.View)->Unit)?){
    val app=LocalContext.current.applicationContext
    var playback by remember(plan){mutableIntStateOf(0)}
    var running by remember(plan){mutableStateOf(false)}
    var selection by remember(plan){mutableStateOf(NexusAnimationPreviewRequest())}
    var picture by remember(plan){mutableStateOf<Bitmap?>(null)}
    var message by remember(plan){mutableStateOf("")}
    // Hashing an APNG or MOV can outlive a composition for minutes. Stop
    // its actual IO loop, not just the coroutine waiting for the result.
    val signal=remember(plan,playback,enabled){CancellationSignal()}
    val liveSignal by rememberUpdatedState(signal)
    DisposableEffect(signal){onDispose{signal.cancel()}}
    var soundRequired by remember(plan,draft,repeatCut,soundExpected){mutableStateOf(soundExpected)}
    var activeMix by remember(plan,playback,enabled){mutableStateOf(false)}
    val audio=rememberNexusPlaybackAudio{
        if(running&&activeMix){
            liveSignal.cancel();running=false;playback++
            message="Sound playback stopped. Replay the take to check the timed mix."
        }
    }
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    DisposableEffect(lifecycle,plan){
        val observer=LifecycleEventObserver{_,event->
            if(event==Lifecycle.Event.ON_PAUSE&&running){
                liveSignal.cancel();running=false;playback++;message="Preview stopped"
            }
        }
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer)}
    }
    LaunchedEffect(plan,playback,enabled){
        if(!enabled){running=false;return@LaunchedEffect}
        if(!running)return@LaunchedEffect
        val request=selection
        try{
            message=if(request.picturesOnly)"Verifying the retained pictures…" else "Verifying the retained animation…"
            val loop=repeatCut?.let{selected->withContext(Dispatchers.IO){
                require(selected.edit.plan==plan&&draft==null&&onVerifiedShot==null)
                NexusAnimationLoop.open(app,pin,selected.edit,signal).also{require(it.sha==selected.sha)}
            }}
            val saved=withContext(Dispatchers.IO){
                if(loop!=null)null else if(draft==null){
                    val result=NexusIntegratedResults.sequence(app,pin,plan)
                    check(expectedSaved==null||result.saved==expectedSaved){
                        "This saved animation changed. Reopen it from Saved results."
                    }
                    expectedSelection?.requireExact(result)
                    NexusIntegratedResults.verify(result.file,result.saved,signal)
                    result
                }else{
                    require(draft.plan==plan)
                    draft.verify{ensureActive();signal.throwIfCanceled()}
                    null
                }
            }
            val target=if(saved==null)null else request.shot
            val clock=saved?.codec?:loop?.codec?:checkNotNull(draft).codec
            val file=saved?.file?:loop?.file?:checkNotNull(draft).file
            val proof=saved?.digest?:loop?.digest?:checkNotNull(draft).digest()
            val passes=if(loop==null)1 else 2
            val start=if(target==null)0 else checkNotNull(saved).take.shots.take(target).sumOf{it.frames}
            val end=if(target==null)clock.count else start+checkNotNull(saved).take.shots[target].frames
            // A missing/unverified MOV must not hide an independently
            // verified APNG. Only the owner's explicit pictures-only choice
            // skips audio; a normal play/review still requires its exact mix.
            soundRequired=saved?.take?.cues?.isNotEmpty()==true
            val movie=request.soundtrack(soundRequired){
                val result=checkNotNull(saved)
                check(audio.canPlay()){"Unmute Nexus before previewing this take with sound."}
                val verified=try{
                    withContext(Dispatchers.IO){
                        NexusAnimationMovie.verified(NexusAnimationTakes.base(app,pin),result,signal)
                    }
                }catch(cancel:CancellationException){throw cancel}
                catch(cancel:android.os.OperationCanceledException){throw cancel}
                catch(failure:Exception){
                    throw java.io.IOException("The retained soundtrack could not be verified. The saved pictures are unchanged.",failure)
                }
                check(audio.canPlay()){"Unmute Nexus before previewing this take with sound."}
                verified
            }
            if(movie!=null)activeMix=true
            val rate=saved?.take?.mixRate?:48000
            val begin=if(movie==null)0L else E04Cue.tick(start,clock.fps,rate)
            val stop=if(movie==null)0L else E04Cue.tick(end,clock.fps,rate)
            var shown=0L
            withContext(Dispatchers.Default){
                val mixClock=movie?.let{
                    require(stop>begin){"Choose a longer section for sound playback"}
                    val track=checkNotNull(saved).record.getJSONObject("movie")
                    val pcm=NexusAnimationPreviewPcm(begin,stop-begin,track.getLong("audioOffset"),track.getLong("audioFrames"))
                    NexusAnimationMixClock(it,pcm,rate)
                }
                mixClock.use{mix->
                  coroutineScope{
                    var origin=0L
                    for(pass in 0 until passes)clock.open(file,proof).use{reader->
                    repeat(clock.count){n->
                        ensureActive()
                        signal.throwIfCanceled()
                        val rgba=reader.next()
                        if(n<start||n>=end)return@repeat
                        val first=n==start&&pass==0
                        val ordinal=pass.toLong()*(end-start)+n-start
                        val due=origin+NexusAnimationPreviewPcm.milliseconds(ordinal,clock.fps)
                        val now=SystemClock.elapsedRealtime()
                        // Drop presentation frames only. Every stored frame
                        // is still decoded and verified, including the tail.
                        if(mix!=null&&!first){
                            val position=mix.await(E04Cue.tick(n,clock.fps,rate)-begin)
                            if(n>start&&n+1<end&&position>=E04Cue.tick(n+1,clock.fps,rate)-begin)return@repeat
                        }else if(mix==null&&!first&&n>start&&n+1<end&&
                            now>=origin+NexusAnimationPreviewPcm.milliseconds(ordinal+1L,clock.fps,true))return@repeat
                        val pixels=IntArray(rgba.size/4){i->
                            val j=i*4
                            ((rgba[j+3].toInt() and 255) shl 24) or ((rgba[j].toInt() and 255) shl 16) or
                                ((rgba[j+1].toInt() and 255) shl 8) or (rgba[j+2].toInt() and 255)
                        }
                        val frame=Bitmap.createBitmap(pixels,clock.w,clock.h,Bitmap.Config.ARGB_8888)
                        if(first)mix?.prepare(signal::throwIfCanceled)
                        if(!first&&mix==null)delay((due-SystemClock.elapsedRealtime()).coerceAtLeast(0))
                        withContext(Dispatchers.Main){
                            if(first){
                                signal.throwIfCanceled()
                                if(mix!=null){
                                    check(!com.openlocal.office.core.FgApplicationAudio.muted(app)){
                                        "Unmute Nexus before previewing this take with sound."
                                    }
                                    mix.play()
                                }
                                origin=SystemClock.elapsedRealtime()
                            }
                            picture=frame
                            message="Frame ${n+1} / ${clock.count} · ${clock.w} × ${clock.h} · ${clock.fps} fps"
                            shown++
                        }
                        if(first&&mix!=null)launch{mix.stream(signal::throwIfCanceled)}
                    }
                    reader.finish()
                    }
                    if(mix!=null)mix.finish() else{
                        // The last frame owns its full authored interval.
                        val endMillis=NexusAnimationPreviewPcm.milliseconds(passes.toLong()*(end-start),clock.fps,true)
                        delay((origin+endMillis-SystemClock.elapsedRealtime()).coerceAtLeast(0L))
                    }
                  }
                }
            }
            signal.throwIfCanceled()
            if(movie!=null)check(audio.canPlay()){"Playback was interrupted. Play again to check the timed mix."}
            if(saved!=null&&target!=null&&request.mayCreditCut(shown))onVerifiedShot?.invoke(NexusAnimationEditorial.View(
                target,end-start,Math.toIntExact(shown),saved.saved.sha,movie!=null))
            message=buildString{
                append("Checked all ${clock.count} frames · displayed $shown of ${(end-start).toLong()*passes} · ")
                if(loop!=null)append("two passes · ")
                append(when{
                    request.picturesOnly->"pictures only · audio not checked"
                    movie==null->"no audio"
                    else->"timed stereo"
                })
                if(draft!=null)append(" · private shot draft · "+draft.gaps+" uncovered samples")
                if(target!=null&&saved!=null){
                    val shotEvidence=saved.record.getJSONArray("shotEvidence").getJSONObject(target)
                    shotEvidence.optJSONObject("matchedDraft")?.let{
                        append("\nFirst "+it.getInt("frames")+" frames match the retained draft exactly.")
                    }
                    shotEvidence.optJSONObject("transport")?.let{guide->
                        append("\nDrawing guidance · "+guide.getLong("moving")+" moving matches · ")
                        if(guide.getLong("changed")==0L)append("no change to ordinary guidance")
                        else append(guide.getLong("changed").toString()+" changed feature values before generation")
                    }
                    shotEvidence.optJSONObject("repair")?.let{scope->
                        append("\n"+scope.getLong("changed")+" changed pixels · "+scope.getLong("protected")+" protected")
                        append("\nVisibility figures below describe the candidate before the region lock.")
                    }
                    shotEvidence.optJSONObject("generalRig")?.let{model->append("\n3D · actual animated GLB and native material projection · "+model.getString("sha256").take(12))}
                    shotEvidence.optJSONObject("surface")?.let{surface->
                        append("\n3D "+surface.getString("id").take(6)+" · ")
                        surface.getJSONObject("placement").optJSONObject("skin")?.let{skin->
                            append(skin.getInt("joints").toString()+" pivots · "+skin.getJSONArray("keys").length()+" keys · ")
                            skin.optJSONObject("morph")?.let{append("vertex "+it.getInt("vertex")+" · "+it.getJSONArray("keys").length()+" shape keys · ")}
                            surface.optJSONObject("shapeSound")?.let{append("linked to "+it.getString("profile")+" cue · ")}
                            surface.optJSONObject("tracking")?.let{append("tracked vertex "+it.getInt("vertex")+" · ")}
                        }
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
                        row.optJSONObject("joint")?.let{joint->
                            append(" · hinged to "+joint.getString("parent").take(6)+" throughout "+joint.getInt("frames")+" frames")
                            row.optJSONObject("swing")?.let{motion->
                                append(" · swing %.1f°".format(motion.getDouble("peakDegrees")))
                                if(motion.getInt("limitFrames")>0)append(" · stop reached on "+motion.getInt("limitFrames")+" frames")
                            }
                        }
                        row.optJSONObject("hold")?.let{hold->
                            append(" · held "+hold.getInt("held")+" frames · max size factor %.3f".format(hold.getDouble("peakFactor")))
                        }
                    }
                }
            }
        }catch(e:CancellationException){throw e}
        catch(e:Exception){if(!signal.isCanceled){message=e.message?:"Saved animation unavailable";picture=null}}
        catch(_:OutOfMemoryError){picture=null;message="Free working memory before replaying this take. The saved files are unchanged."}
        finally{
            if(liveSignal===signal&&currentCoroutineContext().isActive)running=false
            signal.cancel()
        }
    }
    fun play(request:NexusAnimationPreviewRequest=NexusAnimationPreviewRequest()){
        selection=request;running=true;playback++
    }
    if(soundRequired)NexusAudioRecovery(audio)
    Row{
        if(running)TextButton(onClick={signal.cancel();running=false;playback++;message="Preview stopped"}){Text("Stop preview")}
        else if(repeatCut!=null)TextButton(enabled=enabled,onClick={play()}){Text("Play two loops")}
        else if(draft!=null)TextButton(enabled=enabled,onClick={play()}){Text("Play picture draft")}
        else {
            TextButton(enabled=enabled&&(!soundRequired||audio.audible),onClick={play()}){Text("Play saved take")}
            TextButton(enabled=enabled&&(!soundRequired||audio.audible),onClick={
                play(NexusAnimationPreviewRequest(shot=shot))
            }){Text("Play saved shot")}
        }
    }
    if(!running&&soundRequired&&draft==null&&repeatCut==null&&onVerifiedShot==null){
        TextButton(enabled=enabled,onClick={play(NexusAnimationPreviewRequest(picturesOnly=true))}){
            Text("Preview pictures only")
        }
    }
    picture?.let{Image(it.asImageBitmap(),"Saved Animation frame",Modifier.fillMaxWidth().aspectRatio(it.width.toFloat()/it.height))}
    if(message.isNotBlank())Text(message,style=MaterialTheme.typography.bodySmall)
}
