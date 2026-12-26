package com.asterion.nexus

import android.content.Context
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.MediaPlayer
import android.os.CancellationSignal
import android.util.AtomicFile
import androidx.compose.material3.*
import androidx.compose.runtime.*
import kotlinx.coroutines.*
import org.json.JSONObject
import java.io.File
import java.text.Normalizer
import java.util.Locale

/** No access to training evidence, evaluator credentials or release state.
 * Measurements describe this playback and the first submitted transcript
 * for these exact output bytes. A listener's prior exposure is unknowable. */
internal object NexusListeningReview {
    private val p=NexusCorpusProtocol
    class Trial(val source:File,val reference:String?,val acoustic:String,val receipt:String)
    private fun normalize(s:String):String{
        val value=Normalizer.normalize(s.lowercase(Locale.ROOT),Normalizer.Form.NFC)
            .replace(Regex("[^\\p{L}\\p{M}\\p{N}]+")," ").trim()
        require(value.codePointCount(0,value.length)<=2048){"Use at most 2,048 normalized characters for a listening review"}
        return value
    }
    fun requireReference(text:String){
        require(text.length<=8192&&normalize(text).isNotBlank()){"The intended words must contain letters or numbers and fit the listening review"}
    }
    private fun journal(c:Context,f:NexusIntegratedResults.Saved):AtomicFile {
        require(p.sha.matches(f.sha))
        return AtomicFile(File(c.noBackupFilesDir,"nexus-listener-"+f.sha+".json"))
    }
    @Synchronized fun prior(c:Context,f:NexusIntegratedResults.Saved,trial:Trial):JSONObject?{
        val dest=journal(c,f)
        if(!dest.baseFile.exists()&&!File(dest.baseFile.path+".bak").exists())return null
        return dest.openRead().use{
            require(it.channel.size() in 1..8192)
            JSONObject(it.readBytes().toString(Charsets.UTF_8)).also{row->
                require(row.getString("wav")==f.sha&&row.getString("schema")=="nexus.listener-observation/1")
                require(row.getString("reference")==p.digest(checkNotNull(trial.reference))){"The same WAV already has a different listening reference"}
            }
        }
    }
    fun open(c:Context,f:NexusIntegratedResults.Saved,signal:CancellationSignal):Trial{
        val results=NexusIntegratedResults
        val (item,file)=results.resolve(c,results.uri(c,f))
        require(item==f&&f.profile=="E06"&&f.mime=="audio/wav")
        results.verify(file,f,signal)
        val receipt=File(file.parentFile,"receipt.json")
        require(receipt.canonicalFile==receipt&&NexusJournalWire.admitLocal(receipt.length()))
        val raw=receipt.readBytes()
        val r=JSONObject(raw.toString(Charsets.UTF_8))
        val data=r.getJSONObject("nativeResult")
        require(data.getString("schema")=="nexus.vocal-phrases/1"&&data.getString("revision")==r.getString("revision")&&
            data.getString("executable")==r.getString("executableSha256")&&r.getString("id")==f.id&&
            r.getJSONArray("files").getJSONObject(0).getString("sha256")==f.sha)
        val words=if(data.has("listeningReference"))data.getString("listeningReference").also(::requireReference)else null
        val phrases=NexusVoiceTimeline.open(c,data,signal::throwIfCanceled)
        var notes=0;var heard=0;var absolute=0.0;var worst=0.0
        for(i in 0 until phrases.size){
            signal.throwIfCanceled()
            val a=phrases.row(i).optJSONArray("noteObservations")?:continue
            for(j in 0 until a.length()){
                notes++
                val note=a.getJSONObject(j)
                if(note.getString("state")!="periodic")continue
                val delta=kotlin.math.abs(note.getDouble("errorCents"))
                require(delta.isFinite())
                absolute+=delta;worst=maxOf(worst,delta);heard++
            }
        }
        val stats=if(notes==0)"No note observations retained." else "Pitch measurable for $heard of $notes notes. "+
            if(heard==0)"No reliable period." else "Mean absolute difference ${(absolute/heard).toInt()} cents, largest ${worst.toInt()} cents. Central windows only."
        return Trial(file,words,stats,p.hex(java.security.MessageDigest.getInstance("SHA-256").digest(raw)))
    }

