package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlinx.coroutines.*
import org.json.JSONArray
import org.json.JSONObject

/** A local operation over explicitly selected native performances. It
 * neither regenerates unrelated phrases nor grants voice identities. */
internal object NexusVoiceRetake {
    const val EDIT_POLICY="replace-one-keep-original-pauses/1"
    private val p=NexusCorpusProtocol
    private val store=NexusIntegratedExecutables
    data class Phrase(val offset:Long,val pause:Int,val frames:Int,val row:JSONObject)
    data class Take(val saved:NexusIntegratedResults.Saved,val wave:File,val data:JSONObject,
                    val rate:Int,val channels:Int,val phrases:List<Phrase>,val frames:Int)

    fun countAfter(baseFrames:Int,removed:Int,added:Int):Int{
        require(removed in 1..baseFrames&&added>0)
        return Math.addExact(baseFrames-removed,added)
    }

    fun inspect(c:Context,f:NexusIntegratedResults.Saved,signal:CancellationSignal):Take{
        require(f.profile=="E06"&&f.mime=="audio/wav"&&f.project!=null)
        val pin=store.retainedBinding(c,"E06",f.producer)
        require(pin.revision==f.revision&&pin.namespace==f.namespace)
        store.retained(c,pin)
        val (current,path)=NexusIntegratedResults.resolve(c,NexusIntegratedResults.uri(c,f))
        require(current==f)
        NexusIntegratedResults.verify(path,f,signal)
        val receipt=File(path.parentFile,"receipt.json")
        require(receipt.isFile&&receipt.canonicalFile==receipt&&receipt.length() in 1..8L*1024*1024)
        val root=JSONObject(receipt.readText())
        val record=root.getJSONObject("nativeResult")
        require(root.getString("id")==f.id&&root.getString("project")==f.project&&
            record.getString("schema")=="nexus.vocal-phrases/1"&&record.getString("revision")==pin.revision&&
            record.getString("executable")==pin.sha&&record.getString("waveSha256")==f.sha&&
            !record.has("measuredProduction")){"Use two retained general-edition vocal performances"}
        val channels=record.getInt("channels");val rate=record.getInt("sampleRate")
        require(channels in 1..8&&rate in 1..384000)
        val total=record.getInt("frames");val stride=3L*channels
        require(total>0&&f.bytes==44L+stride*total)
        var end=0
        var chain=record.getString("audioWork").also{require(p.sha.matches(it))}
        val rows=record.getJSONArray("phrases");require(rows.length() in 1..1024)
        val phrases=List(rows.length()){i->
            signal.throwIfCanceled()
            val row=rows.getJSONObject(i)
            val start=row.getInt("startFrame");val frames=row.getJSONObject("timeline").getInt("end")
            require(start>=end&&frames>0&&start<=total-frames&&row.getString("previous")==chain&&
                row.getLong("offset")==44L+stride*end&&p.sha.matches(row.getString("request"))&&
                p.sha.matches(row.getString("pcmDigest"))&&row.getInt("channels")==channels&&
                row.getInt("sampleRate")==rate&&row.getString("revision")==f.revision)
            Phrase(44L+stride*end,start-end,frames,row).also{end=start+frames;chain=p.digest(row)}
        }
        require(end==total&&record.getString("chain")==chain)
        RandomAccessFile(path,"r").use{
            val head=NexusArrangement.header(total,rate,channels)
            require(ByteArray(head.size).also(it::readFully).contentEquals(head))
        }
        return Take(f,path,record,rate,channels,phrases,total)
    }

    fun matching(a:Take,b:Take):Boolean=a.saved.revision==b.saved.revision&&a.saved.producer==b.saved.producer&&
        a.saved.namespace==b.saved.namespace&&a.saved.project==b.saved.project&&a.rate==b.rate&&a.channels==b.channels&&
        p.canonical(a.data.get("knowledge"))==p.canonical(b.data.get("knowledge"))

