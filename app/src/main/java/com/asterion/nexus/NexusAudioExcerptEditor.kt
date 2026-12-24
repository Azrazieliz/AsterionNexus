package com.asterion.nexus

import android.media.AudioAttributes
import android.media.AudioFormat
import android.media.AudioTrack
import android.net.Uri
import android.os.CancellationSignal
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.ViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.ViewModelStoreOwner
import androidx.lifecycle.compose.LocalLifecycleOwner
import com.asterion.nexus.NexusAudioExcerpt.Kind
import kotlinx.coroutines.*

/** Rotation may overlap either document picker. Keep only the edited
 * interval and its digest in this activity, no saved-state PCM, permission
 * token, background worker, acquisition, or implicit evaluation grant. */
internal class NexusAudioExcerptDraft : ViewModel() {
    var open by mutableStateOf(false)
    var kind by mutableStateOf(Kind.SOUND)
    var start by mutableStateOf("")
    var inMs by mutableStateOf(false)
    var frames by mutableStateOf(NexusVoiceIntake.FRAMES.toString())
    var source by mutableStateOf<Uri?>(null)
    var clip by mutableStateOf<NexusAudioExcerpt.Clip?>(null)
    var selecting by mutableStateOf(false)
    var saving by mutableStateOf<NexusAudioExcerpt.Clip?>(null)
    var message by mutableStateOf("")
    var protected:List<Uri> = emptyList()

    fun clearReview(){clip=null;message=""}
    fun begin(first:Kind,originals:List<Uri>){
        clearReview()
        source=null;kind=first;protected=originals.toList()
        selecting=false;saving=null;start="";inMs=false;frames=first.size.toString()
        open=true
    }
    fun close(){
        open=false;source=null;protected=emptyList();saving=null;selecting=false
        clearReview()
    }
    override fun onCleared(){close()}
}

@Composable
internal fun rememberAudioDraft(profile:String):NexusAudioExcerptDraft {
    val owner=LocalContext.current as? ViewModelStoreOwner
    return remember(owner,profile){
        if(owner==null)NexusAudioExcerptDraft()
        else ViewModelProvider(owner)["local-audio-excerpt:"+profile,NexusAudioExcerptDraft::class.java]
    }
}

private fun localLabel(uri:Uri)=uri.lastPathSegment.orEmpty().substringAfterLast('/').filterNot{
    it.isISOControl()||it in '\u202a'..'\u202e'||it in '\u2066'..'\u2069'
}.take(120).ifBlank{"Selected document"}

private suspend fun listen(app:android.content.Context,clip:NexusAudioExcerpt.Clip){
    val bytes=clip.wave()
    val rate=clip.range.kind.rate
    val track=AudioTrack.Builder().setAudioAttributes(AudioAttributes.Builder()
        .setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build())
        .setAudioFormat(AudioFormat.Builder().setEncoding(AudioFormat.ENCODING_PCM_16BIT)
            .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO).setSampleRate(rate).build())
        .setBufferSizeInBytes(bytes.size-44).setTransferMode(AudioTrack.MODE_STATIC).build()
    try{
        check(track.write(bytes,44,bytes.size-44)==bytes.size-44)
        check(!com.openlocal.office.core.FgApplicationAudio.muted(app))
        currentCoroutineContext().ensureActive()
        track.play()
        delay(clip.range.count*1000L/rate+100L)
    }finally{track.release()}
}