    // Exact Levenshtein cost with rolling rows. Empty transcripts represent
    // complete omission and are included in the denominator.
    private fun <T> edits(goal:List<T>,heard:List<T>,signal:CancellationSignal):Int {
        var row=IntArray(heard.size+1){it}
        var next=IntArray(row.size)
        for(i in goal.indices){
            signal.throwIfCanceled()
            next[0]=i+1
            for(j in heard.indices)next[j+1]=minOf(row[j+1]+1,next[j]+1,row[j]+if(goal[i]==heard[j])0 else 1)
            val swap=row;row=next;next=swap
        }
        return row.last()
    }
    private fun points(text:String):List<Int>{
        val out=ArrayList<Int>()
        var i=0
        while(i<text.length){
            val point=text.codePointAt(i)
            if(point!=32)out.add(point)
            i+=Character.charCount(point)
        }
        return out
    }
    fun score(c:Context,f:NexusIntegratedResults.Saved,trial:Trial,transcript:String,signal:CancellationSignal):JSONObject{
        val again=open(c,f,signal)
        require(again.receipt==trial.receipt&&again.source==trial.source)
        val ref=checkNotNull(again.reference)
        val a=normalize(ref);val z=normalize(transcript)
        val first=a.split(' ');val second=if(z.isBlank())emptyList()else z.split(' ')
        val letters=points(a)
        val record=JSONObject().put("schema","nexus.listener-observation/1").put("wav",f.sha)
            .put("receipt",trial.receipt).put("reference",p.digest(ref)).put("firstSubmitted",System.currentTimeMillis())
            .put("wordEdits",edits(first,second,signal)).put("words",first.size)
            .put("scalarEdits",edits(letters,points(z),signal)).put("scalars",letters.size)
            .put("listenerIndependenceAuthenticated",false).put("qualification",false)
        synchronized(this){
            signal.throwIfCanceled()
            prior(c,f,again)?.let{return it}
            val dest=journal(c,f)
            val out=dest.startWrite()
            try{out.write(p.utf8(record.toString()));dest.finishWrite(out)}
            catch(t:Throwable){dest.failWrite(out);throw t}
            return checkNotNull(prior(c,f,again))
        }
    }
}