    /** Compare the actual delivered samples, not only their claimed lineage.
     * The byte comparison follows each phrase's own offset after duration edits. */
    fun verifyScopedEdit(base:Take,result:Take,target:Int,signal:CancellationSignal){
        require(matching(base,result)&&base.phrases.size==result.phrases.size&&target in base.phrases.indices)
        val origin=result.data.getJSONObject("nativeRetakeSources")
        require(origin.getString("base")==base.saved.sha&&origin.getInt("basePhrase")==target+1)
        val old=ByteArray(32768);val updated=ByteArray(old.size)
        val stride=3L*base.channels
        RandomAccessFile(base.wave,"r").use{a->RandomAccessFile(result.wave,"r").use{b->
            var changed=false
            fun compare(first:Long,second:Long,bytes:Long,mayChange:Boolean){
                require(first>=44L&&second>=44L&&bytes>=0&&first<=a.length()-bytes&&second<=b.length()-bytes)
                a.seek(first);b.seek(second);var left=bytes
                while(left>0){
                    signal.throwIfCanceled()
                    val n=minOf(left,old.size.toLong()).toInt()
                    a.readFully(old,0,n);b.readFully(updated,0,n)
                    if(!java.util.Arrays.equals(old,0,n,updated,0,n)){
                        require(mayChange){"An unselected phrase or original pause changed."}
                        changed=true
                    }
                    left-=n
                }
            }
            for(i in base.phrases.indices){
                signal.throwIfCanceled()
                val x=base.phrases[i];val y=result.phrases[i]
                require(x.pause==y.pause)
                val pause=stride*x.pause
                compare(x.offset,y.offset,pause,false)
                if(i==target){
                    require(origin.getInt("deltaFrames")==y.frames-x.frames)
                    val differentDuration=x.frames!=y.frames
                    if(differentDuration)changed=true else
                        compare(x.offset+pause,y.offset+pause,stride*x.frames,true)
                }else{
                    require(x.frames==y.frames)
                    compare(x.offset+pause,y.offset+pause,stride*x.frames,false)
                }
            }
            require(changed){"The specified phrase has not changed."}
        }}
    }

