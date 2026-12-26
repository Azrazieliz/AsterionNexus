package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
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

    internal fun bound(record:JSONObject,edition:String,revision:String,project:String?):Boolean{
        if(!record.has("nativeRetakeSources"))return false
        val origin=record.getJSONObject("nativeRetakeSources")
        require(project!=null&&record.optString("productionProject")==project&&
            record.getString("schema")=="nexus.vocal-phrases/1"&&!record.has("measuredProduction")&&
            !record.has("listeningReference")&&record.getString("revision")==revision&&record.getString("executable")==edition&&
            origin.keys().asSequence().toSet()==setOf("base","basePhrase","replacement","replacementPhrase","deltaFrames"))
        require(p.sha.matches(origin.getString("base"))&&p.sha.matches(origin.getString("replacement")))
        p.integer(origin,"basePhrase",1,NexusVoiceTimeline.count(record).toLong())
        p.integer(origin,"replacementPhrase",1,Int.MAX_VALUE.toLong())
        val delta=p.integer(origin,"deltaFrames",-Int.MAX_VALUE.toLong(),Int.MAX_VALUE.toLong())
        val edited=p.integer(record,"frames",1,Int.MAX_VALUE.toLong())
        require(edited-delta in 1..Int.MAX_VALUE.toLong()&&record.getString("scriptDigest")==p.digest(origin))
        val expected=p.digest(JSONObject().put("schema","nexus.voice-local-retake/1").put("origin",origin)
            .put("project",project).put("revision",revision).put("executable",edition))
        require(record.getString("audioWork")==expected){"The Voice edit no longer matches the original phrase selection."}
        return true
    }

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
        require(receipt.isFile&&receipt.canonicalFile==receipt&&NexusJournalWire.admitLocal(receipt.length()))
        val root=JSONObject(receipt.readText())
        val record=root.getJSONObject("nativeResult")
        require(root.getString("id")==f.id&&root.getString("project")==f.project&&
            record.getString("schema")=="nexus.vocal-phrases/1"&&record.getString("revision")==pin.revision&&
            record.getString("executable")==pin.sha&&record.getString("waveSha256")==f.sha&&
            !record.has("measuredProduction")){"Use two retained general-edition vocal performances"}
        val channels=record.getInt("channels");val rate=record.getInt("sampleRate")
        require(channels in 1..8&&rate in 1..384000)
        val total=record.getInt("frames");val stride=3L*channels
        NexusSoundWaveContainer.requireSavedExtent(total.toLong(),channels,f.bytes,record.opt("wavePadBytes"))
        var end=0
        var chain=record.getString("audioWork").also{require(p.sha.matches(it))}
        val rows=NexusVoiceTimeline.open(c,record,signal::throwIfCanceled)
        // Validate the chain and offsets once, without retaining record JSON.
        for(i in 0 until rows.size){
            signal.throwIfCanceled()
            val row=rows.row(i)
            val start=row.getInt("startFrame");val frames=row.getJSONObject("timeline").getInt("end")
            require(start>=end&&frames>0&&start<=total-frames&&row.getString("previous")==chain&&
                row.getLong("offset")==44L+stride*end&&p.sha.matches(row.getString("request"))&&
                p.sha.matches(row.getString("pcmDigest"))&&row.getInt("channels")==channels&&
                row.getInt("sampleRate")==rate&&row.getString("revision")==f.revision)
            end=start+frames;chain=p.digest(row)
        }
        require(end==total&&record.getString("chain")==chain)
        val phrases=object:AbstractList<Phrase>(){
            override val size:Int get()=rows.size
            override fun get(index:Int):Phrase{
                val row=rows.row(index)
                val offset=row.getLong("offset")
                val start=row.getInt("startFrame")
                val previous=Math.toIntExact((offset-44L)/stride)
                return Phrase(offset,start-previous,row.getJSONObject("timeline").getInt("end"),row)
            }
        }
        RandomAccessFile(path,"r").use{
            NexusSoundWaveContainer.verify(it,total.toLong(),channels,record.opt("wavePadBytes"),
                NexusArrangement.header(total,rate,channels))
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

    private const val PREFIX="nexus.voice-retake-prefix/1"
    class NoChange : IllegalStateException("The selected phrase has identical audio. Both recordings are unchanged.")
    class NeedSpace : IllegalStateException("Free space and choose the same two phrases to resume.")
    internal fun committedPrefix(row:JSONObject?,binding:String,extent:Long,available:Long):Long{
        if(row==null)return 0L // no cursor means no bytes have adoption authority
        require(row.getString("schema")==PREFIX&&row.getString("binding")==binding&&
            row.getLong("extent")==extent&&extent>44)
        return p.integer(row,"bytes",44L,extent).also{require(it<=available)}
    }

    fun render(c:Context,base:Take,donor:Take,targetIndex:Int,donorIndex:Int,signal:CancellationSignal,
               status:(String)->Unit):NexusIntegratedResults.Saved=store.learningLease(c,"E06"){
        // Do not reuse displayed metadata after revocation or intervening
        // replacement. Reopen both exact originals before writing anything.
        val a=inspect(c,base.saved,signal);val b=inspect(c,donor.saved,signal)
        require(matching(a,b)){"Phrases must share the exact general edition, project, Knowledge and sample layout."}
        val pin=store.retainedBinding(c,"E06",a.saved.producer)
        fun current(){NexusMeasuredProduction.current(c,pin,null);signal.throwIfCanceled()}
        current()
        val removed=a.phrases[targetIndex];val added=b.phrases[donorIndex]
        val frames=countAfter(a.frames,removed.frames,added.frames)
        val stride=3L*a.channels
        if(removed.frames==added.frames&&!NexusVoicePhraseAudio.differs(
                a.wave,removed.offset+removed.pause*stride,b.wave,added.offset+added.pause*stride,
                removed.frames*stride,signal::throwIfCanceled))throw NoChange()
        val pad=NexusSoundWaveContainer.pad(frames.toLong(),a.channels)
        val legacyHeader=NexusArrangement.header(frames,a.rate,a.channels)
        val header=NexusSoundWaveContainer.expectedHeader(legacyHeader,pad)
        val pcmEnd=44L+frames*stride
        val length=NexusSoundWaveContainer.alignedBytes(frames.toLong(),a.channels)
        val origin=JSONObject().put("base",a.saved.sha).put("basePhrase",targetIndex+1)
            .put("replacement",b.saved.sha).put("replacementPhrase",donorIndex+1)
            .put("deltaFrames",added.frames-removed.frames)
        val work=p.digest(JSONObject().put("schema","nexus.voice-local-retake/1").put("origin",origin)
            .put("project",a.saved.project).put("revision",pin.revision).put("executable",pin.sha))
        val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-voice-phrases/"+work)
        require(dir.canonicalFile==dir&&(dir.isDirectory||dir.mkdirs()||dir.isDirectory))
        val wave=File(dir,"phrases.wav")
        val prefix=AtomicFile(File(dir,"voice-retake-prefix.signed").also{require(it.canonicalFile==it)})
        val binding=p.digest(JSONObject().put("work",work).put("base",a.saved.locator).put("baseChain",a.data.getString("chain"))
            .put("replacement",b.saved.locator).put("replacementChain",b.data.getString("chain")))
        if(NexusAudioPublication.recoverWithin(c,pin,dir,wave,work,a.saved.project,signal,::current){record,extent->
                require(record.getInt("frames")==frames&&p.same(record.getJSONObject("nativeRetakeSources"),origin))
                NexusSoundWaveContainer.requireSavedExtent(frames.toLong(),a.channels,extent,record.opt("wavePadBytes"))
                if(record.has("editBinding"))require(record.getString("editBinding")==binding)
            }){
            prefix.delete()
            status("Recovered the exact retained phrase edit")
            return@learningLease NexusAudioPublication.saved(c,pin,dir,work,a.saved.project)
        }
        NexusAudioPublication.beforeWriting(wave)
        val oneCopy=NexusPhoneBudget.samePrivateVolume(c)
        NexusPortableStage.sweep(dir.toPath(),signal::throwIfCanceled)
        val evidenceBudget=Math.addExact(NexusVoiceTimeline.retainedBytes(a.data),
            p.utf8(added.row.toString()).size.toLong()+256L*a.phrases.size+65536L+NexusIntegratedResults.PUBLICATION_RESERVE)
        var remainingEvidence=maxOf(0L,evidenceBudget-NexusVoiceTimeline.existingPageBytes(dir,a.phrases.size,signal::throwIfCanceled))
        val cap=NexusPhoneBudget.privateAudioPeak(length,remainingEvidence,oneCopy)
        val retainedPrefix=NexusPhoneReview.load(prefix)
        val legacyPrefix=pad!=0&&retainedPrefix?.optLong("extent")==pcmEnd
        val verified=committedPrefix(retainedPrefix,binding,if(legacyPrefix)pcmEnd else length,wave.length())
        var chain=work
        val fileHash=MessageDigest.getInstance("SHA-256")
        val buffer=ByteArray(65536)
        var outFrame=0
        // A killed process leaves an unlinked, operation-specific WAV. Keep
        // the signed extent and compare every byte with the two rechecked
        // sources before using it. Never append to an immutable result alias.
        val retained=ByteArray(buffer.size)
        val interval=(length/16).coerceIn(64L shl 10,4L shl 20)
        RandomAccessFile(wave,"rw").use{out->
            current()
            NexusPhoneBudget.ready(c,signal)
            out.setLength(verified)
            if(NexusPhoneBudget.spendable(dir)<cap-verified)throw NeedSpace()
            var committed=verified
            fun mark(){
                current()
                out.fd.sync()
                val at=out.filePointer
                require(at in 44L..length&&out.length()==at)
                NexusPhoneReview.save(prefix,JSONObject().put("schema",PREFIX).put("binding",binding)
                    .put("extent",length).put("bytes",at))
                committed=at
            }
            if(verified>0){
                status("Rechecking the existing edit against both Voice takes.")
                NexusVoicePhraseAudio.resumeHeader(out,header,legacyHeader.takeIf{legacyPrefix},::current)
            }else out.write(header)
            fileHash.update(header)
            RandomAccessFile(a.wave,"r").use{first->
                RandomAccessFile(b.wave,"r").use{second->
                    var nextThermal=0L
                    var writeWindow=0L
                    fun copy(input:RandomAccessFile,offset:Long,bytes:Long,hash:MessageDigest){
                        require(offset>=44&&bytes>=0L&&offset<=input.length()-bytes)
                        input.seek(offset);var left=bytes
                        while(left>0){
                            signal.throwIfCanceled()
                            val now=android.os.SystemClock.elapsedRealtime()
                            if(now>=nextThermal){NexusPhoneBudget.ready(c,signal);nextThermal=now+750L;writeWindow=0L}
                            val remainingPrefix=verified-out.filePointer
                            val n=minOf(left,buffer.size.toLong(),if(remainingPrefix>0)remainingPrefix else Long.MAX_VALUE).toInt()
                            input.readFully(buffer,0,n)
                            if(remainingPrefix>0){
                                out.readFully(retained,0,n)
                                require(java.util.Arrays.equals(buffer,0,n,retained,0,n)){
                                    "The saved Voice edit no longer matches the original phrases and pauses."
                                }
                            }else{
                                if(writeWindow<n){
                                    val reserveTail=if(oneCopy)remainingEvidence else Math.addExact(length,remainingEvidence)
                                    writeWindow=minOf(1L shl 20,NexusPhoneBudget.spendable(dir)-reserveTail)
                                    require(writeWindow>=n){"Private storage reserve reached during the phrase edit."}
                                }
                                writeWindow-=n
                                out.write(buffer,0,n)
                                if(out.filePointer-committed>=interval){mark();writeWindow=0L}
                            }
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
                        remainingEvidence=maxOf(0L,remainingEvidence-NexusVoiceTimeline.write(dir,i,row,::current));writeWindow=0L;chain=p.digest(row)
                    }
                }
            }
            require(outFrame==frames&&out.filePointer==pcmEnd)
            if(pad!=0){
                current()
                if(verified>pcmEnd)require(out.readUnsignedByte()==0){"The saved Voice edit pad changed."}
                else out.write(0)
                fileHash.update(0.toByte())
            }
            require(out.length()==length&&out.filePointer==length)
            if(committed<length)mark()
        }
        val digest=p.hex(fileHash.digest())
        val record=p.copy(a.data)
        record.remove("listeningReference")
        if(record.has("voiceContinuityPolicy")||record.has("finalVoiceContinuity")){
            record.remove("voiceContinuityPolicy");record.remove("finalVoiceContinuity")
            record.put("voiceContinuityOrigin","historical-source-phrases")
        }
        record.remove("wavePadBytes")
        record.remove("phrases");record.remove("phraseTimeline")
        if(pad!=0)record.put("wavePadBytes",pad)
        record.put("audioWork",work).put("scriptDigest",p.digest(origin)).put("waveSha256",digest).put("editBinding",binding)
            .put("frames",frames).put("chain",chain).put("nativeRetakeSources",origin)
            .put("phraseTimeline",NexusVoiceTimeline.seal(dir,work,a.phrases.size,chain,::current))
            .put("maximumWaveBytes",maxOf(1L shl 20,length)).put("intelligibility","unverified")
            .put("canonicalIdentity",JSONObject.NULL)
        current()
        NexusAudioPublication.seal(c,pin,dir,wave,work,record,a.saved.project,signal)
        NexusIntegratedResults.retainPhrases(c,pin,wave,record,signal,a.saved.project)
        NexusAudioPublication.releaseWorkAlias(wave)
        prefix.delete()
        status("Saved a separate voice edit. Unselected phrases and original pauses were retained.")
        NexusAudioPublication.saved(c,pin,dir,work,a.saved.project)
    }
}

@Composable
internal fun NexusVoiceRetakePanel(first:NexusIntegratedResults.Saved,second:NexusIntegratedResults.Saved,
                                lockedTarget:Int?=null,allowEdit:Boolean=true,busyChanged:(Boolean)->Unit={}){
    if(first.project==null||first.project!=second.project||first.producer!=second.producer||
        first.profile!="E06"||second.profile!="E06"||first.mime!="audio/wav"||second.mime!="audio/wav")return
    val context=LocalContext.current
    val c=context.applicationContext
    val scope=rememberCoroutineScope()
    var expanded by remember(first,second){mutableStateOf(false)}
    TextButton(onClick={expanded=!expanded}){Text(if(expanded)"Close phrase edit" else "Replace one phrase in A with a phrase from B")}
    if(!expanded)return
    val check=remember(first,second){CancellationSignal()}
    var takes by remember(check){mutableStateOf<Pair<NexusVoiceRetake.Take,NexusVoiceRetake.Take>?>(null)}
    var message by remember(check){mutableStateOf("")}
    var result by remember(check){mutableStateOf<NexusIntegratedResults.Saved?>(null)}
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
        catch(_:LinkageError){message="The native Voice runtime is unavailable."}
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
        val signal=CancellationSignal();action=signal;result=null;busyChanged(true)
        val oldIndex=left;val newIndex=right
        scope.launch{
            try{
                result=runInterruptible(Dispatchers.IO){NexusVoiceRetake.render(c,a,b,oldIndex,newIndex,signal){text->
                    scope.launch{if(action===signal)message=text}
                }}
                message="Voice edit saved as a separate result. The original pauses are unchanged."
            }catch(e:CancellationException){throw e}
            catch(e:Exception){message=if(signal.isCanceled)"Stopped. Repeat the same selection to resume." else
                NexusAudioReadiness.advice(e)?:when(e){
                    is NexusVoiceRetake.NoChange,is NexusVoiceRetake.NeedSpace->checkNotNull(e.message)
                    else->"Could not keep the exact phrase edit. The original recordings are unchanged."
                }}
            catch(_:LinkageError){message="The native Voice runtime is unavailable."}
            finally{if(action===signal){action=null;busyChanged(false)}}
        }
    }){Text("Keep this phrase edit")}
    else TextButton(onClick={action?.cancel()}){Text("Stop phrase edit")}
    result?.let{saved->
        Button(onClick={context.startActivity(NexusExecutableResultsActivity.focus(context,NexusResultIndex.media(saved)))}){
            Text("Listen to the saved edit or export")
        }
    }
    if(message.isNotEmpty())Text(message,style=MaterialTheme.typography.bodySmall)
}