@Composable
internal fun NexusVoiceReview(c:Context,f:NexusIntegratedResults.Saved){
    var expanded by remember(f){mutableStateOf(false)}
    TextButton(onClick={expanded=!expanded}){Text(if(expanded)"Close voice review" else "Pitch and listening review")}
    if(!expanded)return
    val scope=rememberCoroutineScope()
    val signal=remember(f){CancellationSignal()}
    val ledger=NexusListeningReview
    var trial by remember(f){mutableStateOf<NexusListeningReview.Trial?>(null)}
    var saved by remember(f){mutableStateOf<JSONObject?>(null)}
    var playing by remember(f){mutableStateOf<MediaPlayer?>(null)}
    var heard by remember(f){mutableStateOf(false)}
    var transcription by remember(f){mutableStateOf("")}
    var blank by remember(f){mutableStateOf(false)}
    var status by remember(f){mutableStateOf("Checking retained audio")}
    var busy by remember(f){mutableStateOf(false)}
    val manager=remember(c){c.getSystemService(AudioManager::class.java)}
    var focus by remember(f){mutableStateOf<AudioFocusRequest?>(null)}
    fun stop(){
        val player=playing;playing=null
        runCatching{player?.release()}
        val request=focus;focus=null
        if(request!=null)runCatching{manager?.abandonAudioFocusRequest(request)}
    }
    DisposableEffect(f){onDispose{signal.cancel();stop()}}
    LaunchedEffect(f){
        try{
            val (opened,prior)=withContext(Dispatchers.IO){
                val value=ledger.open(c,f,signal)
                value to if(value.reference!=null)ledger.prior(c,f,value)else null
            }
            trial=opened;saved=prior;status=""
        }catch(e:CancellationException){throw e}
        catch(e:Exception){status=e.message?:"Audio review unavailable"}
    }
    if(status.isNotEmpty())Text(status)
    val current=trial?:return
    Text(current.acoustic)
    if(current.reference==null){
        Text("No listening reference saved with this recording.")
        return
    }
    val result=saved
    if(result!=null){
        Text("First submitted transcription · ${result.getInt("wordEdits")} word edits for ${result.getInt("words")} reference words · ${result.getInt("scalarEdits")} character edits for ${result.getInt("scalars")} reference characters.")
        Text("Counts use lowercase NFC text, punctuation as separators and Unicode characters excluding spaces. Word boundaries may be unsuitable for unspaced languages. Listener independence is unverified. These counts cannot authorize activation.")
        return
    }
    Text("Ask a listener unfamiliar with the script to play the entire recording here. The first submission for these audio bytes is retained as edit counts. The intended text stays hidden and the typed transcript is discarded.")
    val audio=rememberNexusPlaybackAudio{
        if(playing!=null){stop();status="Playback interrupted. Play the entire recording to complete this listen."}
    }
    NexusAudioRecovery(audio)
    if(playing==null)Button(enabled=!busy&&audio.audible,onClick={
        try{
            check(audio.canPlay())
            val player=MediaPlayer()
            playing=player
            val attributes=AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            val request=AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT)
                .setAudioAttributes(attributes).setOnAudioFocusChangeListener{change->
                    if(change<0&&playing===player){stop();status="Interrupted by another app. Replay to complete this listen."}
                }.build()
            check(manager?.requestAudioFocus(request)==AudioManager.AUDIOFOCUS_REQUEST_GRANTED)
            focus=request
            player.setAudioAttributes(attributes)
            status=""
            current.source.inputStream().use{player.setDataSource(it.fd)}
            player.setOnErrorListener{mp,_,_->
                if(playing===mp){stop();status="Playback failed. No observation recorded."}
                true
            }
            player.setOnPreparedListener{mp->
                if(playing===mp)try{check(audio.canPlay());mp.start()}
                catch(_:Exception){stop();status="Cannot start playback."}
            }
            player.setOnCompletionListener{mp->
                if(playing===mp){
                    val complete=audio.canPlay()&&focus===request
                    stop()
                    if(complete){heard=true;status=""}
                    else status="Playback interrupted. Replay to complete this listen."
                }
            }
            player.prepareAsync()
        }catch(_:Exception){stop();status="Playback unavailable. Check Nexus audio and try again."}
    }){Text("Play hidden-script recording")}
    else TextButton(onClick={stop()}){Text("Stop playback")}
    if(heard){
        OutlinedTextField(transcription,{transcription=it.take(8192);blank=false},enabled=!busy,minLines=2,
            label={Text("What words did you hear?")})
        if(transcription.isBlank())TextButton(enabled=!busy,onClick={blank=!blank}){
            Text(if(blank)"Cancel complete omission" else "I could not make out any words")
        }
        Button(enabled=playing==null&&!busy&&(blank||transcription.isNotBlank()),onClick={
            busy=true
            val draft=transcription
            scope.launch{
                try{
                    saved=withContext(Dispatchers.Default){ledger.score(c,f,current,draft,signal)}
                    transcription="";status=""
                }catch(e:CancellationException){throw e}
                catch(e:Exception){status=e.message?:"Could not retain listening observation"}
                finally{busy=false}
            }
        }){Text("Record first transcription")}
    }
}