@Composable internal fun NexusAudioExcerptEditor(draft:NexusAudioExcerptDraft,protect:(Uri)->Unit,
    preview:NexusAudioStudySheet.Preview? = null){
    val app=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    val lifecycle=LocalLifecycleOwner.current.lifecycle
    var active by remember{mutableStateOf<CancellationSignal?>(null)}
    var listening by remember{mutableStateOf<Job?>(null)}
    fun stop(){
        if(active!=null)draft.message=if(draft.clip==null)"Stopped. Review the interval again."
            else "Saving stopped. The new file may be incomplete. Choose a new empty destination to retry."
        active?.cancel()
        listening?.cancel()
    }
    DisposableEffect(lifecycle){
        val observer=LifecycleEventObserver{_,event->if(event==Lifecycle.Event.ON_STOP)stop()}
        lifecycle.addObserver(observer)
        onDispose{lifecycle.removeObserver(observer);stop()}
    }
    val idle=active==null&&listening==null&&!draft.selecting&&draft.saving==null
    BackHandler{if(idle)draft.close()else stop()}

    val open=rememberLauncherForActivityResult(remember{NexusGenesisDocument()}){uri->
        val expected=draft.selecting
        draft.selecting=false
        if(expected&&draft.open&&uri!=null&&active==null){
            draft.source=uri;draft.clearReview();draft.start=""
        }
    }
    val save=rememberLauncherForActivityResult(remember{NexusNewStudyDocument("audio/wav")}){destination->
        val reviewed=draft.saving
        val source=draft.source
        draft.saving=null
        if(reviewed!=null&&source!=null&&draft.open&&draft.clip===reviewed&&active==null){
            if(destination==null)draft.message="Choose a new, empty document on device storage."
            else{
                val signal=CancellationSignal()
                val protected=draft.protected
                active=signal
                draft.message="Rechecking the source, then saving and reopening the new WAV…"
                scope.launch{
                    try{
                        withContext(Dispatchers.IO){
                            require(NexusCreatorWriting.local(app,destination))
                            NexusAudioExcerpt.write(app,source,reviewed,destination,protected,signal)
                        }
                        signal.throwIfCanceled()
                        if(draft.open&&draft.clip===reviewed&&draft.source==source&&active===signal){
                            protect(destination)
                            draft.protected=protected+destination
                            draft.message="Saved and verified "+localLabel(destination)+". No learning or review was started."
                        }
                    }catch(e:CancellationException){signal.cancel();throw e}
                    catch(_:Exception){if(active===signal)draft.message=
                        "Could not confirm both the original and the new WAV. The destination may be incomplete. Review again and choose a new empty local file."}
                    finally{if(active===signal)active=null}
                }
            }
        }
    }
    fun review(){
        val source=draft.source?:return
        if(!idle)return
        val range=try{NexusAudioExcerpt.range(draft.kind,draft.start,draft.inMs,draft.frames)}
            catch(e:IllegalArgumentException){draft.message=e.message?:"Check the frame range.";return}
        draft.clearReview()
        val signal=CancellationSignal();active=signal
        draft.message="Checking the complete original and the selected frames…"
        scope.launch{
            try{
                val clip=withContext(Dispatchers.IO){NexusAudioExcerpt.review(app,source,range,signal)}
                signal.throwIfCanceled()
                if(draft.open&&draft.source==source&&active===signal){draft.clip=clip;draft.message=""}
            }catch(e:CancellationException){signal.cancel();throw e}
            catch(e:Exception){if(active===signal)draft.message=when{
                signal.isCanceled->"Stopped. Review the same interval to continue."
                e is IllegalArgumentException->e.message?:"Check the source and selected interval."
                else->"Could not read the entire local WAV. Choose a complete original again."
            }}
            finally{if(active===signal)active=null}
        }
    }

    OutlinedCard(Modifier.fillMaxWidth()){
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
            TextButton(enabled=idle,onClick=draft::close){Text("‹  Return to signed studies")}
            Text("Make a study excerpt",style=MaterialTheme.typography.titleLarge)
            Text("Use only recordings you may copy and study. Never select held-out material. The original stays untouched. A new WAV is not permission to learn.")
            if(draft.kind!=Kind.SOUND)Row(horizontalArrangement=Arrangement.spacedBy(8.dp)){
                for(kind in if(draft.kind.rate==48000)listOf(Kind.SPEECH_48K,Kind.SINGING_48K)else listOf(Kind.SPEECH,Kind.SINGING))FilterChip(draft.kind==kind,onClick={
                    draft.kind=kind;draft.frames=kind.size.toString();draft.clearReview()
                },label={Text(kind.title)},enabled=idle)
            }
            Text("Choose a longer ${draft.kind.channels}-channel PCM16 WAV at ${draft.kind.rate} Hz with a standard 44-byte header. No resampling or padding.")
            OutlinedButton(enabled=idle,onClick={
                draft.selecting=true
                try{open.launch(arrayOf("audio/*","application/octet-stream"))}
                catch(_:Exception){draft.selecting=false;draft.message="No local document picker is available."}
            }){Text(if(draft.source==null)"Choose recording" else "Change recording")}
            draft.source?.let{Text(localLabel(it))}
            Row{
                Checkbox(draft.inMs,{draft.inMs=it;draft.start="";draft.clearReview()},enabled=idle)
                Text("Start in whole milliseconds instead of frames")
            }
            OutlinedTextField(draft.start,{draft.start=it;draft.clearReview()},enabled=idle,singleLine=true,
                label={Text(if(draft.inMs)"Start in ms · from zero" else "First frame · from zero")})
            if(draft.kind.variable)OutlinedTextField(draft.frames,{draft.frames=it;draft.clearReview()},
                enabled=idle,singleLine=true,label={Text("Frames · 1–${draft.kind.size}")})
            else Text("Length: ${draft.kind.size} frames · ${1000*draft.kind.size/draft.kind.rate} ms")
            OutlinedButton(enabled=idle&&draft.source!=null&&draft.start.isNotBlank(),onClick=::review){Text("Review interval")}
            draft.clip?.let{clip->
                Text("Frames ${clip.range.first} to ${clip.range.end-1} inclusive, out of ${clip.originalFrames}.")
                if(clip.pcmPeak==0)Text("This selection is silent.",color=MaterialTheme.colorScheme.error)
                val playbackAudio=rememberNexusPlaybackAudio{listening?.cancel()}
                NexusAudioRecovery(playbackAudio)
                TextButton(enabled=idle&&playbackAudio.audible,onClick={
                    listening=scope.launch{
                        try{withContext(Dispatchers.IO){listen(app,clip)}}
                        catch(e:CancellationException){throw e}
                        catch(_:Exception){draft.message="This device could not play the excerpt."}
                        finally{listening=null}
                    }
                }){Text("Play this excerpt once")}
                preview?.let { Text(it.excerptLabel(clip.range.kind, clip.sha, System.currentTimeMillis())) }
                Text("Keep the full original’s fingerprint in the signed lineage. The excerpt has its own fingerprint. Performer consent is separate.")
                SelectionContainer{Text("Original SHA-256\n${clip.originalSha}\nNew WAV SHA-256\n${clip.sha}",style=MaterialTheme.typography.bodySmall)}
                Button(enabled=idle,onClick={
                    draft.saving=clip
                    try{save.launch("${clip.range.kind.title}-${clip.range.first}-${clip.sha.take(12)}.wav")}
                    catch(_:Exception){draft.saving=null;draft.message="Could not open the local save picker."}
                }){Text("Save as a new local WAV")}
            }
            if(active!=null||listening!=null)TextButton(onClick=::stop){Text("Stop")}
            if(draft.message.isNotBlank())Text(draft.message)
        }
    }
}
