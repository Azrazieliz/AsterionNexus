package com.asterion.nexus

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.CancellationSignal
import android.os.PowerManager
import android.os.SystemClock
import android.system.Os
import android.system.StructStat
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import java.io.File
import java.util.Locale
import kotlin.math.roundToLong
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow

/** Private review of the exact file. No result, evaluator or release state is written. */
private object SoundResultEvidence {
    class ThermalHold:IllegalStateException("The phone is too warm to continue measuring audio. Retry after it cools.")
    class Side(val record:NexusIntegratedResults.Saved,val source:File,val modified:Long,
               val identity:StructStat,val measured:NexusResultSamples.FullWave){
        fun sameFile(now:StructStat)=now.st_dev==identity.st_dev&&now.st_ino==identity.st_ino&&
            now.st_size==identity.st_size&&now.st_mtime==identity.st_mtime&&now.st_ctime==identity.st_ctime
        fun durationMs():Long=(measured.wave.seconds*1000.0).roundToLong()
        fun current(c:Context):File{
            val (row,actual)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,record))
            require(row==record&&actual==source&&actual.canonicalFile==actual&&
                actual.length()==record.bytes&&actual.lastModified()==modified&&sameFile(Os.stat(actual.path)))
            return actual
        }
    }
    fun read(c:Context,f:NexusIntegratedResults.Saved,signal:CancellationSignal,progress:(Float)->Unit):Side{
        require(f.profile in setOf("E05","E06")&&f.mime=="audio/wav")
        val (row,file)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,f))
        require(row==f)
        val power=c.getSystemService(PowerManager::class.java)
        var nextHeatCheck=0L
        fun check(){
            signal.throwIfCanceled()
            val now=SystemClock.elapsedRealtime()
            if(now>=nextHeatCheck){
                nextHeatCheck=now+750
                if(power!=null&&power.currentThermalStatus>=PowerManager.THERMAL_STATUS_SEVERE)throw ThermalHold()
            }
        }
        check()
        val modified=file.lastModified()
        val identity=Os.stat(file.path)
        require(identity.st_size==f.bytes)
        NexusIntegratedResults.verify(file,f,signal)
        val wave=NexusResultSamples.fullWave(file,192,::check){observed,total->
            progress((observed.toDouble()/total).toFloat())
        }
        return Side(f,file,modified,identity,wave).also{it.current(c)}
    }
}
private fun audioTime(ms:Long)=String.format(Locale.ROOT,"%.2f s",ms/1000.0)

@Composable
private fun MeasuredSignal(label:String,side:SoundResultEvidence.Side,scale:Long,at:Long){
    val wave=side.measured.wave
    Text(label+" · "+audioTime(side.durationMs())+" · "+wave.channels+" ch · "+wave.rate+" Hz",
        style=MaterialTheme.typography.labelMedium)
    Canvas(Modifier.fillMaxWidth().height(52.dp).background(NexusVisual.panel).semantics{
        contentDescription=label+" measured peak and RMS intervals over the full recording"
    }){
        val line=size.width*(side.durationMs().toDouble()/scale).coerceIn(0.0,1.0).toFloat()
        val step=line/wave.peaks.size
        drawLine(NexusVisual.border,Offset(0f,center.y),Offset(line,center.y))
        for(i in wave.peaks.indices){
            val x=(i+.5f)*step
            val hi=wave.peaks[i]*size.height*.47f
            val rms=side.measured.rms[i]*size.height*.47f
            drawLine(NexusVisual.muted,Offset(x,center.y-hi),Offset(x,center.y+hi),step*.62f)
            drawLine(NexusVisual.accent,Offset(x,center.y-rms),Offset(x,center.y+rms),step*.62f)
        }
        val marker=size.width*(at.toDouble()/scale).coerceIn(0.0,1.0).toFloat()
        drawLine(NexusVisual.accent,Offset(marker,0f),Offset(marker,size.height),1.5.dp.toPx())
    }
    Text(side.measured.fullScaleSamples.toString()+" samples at full scale · "+
        side.measured.framesPerChannel+" frames measured",style=MaterialTheme.typography.labelSmall,color=NexusVisual.muted)
}

/** One player and a common elapsed-time cursor. Stop, dismissal and focus
 * loss release the current playback rather than overlapping A and B. */