    fun render(c:Context,base:Take,donor:Take,targetIndex:Int,donorIndex:Int,signal:CancellationSignal,
               status:(String)->Unit)=store.learningLease(c,"E06"){
        // Do not reuse displayed metadata after revocation or intervening
        // replacement. Reopen both exact originals before writing anything.
        val a=inspect(c,base.saved,signal);val b=inspect(c,donor.saved,signal)
        require(matching(a,b)){"Phrases must share the exact general edition, project, Knowledge and sample layout."}
        val pin=store.retainedBinding(c,"E06",a.saved.producer)
        fun current(){NexusMeasuredProduction.current(c,pin,null);signal.throwIfCanceled()}
        current()
        val removed=a.phrases[targetIndex];val added=b.phrases[donorIndex]
        val frames=countAfter(a.frames,removed.frames,added.frames)
        val header=NexusArrangement.header(frames,a.rate,a.channels)
        val stride=3L*a.channels
        val length=44L+frames*stride
        val origin=JSONObject().put("base",a.saved.sha).put("basePhrase",targetIndex+1)
            .put("replacement",b.saved.sha).put("replacementPhrase",donorIndex+1)
            .put("deltaFrames",added.frames-removed.frames)
        val work=p.digest(JSONObject().put("schema","nexus.voice-local-retake/1").put("origin",origin)
            .put("project",a.saved.project).put("revision",pin.revision).put("executable",pin.sha))
        val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-phrases/"+work)
        require(dir.canonicalFile==dir&&(dir.isDirectory||dir.mkdirs()||dir.isDirectory))
        val wave=File(dir,"phrases.wav")
        if(NexusAudioPublication.recover(c,pin,dir,wave,work,a.saved.project,signal,::current)){
            status("Recovered the exact retained phrase edit");return@learningLease
        }
        NexusAudioPublication.beforeWriting(wave)
        val oneCopy=NexusPhoneBudget.samePrivateVolume(c)
        val receiptBytes=p.utf8(a.data.toString()).size.toLong()+p.utf8(b.data.toString()).size+65536L
        val cap=NexusPhoneBudget.privateAudioPeak(length,receiptBytes,oneCopy)
        require(NexusPhoneBudget.spendable(dir)>=cap){"Not enough private space for the new WAV and recovery reserve."}
        val rows=JSONArray();var chain=work
        val fileHash=MessageDigest.getInstance("SHA-256")
        val buffer=ByteArray(65536)
        var outFrame=0
        val stage=NexusPortableStage.open(dir,signal::throwIfCanceled)
        val working=File(stage.directory,"phrases.wav")
        try{
            require(working.createNewFile())
            RandomAccessFile(working,"rw").use{out->
                NexusPhoneBudget.ready(c,signal)
                out.write(header);fileHash.update(header)
                RandomAccessFile(a.wave,"r").use{first->
                    RandomAccessFile(b.wave,"r").use{second->
                        val reserveTail=if(oneCopy)receiptBytes else Math.addExact(length,receiptBytes)
                        var nextThermal=0L
                        var writeWindow=0L
                        fun copy(input:RandomAccessFile,offset:Long,bytes:Long,hash:MessageDigest){
                            require(offset>=44&&bytes>=0L&&offset<=input.length()-bytes)
                            input.seek(offset);var left=bytes
                            while(left>0){
                                signal.throwIfCanceled()
                                val now=android.os.SystemClock.elapsedRealtime()
                                if(now>=nextThermal){NexusPhoneBudget.ready(c,signal);nextThermal=now+750L;writeWindow=0L}
                                val n=minOf(left,buffer.size.toLong()).toInt()
                                if(writeWindow<n){
                                    writeWindow=minOf(1L shl 20,NexusPhoneBudget.spendable(dir)-reserveTail)
                                    require(writeWindow>=n){"Private storage reserve reached during the phrase edit."}
                                }
                                writeWindow-=n
                                input.readFully(buffer,0,n);out.write(buffer,0,n)
                                fileHash.update(buffer,0,n);hash.update(buffer,0,n);left-=n
                            }
                        }
                        for((i,phrase)in a.phrases.withIndex()){
                            signal.throwIfCanceled()
                            status("Retaining phrase "+(i+1)+" of "+a.phrases.size)
                            val isEdit=i==targetIndex
                            val root=if(isEdit)added else phrase
                            val hash=MessageDigest.getInstance("SHA-256")
                            val offset=out.filePointer
                            require(offset==44L+stride*outFrame)
                            val gap=phrase.pause*stride
                            copy(first,phrase.offset,gap,hash)
                            val from=if(isEdit)second else first
                            copy(from,root.offset+root.pause*stride,root.frames*stride,hash)
                            val digest=p.hex(hash.digest())
                            if(!isEdit)require(digest==phrase.row.getString("pcmDigest")){"Unedited PCM bytes changed"}
                            val start=Math.addExact(outFrame,phrase.pause)
                            val row=p.copy(root.row).put("offset",offset).put("startFrame",start)
                                .put("previous",chain).put("pcmDigest",digest)
                            outFrame=Math.addExact(start,root.frames)
                            chain=p.digest(row);rows.put(row)
                        }
                    }
                }
                require(outFrame==frames&&out.length()==length)
                out.fd.sync()
            }
            require(!wave.exists()||wave.isFile&&wave.delete()){"Incomplete private retake must be retired before adoption"}
            require(working.renameTo(wave)){"Could not adopt exact edited WAV"}
            val record=p.copy(a.data)
            record.remove("listeningReference")
            record.put("audioWork",work).put("scriptDigest",p.digest(origin)).put("waveSha256",p.hex(fileHash.digest()))
                .put("phrases",rows).put("frames",frames).put("chain",chain).put("nativeRetakeSources",origin)
                .put("maximumWaveBytes",maxOf(1L shl 20,length)).put("intelligibility","unverified")
                .put("canonicalIdentity",JSONObject.NULL)
            current()
            NexusAudioPublication.seal(dir,wave,work,record,signal)
            NexusIntegratedResults.retainPhrases(c,pin,wave,record,signal,a.saved.project)
            NexusAudioPublication.releaseWorkAlias(wave)
            status("Saved a separate voice edit. Unselected phrases and original pauses were retained.")
        }finally{stage.close()}
    }
}

