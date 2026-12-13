package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest

/** The producer owns phonology, performance and waveform synthesis. The
 * host assembles explicit phrase breaks from verified exported samples. */
internal object NexusVoicePhrases {
    private val p=NexusCorpusProtocol
    private val store=NexusIntegratedExecutables
    private const val MAX=256L shl 20
    private fun phrase(line:String):JSONObject{
        val fields=line.split('|').map{it.trim()}
        require(fields.size in 1..4)
        val text=if(fields.size==1)fields[0]else fields[1]
        val locale=if(fields.size==1)"" else fields[0]
        require(text.isNotBlank())
        fun words(index:Int)=fields.getOrNull(index).orEmpty().split(Regex("\\s+")).filter{it.isNotBlank()}
        val phones=words(2).map{it.toInt().also{n->require(n>0)}}
        val notes=words(3).map{item->
            val pair=item.split('/')
            require(pair.size==2)
            JSONObject().put("frequency_hz",pair.first().toDouble().also{require(it.isFinite()&&it>=1)})
                .put("samples",pair.last().toInt().also{require(it>0)})
        }
        require(phones.isEmpty()||locale.isNotEmpty())
        require(notes.isEmpty()||phones.size==notes.size)
        return JSONObject().put("language",locale).put("text",text).put("phones",JSONArray(phones)).put("notes",JSONArray(notes))
    }
    fun produce(c:Context,pin:NexusPrivateReviewSource.Binding,script:String,seed:String,gapMs:Int,character:JSONObject?,listening:Boolean,
                signal:CancellationSignal,progress:(String)->Unit)=store.learningLease(c,pin.profile){
        require(pin.kind=="integrated"&&pin.profile=="E06"&&gapMs in 0..5000&&seed.isNotBlank())
        require(p.utf8(script).size<=131072)
        val lines=script.lines().filter{it.isNotBlank()}.map(::phrase)
        require(lines.isNotEmpty()&&lines.size<=1024)
        val reference=if(listening)lines.joinToString(" "){it.getString("text")}.also{
            NexusListeningReview.requireReference(it)
        }else null
        val knowledge=NexusVisualKnowledge.production(c,"E06",listOfNotNull(character),signal)
        val identity=JSONObject().put("revision",pin.revision).put("executable",pin.sha)
            .put("schema","nexus.vocal-phrases/1").put("scriptDigest",p.digest(script))
            .put("pauseMs",gapMs).put("seed",p.digest(seed)).put("knowledge",knowledge)
        val key=p.digest(identity)
        val dir=File(c.noBackupFilesDir,"nexus-voice-phrases/$key")
        require(dir.isDirectory||dir.mkdirs())
        val wave=File(dir,"phrases.wav")
        NexusVisualKnowledge.read(c,pin,signal){native->
            fun invoke(q:JSONObject):JSONObject{
                signal.throwIfCanceled()
                val raw=native.request(q.put("method","nativeVoicePhrase").put("expected",pin.revision).toString())
                return JSONObject(raw).also{require(it.getString("revision")==pin.revision)}
            }
            val limits=invoke(JSONObject().put("mode","inspect"))
            val rate=limits.getInt("sampleRate")
            require(rate in 1..384000)
            val capacity=limits.getInt("phoneCapacity")
            val maximum=limits.getLong("maximumSamples")
            val gap=(gapMs*rate.toLong()+500)/1000
            val highest=Math.addExact(Math.multiplyExact(maximum,lines.size.toLong()),gap*(lines.size-1))
            require(highest in 1..(MAX-44)/24){"Shorten the script to fit the private 256 MiB WAV allowance at up to eight channels"}
            val projected=44+highest*24
            for((i,row) in lines.withIndex()){
                require(row.getJSONArray("phones").length()<=capacity&&p.utf8(row.getString("text")).size<=limits.getInt("textBytes")){
                    "Split phrase ${i+1} into shorter lines. This edition allows $capacity phones and ${limits.getInt("textBytes")} UTF-8 bytes."
                }
            }
            require(2*projected+(16L shl 20)<=NexusPhoneBudget.spendable(dir)+minOf(projected,wave.length()))
            val records=JSONArray()
            var recordBytes=0L
            var channels=0
            var frames=0
            var chain=key
            RandomAccessFile(wave,"rw").use{out->
                var offset=44L
                for((index,line) in lines.withIndex()){
                    signal.throwIfCanceled()
                    progress("Phrase ${index+1} of ${lines.size} · $frames frames retained")
                    val checkpoint=AtomicFile(File(dir,"$index.json"))
                    val request=p.copy(line).put("mode","produce").put("knowledge",knowledge)
                        .put("seed",JSONArray(p.digest("$key/$index").chunked(2).map{it.toInt(16)}))
                    val requestId=p.digest(request)
                    val prior=try{
                        checkpoint.openRead().use{
                            require(it.channel.size() in 1..(1L shl 20))
                            JSONObject(it.readBytes().toString(Charsets.UTF_8))
                        }
                    }catch(e:java.io.FileNotFoundException){if(checkpoint.baseFile.exists())throw e else null}
                    val fresh=if(prior==null){
                        NexusPhoneBudget.ready(c,signal)
                        invoke(request)
                    }else null
                    val record=prior?:checkNotNull(fresh)
                    val n=record.getJSONObject("timeline").getInt("end")
                    val count=record.getInt("channels")
                    require(n in 1..maximum&&count in 1..8&&record.getInt("sampleRate")==rate&&record.getString("revision")==pin.revision)
                    if(index==0)channels=count
                    require(count==channels){"Vocal channel layout changed"}
                    val pause=if(index==0)0 else gap.toInt()
                    val size=Math.multiplyExact(Math.addExact(pause,n),3*channels)
                    require(offset+size<=MAX&&size<=16*1024*1024)
                    val raw=ByteArray(size)
                    out.seek(offset)
                    if(prior!=null){
                        require(prior.getString("request")==requestId&&prior.getString("previous")==chain&&
                            prior.getLong("offset")==offset&&prior.getInt("startFrame")==frames+pause)
                        out.readFully(raw)
                    }else{
                        val pcm=record.getJSONArray("pcm24")
                        require(pcm.length()==n*channels)
                        for(i in 0 until pcm.length()){
                            if(i%1024==0)signal.throwIfCanceled()
                            val x=pcm.getInt(i)
                            require(x in -8388608..8388607)
                            for(k in 0..2)raw[3*(pause*channels+i)+k]=(x shr (8*k)).toByte()
                        }
                        record.remove("pcm24")
                        record.put("previous",chain).put("request",requestId).put("offset",offset).put("startFrame",frames+pause)
                    }
                    val digest=p.hex(MessageDigest.getInstance("SHA-256").digest(raw))
                    if(prior==null)record.put("pcmDigest",digest)else require(record.getString("pcmDigest")==digest){"A completed phrase changed on disk"}
                    val bytes=p.utf8(record.toString())
                    recordBytes+=bytes.size
                    require(bytes.size<=1024*1024&&recordBytes<=6L*1024*1024){"Split this work to fit the retained timeline allowance"}
                    if(prior==null){
                        signal.throwIfCanceled()
                        out.write(raw);out.fd.sync()
                        val handle=checkpoint.startWrite()
                        try{handle.write(bytes);checkpoint.finishWrite(handle)}catch(e:Throwable){checkpoint.failWrite(handle);throw e}
                    }
                    chain=p.digest(record);records.put(record)
                    offset+=size;frames+=pause+n
                }
                out.setLength(offset);out.seek(0)
                out.write(NexusArrangement.header(frames,rate,channels));out.fd.sync()
            }
            signal.throwIfCanceled()
            identity.put("chain",chain).put("phrases",records).put("frames",frames).put("sampleRate",rate)
                .put("channels",channels).put("intelligibility","unverified").put("canonicalIdentity",JSONObject.NULL)
            if(reference!=null)identity.put("listeningReference",reference)
            NexusIntegratedResults.retainPhrases(c,pin,wave,identity,signal)
            // Cleanup follows durable retention. Only this run's private
            // windows are disposable. A stopped run reopens the same prefix.
            for(i in lines.indices)AtomicFile(File(dir,"$i.json")).delete()
            wave.delete();dir.delete()
        }
    }
}