@Composable
internal fun NexusSoundResultReview(first:NexusIntegratedResults.Saved,second:NexusIntegratedResults.Saved?=null){
    val c=LocalContext.current.applicationContext
    val lifecycle=LocalLifecycleOwner.current
    val scope=rememberCoroutineScope()
    var expanded by remember(first,second){mutableStateOf(false)}
    TextButton(onClick={expanded=!expanded}){
        Text(if(expanded)"Close signal review" else if(second==null)"Measure the full waveform" else "Measure and listen A/B")
    }
    if(!expanded)return
    val tracker=remember(first,second){MutableStateFlow(0f)}
    val progress by tracker.collectAsState()
    var attempts by remember(first,second){mutableIntStateOf(0)}
    val signal=remember(first,second,attempts){CancellationSignal()}
    var measured by remember(signal){mutableStateOf<List<SoundResultEvidence.Side>?>(null)}
    var failed by remember(signal){mutableStateOf(false)}
    var message by remember(signal){mutableStateOf("")}
    var player by remember(signal){mutableStateOf<MediaPlayer?>(null)}
    var audioFocus by remember(signal){mutableStateOf<AudioFocusRequest?>(null)}
    var opening by remember(signal){mutableStateOf<Job?>(null)}
    var ready by remember(signal){mutableStateOf(false)}
    var at by rememberSaveable(first.sha,second?.sha){mutableLongStateOf(0L)}
    var half by remember(signal){mutableStateOf("")}
    var playbackEpoch by remember(signal){mutableIntStateOf(0)}
    var spectral by remember(signal){mutableStateOf<Pair<Long,List<NexusResultSamples.Spectrum>>?>(null)}
    var spectrumJob by remember(signal){mutableStateOf<Job?>(null)}
    val manager=remember(c){c.getSystemService(AudioManager::class.java)}
    val audio=remember{AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA).setContentType(AudioAttributes.CONTENT_TYPE_MUSIC).build()}

    fun stop(){
        playbackEpoch++
        val pending=opening;opening=null
        pending?.cancel()
        val old=player;player=null;ready=false
        if(old!=null)runCatching{old.release()}
        val focus=audioFocus;audioFocus=null
        if(focus!=null)runCatching{manager?.abandonAudioFocusRequest(focus)}
    }
    val playbackAudio=rememberNexusPlaybackAudio{
        if(player!=null||opening!=null){stop();message="Audio playback stopped."}
    }
    DisposableEffect(signal,lifecycle){
        val observer=LifecycleEventObserver{_,event->
            if(event==Lifecycle.Event.ON_STOP){
                stop();spectrumJob?.cancel()
                if(measured==null){signal.cancel();failed=true}
            }
        }
        lifecycle.lifecycle.addObserver(observer)
        onDispose{lifecycle.lifecycle.removeObserver(observer);stop();spectrumJob?.cancel();signal.cancel()}
    }
    LaunchedEffect(signal){
        tracker.value=0f
        try{
            measured=runInterruptible(Dispatchers.IO){
                val files=listOfNotNull(first,second)
                files.mapIndexed{i,f->
                    SoundResultEvidence.read(c,f,signal){amount->tracker.value=(i+amount)/files.size}
                }
            }
        }catch(e:CancellationException){throw e}
        catch(e:SoundResultEvidence.ThermalHold){failed=true;message=e.message.orEmpty()}
        catch(_:Exception){failed=true}
    }
    val bands=measured
    if(failed){
        Text(message.ifBlank{"The scan stopped or the exact WAV could not be verified. No new result was retained."},
            style=MaterialTheme.typography.bodySmall)
        TextButton(onClick={attempts++}){Text("Retry measurement")}
        return
    }
    if(bands==null){
        LinearProgressIndicator(progress={progress},modifier=Modifier.fillMaxWidth())
        Text(if(progress==0f)"Verifying the retained audio before reading samples…" else
            "Measuring all channels · "+(progress*100).toInt()+"%",style=MaterialTheme.typography.labelSmall)
        return
    }
    val longest=bands.maxOf{it.durationMs()}.coerceAtLeast(1L)
    val common=bands.minOf{it.durationMs()}.coerceAtLeast(1L)
    val position=at.coerceIn(0L,common)
    bands.forEachIndexed{i,side->MeasuredSignal(if(i==0)"A" else "B",side,longest,position)}
    Text(if(second==null)"Every PCM sample was measured. Bright bars show RMS; grey bars show peaks."
         else "Both graphs share an elapsed-time axis. A/B starts at the same position in the shared duration, not at aligned musical beats.",
        style=MaterialTheme.typography.labelSmall,color=NexusVisual.muted)
    fun play(i:Int){
        if(!playbackAudio.canPlay())return
        val start=position.takeUnless{it>=common}?:0L
        stop();at=start;message="";half=if(i==0)"A" else "B"
        val ticket=playbackEpoch
        val side=bands[i]
        val job=scope.launch(start=CoroutineStart.LAZY){
            try{
                val file=runInterruptible(Dispatchers.IO){signal.throwIfCanceled();side.current(c)}
                ensureActive()
                val mgr=checkNotNull(manager)
                val focus=AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                    .setAudioAttributes(audio).setOnAudioFocusChangeListener{
                        if(playbackEpoch==ticket&&it<0){
                            stop();message="Playback paused by another app."
                        }
                    }.build()
                require(mgr.requestAudioFocus(focus)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
                audioFocus=focus
                val created=MediaPlayer()
                player=created
                created.setAudioAttributes(audio)
                file.inputStream().use{
                    require(side.sameFile(Os.fstat(it.fd))&&file.lastModified()==side.modified)
                    created.setDataSource(it.fd)
                }
                fun begin(mp:MediaPlayer){
                    if(player!==mp)return
                    try{check(playbackAudio.canPlay());mp.start();ready=true}
                    catch(_:Exception){stop();message="The exact recording could not start."}
                }
                created.setOnPreparedListener{mp->
                    if(player===mp)try{
                        if(start==0L)begin(mp) else{
                            mp.setOnSeekCompleteListener{settled->begin(settled)}
                            mp.seekTo(start,MediaPlayer.SEEK_CLOSEST)
                        }
                    }catch(_:Exception){stop();message="The selected position is unavailable."}
                }
                created.setOnErrorListener{mp,_,_->
                    if(player===mp){stop();message="Playback failed. The recording was not changed."};true
                }
                created.setOnCompletionListener{mp->if(player===mp){at=common;stop()}}
                created.prepareAsync()
            }catch(e:CancellationException){throw e}
            catch(_:Exception){stop();message="Could not open the exact retained recording."}
            finally{if(opening===coroutineContext[Job])opening=null}
        }
        opening=job;job.start()
    }
    LaunchedEffect(player,ready){
        val current=player?:return@LaunchedEffect
        if(!ready)return@LaunchedEffect
        while(player===current){
            val head=runCatching{current.currentPosition.toLong()}.getOrNull()
            if(head==null){stop();break}
            at=head.coerceIn(0L,common)
            if(head>=common){stop();break}
            delay(70)
        }
    }
    Text("Position "+audioTime(position)+" of "+audioTime(common),style=MaterialTheme.typography.labelMedium)
    Slider(value=(position.toDouble()/common).toFloat(),onValueChange={
        if(opening!=null||player!=null)stop()
        at=(it*common).roundToLong().coerceIn(0L,common)
    },modifier=Modifier.semantics{contentDescription="Shared playback position"})
    NexusAudioRecovery(playbackAudio)
    Row(horizontalArrangement=Arrangement.spacedBy(6.dp)){
        OutlinedButton(enabled=playbackAudio.audible,onClick={play(0)}){Text(if(second==null)"Play from here" else "Play A")}
        if(second!=null)OutlinedButton(enabled=playbackAudio.audible,onClick={play(1)}){Text("Play B")}
        if(player!=null||opening!=null)TextButton(onClick={stop()}){Text("Stop "+half)}
    }
    TextButton(enabled=spectrumJob==null&&player==null&&opening==null,onClick={
        val cursor=position
        val job=scope.launch(start=CoroutineStart.LAZY){
            try{
                val observed=runInterruptible(Dispatchers.IO){bands.map{side->
                    NexusResultSamples.spectrum(side.current(c),cursor){
                        signal.throwIfCanceled()
                        if(Thread.currentThread().isInterrupted)throw InterruptedException("Spectral observation stopped")
                    }
                }}
                spectral=cursor to observed
            }catch(e:CancellationException){throw e}
            catch(_:Exception){message="Tone probes are unavailable at this point."}
            finally{if(spectrumJob===coroutineContext[Job])spectrumJob=null}
        }
        spectrumJob=job;job.start()
    }){Text(if(spectrumJob==null)"Measure tone probes at this point" else "Measuring tone probes…")}
    spectral?.let{(cursor,observed)->
        Text("Hann-windowed PCM around "+audioTime(cursor)+" · levels relative to full scale (dBFS).",
            style=MaterialTheme.typography.labelSmall)
        observed.forEachIndexed{i,row->
            val detail=row.tones.joinToString("  ·  "){it.hz.toString()+" Hz "+
                String.format(Locale.ROOT,"%.1f",it.dbfs)+" dB"}
            Text((if(i==0)"A " else "B ")+audioTime(row.fromMs)+" to "+audioTime(row.untilMs)+
                " · "+detail.ifBlank{"No probe frequencies fit this frame rate and window."},
                style=MaterialTheme.typography.labelSmall,color=NexusVisual.muted)
        }
    }
    if(message.isNotEmpty())Text(message,style=MaterialTheme.typography.bodySmall,color=NexusVisual.muted)
}