@Composable
internal fun NexusVoiceRetakePanel(first:NexusIntegratedResults.Saved,second:NexusIntegratedResults.Saved,
                                lockedTarget:Int?=null,allowEdit:Boolean=true,busyChanged:(Boolean)->Unit={}){
    if(first.project==null||first.project!=second.project||first.producer!=second.producer||
        first.profile!="E06"||second.profile!="E06"||first.mime!="audio/wav"||second.mime!="audio/wav")return
    val c=LocalContext.current.applicationContext
    val scope=rememberCoroutineScope()
    var expanded by remember(first,second){mutableStateOf(false)}
    TextButton(onClick={expanded=!expanded}){Text(if(expanded)"Close phrase edit" else "Replace one phrase in A with a phrase from B")}
    if(!expanded)return
    val check=remember(first,second){CancellationSignal()}
    var takes by remember(check){mutableStateOf<Pair<NexusVoiceRetake.Take,NexusVoiceRetake.Take>?>(null)}
    var message by remember(check){mutableStateOf("")}
    var left by remember(check,lockedTarget){mutableIntStateOf(lockedTarget?:0)}
    var right by remember(check){mutableIntStateOf(0)}
    var action by remember(check){mutableStateOf<CancellationSignal?>(null)}
    DisposableEffect(check){onDispose{check.cancel();action?.cancel();busyChanged(false)}}
    LaunchedEffect(check){
        try{
            takes=runInterruptible(Dispatchers.IO){
                val a=NexusVoiceRetake.inspect(c,first,check);val b=NexusVoiceRetake.inspect(c,second,check)
                require(NexusVoiceRetake.matching(a,b)&&(lockedTarget==null||lockedTarget in a.phrases.indices))
                a to b
            }
        }catch(e:CancellationException){throw e}
        catch(_:Exception){message="Exact general Voice phrase editing is not available for these two recordings."}
    }
    val ready=takes
    if(ready==null){if(message.isEmpty())LinearProgressIndicator(Modifier.fillMaxWidth())else Text(message);return}
    val (a,b)=ready
    @Composable fun controls(label:String,index:Int,max:Int,set:(Int)->Unit){
        Row(horizontalArrangement=Arrangement.spacedBy(4.dp)){
            TextButton(enabled=allowEdit&&index>0&&action==null,onClick={set(index-1)}){Text("Previous")}
            Text(label+" "+(index+1)+" / "+max,modifier=Modifier.padding(top=13.dp))
            TextButton(enabled=allowEdit&&index+1<max&&action==null,onClick={set(index+1)}){Text("Next")}
        }
    }
    if(lockedTarget==null)controls("A phrase",left,a.phrases.size){left=it}
    else Text("Requested earlier phrase ${left+1} of ${a.phrases.size} · locked to the signed request")
    controls("B phrase",right,b.phrases.size){right=it}
    val delta=b.phrases[right].frames-a.phrases[left].frames
    Text(if(delta==0)"Later phrases keep their positions." else
        "Later phrases move by "+String.format(java.util.Locale.ROOT,"%+.3f s",delta.toDouble()/a.rate)+
        ". Neither original changes.",style=MaterialTheme.typography.bodySmall)
    if(action==null)OutlinedButton(enabled=allowEdit,onClick={
        val signal=CancellationSignal();action=signal;busyChanged(true)
        val oldIndex=left;val newIndex=right
        scope.launch{
            try{
                runInterruptible(Dispatchers.IO){NexusVoiceRetake.render(c,a,b,oldIndex,newIndex,signal){text->
                    scope.launch{if(action===signal)message=text}
                }}
                message="Voice edit saved as a separate result. Reopen Outputs to listen."
            }catch(e:CancellationException){throw e}
            catch(_:Exception){message=if(signal.isCanceled)"Phrase edit stopped." else "Could not keep the exact phrase edit. The original recordings are unchanged."}
            finally{if(action===signal){action=null;busyChanged(false)}}
        }
    }){Text("Keep this phrase edit")}
    else TextButton(onClick={action?.cancel()}){Text("Stop phrase edit")}
    if(message.isNotEmpty())Text(message,style=MaterialTheme.typography.bodySmall)
}