@Composable
internal fun NexusVoicePhraseEditor(activity:NexusArrangementActivity,pin:NexusPrivateReviewSource.Binding){
    val c=activity.applicationContext
    val scope=rememberCoroutineScope()
    var script by remember{mutableStateOf("")}
    var seed by remember{mutableStateOf("1")}
    var listening by remember{mutableStateOf(false)}
    var gap by remember{mutableStateOf("120")}
    var status by remember{mutableStateOf("")}
    var inventory by remember{mutableStateOf("")}
    var characters by remember{mutableStateOf(emptyList<JSONObject>())}
    var chosen by remember{mutableStateOf<JSONObject?>(null)}
    var active by remember{mutableStateOf<CancellationSignal?>(null)}
    val inspect=remember{CancellationSignal()}
    DisposableEffect(pin.sha){onDispose{active?.cancel();inspect.cancel()}}
    LaunchedEffect(pin.sha){
        try{
            characters=withContext(Dispatchers.IO){NexusVisualKnowledge.list(c,"E06")}
            inventory=withContext(Dispatchers.IO){NexusVisualKnowledge.read(c,pin,inspect){native->
                val info=JSONObject(native.request(JSONObject().put("method","nativeVoicePhrase").put("mode","inspect").put("expected",pin.revision).toString()))
                val list=info.getJSONArray("inventory")
                "Up to ${info.getInt("phoneCapacity")} phones and ${info.getInt("maximumSamples")} frames per phrase at ${info.getInt("sampleRate")} Hz. "+
                    (0 until list.length()).joinToString(" · "){i->val row=list.getJSONObject(i)
                        "${row.getString("language")} ${row.getInt("id")} ${row.getString("symbol")}"}
            }}
        }catch(e:CancellationException){throw e}
        catch(e:Exception){status=e.message?:"Voice inventory unavailable"}
    }
    val idle=active==null
    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(rememberScrollState()).padding(18.dp),verticalArrangement=Arrangement.spacedBy(10.dp)){
        TextButton(onClick={activity.finish()}){Text("‹  Workspace")}
        Text("Voice phrases",style=MaterialTheme.typography.headlineSmall)
        Text("Enter one short phrase per line. For a pronunciation correction use language | words | phone IDs. Add a fourth field for singing with one Hz/samples pair per phone. Separate numbers and notes with spaces.")
        Text(inventory)
        Text("Only listed languages and phones can be selected. A language label gives no assurance of intelligibility. Each line is synthesized separately with the chosen pause.")
        OutlinedTextField(script,{script=it},enabled=idle,minLines=4,label={Text("Phrases")})
        OutlinedTextField(gap,{gap=it.take(4)},enabled=idle,label={Text("Pause in milliseconds · 0–5000")})
        OutlinedTextField(seed,{seed=it.take(128)},enabled=idle,label={Text("Seed")})
        for(row in characters)Row{
            Checkbox(chosen===row,{chosen=if(it)row else null},enabled=idle)
            Text(NexusVisualKnowledge.label(row))
        }
        Row{
            Checkbox(listening,{listening=it},enabled=idle)
            Text("Save the intended words privately for one listener transcription. Up to 2,048 normalized characters. Only the WAV is exported.")
        }
        Text("For singing, results also report measured pitch where a central window has a clear period. This cannot verify words.")
        Text("Repeat identical settings to resume. Completed phrases are retained privately. Allow space for two copies of up to 256 MiB each and 16 MiB for timelines and receipts.")
        if(idle)Button(enabled=inventory.isNotEmpty()&&script.isNotBlank()&&seed.isNotBlank(),onClick={
            val signal=CancellationSignal();active=signal
            scope.launch{
                try{
                    withContext(Dispatchers.IO){
                        NexusVoicePhrases.produce(c,pin,script,seed,gap.toInt(),chosen,listening,signal){step->
                            scope.launch(Dispatchers.Main){if(active===signal)status=step}
                        }
                    }
                    status="WAV retained. Listen to check the words and timing."
                }catch(e:CancellationException){throw e}
                catch(e:Exception){status=if(signal.isCanceled)"Stopped. Completed phrases retained." else e.message?:"Could not produce phrase"}
                finally{active=null}
            }
        }){Text("Render or resume phrases")}
        else TextButton(onClick={active?.cancel()}){Text("Stop and keep progress")}
        Text(status)
        TextButton(onClick={activity.startActivity(NexusExecutableResultsActivity.intent(activity,pin.profile))}){Text("Listen and export")}
    }
}
