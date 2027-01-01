package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.system.Os
import android.system.OsConstants
import android.util.AtomicFile
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.FilterInputStream
import java.io.RandomAccessFile
import java.security.DigestOutputStream
import java.security.MessageDigest

/** Mix explicitly selected existing Sound and Voice takes, with no created
 * notes, inferred performer, missing recording reconstruction or synthesis.
 * Uses the existing exact-clock mixer at 24-bit output depth. */
internal object NexusRetainedSoundMix {
    data class Layer(val sound:E04Sound,val startUs:Long=0,val level:Double=0.5)
    data class Saved(val item:NexusRegistry.Item,val queued:Boolean,val correction:JSONObject?=null,val overlapProof:JSONObject?=null)
    data class Timeline(val rate:Int,val frames:Long,val placements:List<E04Cue.Placement>)
    fun timeline(layers:List<Layer>):Timeline{
        require(layers.size>=2){"Choose at least two recording layers."}
        val rate=layers.maxOf{it.sound.rate}
        val placed=layers.map{layer->
            require(layer.startUs>=0&&layer.level.isFinite()&&layer.level>=0){"Check the track start and level."}
            val first=NexusSampleClock.startFrame(layer.startUs,rate)
            val length=NexusSampleClock.durationFrames(layer.sound.samples.toLong(),layer.sound.rate,rate)
            val end=Math.addExact(first,length)
            val cue=E04Cue(layer.sound,0,gain=layer.level)
            E04Cue.Placement(cue,first,end)
        }
        val frames=placed.maxOf{it.until}
        require(frames in 1L..minOf(Int.MAX_VALUE.toLong(),(0xffff_ffffL-36)/6)){"This mix exceeds one standard WAV container."}
        return Timeline(rate,frames,placed)
    }
    internal fun recipeDigest(receipt:JSONObject):String{
        val exact=JSONObject(receipt.toString())
        for(field in listOf("outputSha256","outputBytes","libraryLocation","masterPeak","masterGain","masterCorrection","verifiedOverlapPcm"))exact.remove(field)
        return NexusCorpusProtocol.digest(exact)
    }
    fun publish(c:Context,layers:List<Layer>,project:String?,signal:CancellationSignal,voiceBalance:Boolean=false,automaticMaster:Boolean=false,verifyOriginalMaster:Boolean=false,requireCleanOriginal:Boolean=false,requiredAudibleSpans:List<Pair<Long,Long>> = emptyList(),targetDurationUs:Long?=null):Saved{
        require(!requireCleanOriginal||verifyOriginalMaster)
        require(!voiceBalance||layers.any{it.sound.profile=="E05"}&&layers.any{it.sound.profile=="E06"}&&layers.all{it.sound.profile in setOf("E05","E06")})
        val clock=timeline(layers)
        val outputFrames=targetDurationUs?.let{NexusAudioStudioTiming.targetFrames(it,clock.rate)}?:clock.frames
        require(outputFrames in 1L..Int.MAX_VALUE.toLong())
        require(targetDurationUs==null||requiredAudibleSpans.isEmpty()){"Explicit authored overlap spans require their original timing."}
        signal.throwIfCanceled()
        val spec=JSONObject().put("schema","nexus.retained-sound-mix/1").put("project",project.orEmpty())
            .put("sampleRate",clock.rate).put("frames",clock.frames).put("quantization","pcm24-stereo")
            .put("sources",JSONArray(layers.map{JSONObject().put("sound",it.sound.json()).put("startUs",it.startUs).put("level",it.level)}))
            .apply{if(voiceBalance)put("mixPolicy",NexusVoiceBalance.POLICY)}
        require(requiredAudibleSpans.isEmpty()||requireCleanOriginal&&requiredAudibleSpans.all{(first,end)->first>=0&&end>first&&end<=clock.frames})
        val overlapSpans=JSONArray(requiredAudibleSpans.map{(first,end)->JSONObject().put("first",first).put("end",end)})
        if(requiredAudibleSpans.isNotEmpty())spec.put("requiredAudibleSpans",overlapSpans)
        if(targetDurationUs!=null)spec.put("clockFit",JSONObject().put("policy","phase-matched-overlap-add/1").put("naturalFrames",clock.frames)
            .put("outputFrames",outputFrames).put("durationUs",targetDurationUs))
        val naturalExtent=44+6*clock.frames
        val extent=NexusSoundWaveContainer.alignedBytes(outputFrames,2)
        val registry=NexusRegistry(c)
        val folder=File(c.noBackupFilesDir.canonicalFile,"nexus-sound-mixes")
        require(folder.canonicalFile==folder&&(folder.isDirectory||folder.mkdirs()||folder.isDirectory))
        val formerKey=NexusCorpusProtocol.digest(spec)
        val formerJournal=File(folder,"$formerKey.json")
        val former=registry.findSourceIdentity("nexus-sound","device","sound-mix/1/$formerKey")
        // Retain the exact already delivered global-balance mix. New
        // requests use frequency-selective balance under its own identity.
        val spectralBalance=voiceBalance&&former==null&&!formerJournal.exists()&&!File(formerJournal.path+".bak").exists()
        if(spectralBalance)spec.put("mixPolicy",NexusVoiceSpectralSpace.POLICY)
        val priorMasterKey=NexusCorpusProtocol.digest(spec)
        val priorMasterJournal=File(folder,"$priorMasterKey.json")
        val priorMaster=registry.findSourceIdentity("nexus-sound","device","sound-mix/1/$priorMasterKey")
        val mastered=automaticMaster&&priorMaster==null&&!priorMasterJournal.exists()&&!File(priorMasterJournal.path+".bak").exists()
        if(mastered)spec.put("masterPolicy",NexusSoundMasterGain.POLICY)
        if(verifyOriginalMaster)spec.put("masterCorrectionPolicy","actual-pcm-boundary-trim/1")
        if(requireCleanOriginal)spec.put("cleanOriginalMasterRequired",true)
        val key=NexusCorpusProtocol.digest(spec)
        val identity="sound-mix/1/$key"
        val journal=AtomicFile(File(folder,"$key.json"))
        val pending=AtomicFile(File(folder,"$key.pending.json"))
        val dest=File(folder,"$key.wav")
        val scratch=File(folder,"$key.part")
        val lockFile=File(folder,"$key.lock")
        for(file in listOf(dest,scratch,lockFile))require(file.canonicalFile==file)
        fun available(file:AtomicFile)=file.baseFile.exists()||File(file.baseFile.path+".bak").exists()
        fun read(file:AtomicFile):JSONObject=file.openRead().use{
            val size=it.channel.size()
            require(NexusJournalWire.admitLocal(size,12)){"Invalid mix journal extent."}
            NexusJournalWire.decode(it.readBytes(),NexusJournalWire.residentLimit(8))
        }
        fun syncFolder(){
            val fd=Os.open(folder.path,OsConstants.O_RDONLY or OsConstants.O_CLOEXEC or OsConstants.O_NOFOLLOW,0)
            try{require(OsConstants.S_ISDIR(Os.fstat(fd).st_mode)){"Retained mix folder changed."};Os.fsync(fd)}finally{Os.close(fd)}
        }
        fun write(file:AtomicFile,row:JSONObject){
            val text=row.toString()
            val extent=NexusJournalWire.utf8Extent(text,signal::throwIfCanceled)
            val out=file.startWrite()
            try{
                val stream=NexusJournalWire.Pending(out,extent,{NexusPhoneBudget.spendable(folder)},signal::throwIfCanceled)
                val writer=java.io.OutputStreamWriter(stream,Charsets.UTF_8)
                writer.write(text);writer.flush();stream.finish();file.finishWrite(out)
            }catch(e:Throwable){file.failWrite(out);throw e}
            syncFolder()
        }
        fun verifiedReceipt(receipt:JSONObject,expectedSha:String):Pair<JSONObject?,JSONObject?>{
            require(NexusCorpusProtocol.sha.matches(expectedSha))
            if(mastered){
                val gain=receipt.getDouble("masterGain")
                require(if(!receipt.has("masterPeak"))gain==1.0&&!NexusSoundMasterGain.surveyRequired(layers.map{it.level},voiceBalance)
                    else gain==NexusSoundMasterGain.gain(receipt.getDouble("masterPeak")))
            }else require(!receipt.has("masterPeak")&&!receipt.has("masterGain"))
            val correction=receipt.optJSONObject("masterCorrection")
            if(verifyOriginalMaster){
                require(correction!=null&&correction.getString("schema")=="nexus.original-master-correction/1"&&
                    correction.getString("selectedSha256")==expectedSha&&!correction.getBoolean("independentQualityAccepted"))
                if(correction.optBoolean("selected")){
                    val prior=correction.getJSONObject("before")
                    val next=correction.getJSONObject("after")
                    require(prior.getLong("clipped")>next.getLong("clipped")&&next.getLong("nonzero")>0&&
                        prior.getLong("samples")==next.getLong("samples")&&NexusCorpusProtocol.sha.matches(correction.getString("predecessorSha256"))&&
                        correction.getDouble("correctiveGain")<correction.getDouble("initialGain"))
                }
            }else require(correction==null)
            if(requireCleanOriginal){val clean=checkNotNull(correction);val selected=clean.getJSONObject(if(clean.getBoolean("selected"))"after"else "before")
                require(selected.getLong("nonzero")>0&&selected.getLong("clipped")==0L)}
            val overlapProof=receipt.optJSONObject("verifiedOverlapPcm")
            if(requiredAudibleSpans.isNotEmpty())require(overlapProof!=null&&overlapProof.getString("source")==expectedSha&&
                overlapProof.getString("spanDigest")==NexusCorpusProtocol.digest(JSONObject().put("spans",overlapSpans))&&overlapProof.getInt("observedSpans")==requiredAudibleSpans.size&&
                NexusCorpusProtocol.sha.matches(overlapProof.getString("measurements")))else require(overlapProof==null)
            require(recipeDigest(receipt)==key&&receipt.getString("outputSha256")==expectedSha&&
                receipt.getLong("outputBytes")==extent){
                "The saved mix receipt differs from this exact layer plan."
            }
            return correction to overlapProof
        }
        fun completed(item:NexusRegistry.Item,receipt:JSONObject):Saved{
            // Every caller has just verified exact retained output custody.
            require(item.length==extent&&item.mime=="audio/wav")
            val (correction,overlapProof)=verifiedReceipt(receipt,item.sha256)
            for(layer in layers)if(registry.find(layer.sound.sha)!=null)
                registry.linkDerivative(item.sha256,layer.sound.sha,"derived_from",identity)
            signal.throwIfCanceled()
            return Saved(item,runCatching{NexusCloudPublication.enqueueIfConnected(c,item)}.getOrDefault(false),correction,overlapProof)
        }
        fun admit(receipt:JSONObject,stageVerified:Boolean=false):Saved{
            val sha=receipt.getString("outputSha256")
            verifiedReceipt(receipt,sha)
            var retained=registry.findSourceIdentity("nexus-sound","device",identity)
            if(retained==null||!registry.retainedOutput(retained)){
                require(stageVerified||NexusOriginalStore.matches(dest,extent,sha){signal.throwIfCanceled()}){"The completed private mix is missing or changed."}
                RandomAccessFile(dest,"r").use{wave->
                    NexusSoundWaveContainer.verify(wave,outputFrames,2,null,NexusArrangement.header(outputFrames.toInt(),clock.rate,2))
                }
                signal.throwIfCanceled()
                retained=dest.inputStream().use{stream->
                    val checked=object:FilterInputStream(stream){
                        override fun read():Int{signal.throwIfCanceled();return super.read()}
                        override fun read(b:ByteArray,off:Int,len:Int):Int{signal.throwIfCanceled();return super.read(b,off,len)}
                    }
                    registry.ingest(checked,"Mix-${sha.take(12)}.wav","audio/wav","nexus-sound","device",identity,extent,sha)
                }
            }
            val item=checkNotNull(retained)
            require(item.sha256==sha&&item.length==extent&&item.mime=="audio/wav"&&registry.retainedOutput(item))
            val committed=JSONObject(receipt.toString()).put("libraryLocation",item.locationId)
            write(journal,committed)
            // Once the exact Gallery result and journal are durable, these
            // private transaction files are redundant. No source or owner
            // file is removed.
            pending.delete();dest.delete();scratch.delete()
            return completed(item,committed)
        }
        // Only concurrent writers of the same immutable output are
        // serialized. Different ensembles/projects can run independently.
        RandomAccessFile(lockFile,"rw").use{handle->
            var lock:java.nio.channels.FileLock?=null
            while(lock==null){
                signal.throwIfCanceled()
                lock=try{handle.channel.tryLock()}catch(_:java.nio.channels.OverlappingFileLockException){null}
                if(lock==null)Thread.sleep(25L)
            }
            checkNotNull(lock).use{
                val previous=registry.findSourceIdentity("nexus-sound","device",identity)
                if(previous!=null&&available(journal)){
                    val receipt=read(journal)
                    verifiedReceipt(receipt,previous.sha256)
                    if(registry.retainedOutput(previous)){
                        val saved=completed(previous,receipt)
                        pending.delete();dest.delete();scratch.delete()
                        return saved
                    }
                }
                if(available(pending)){
                    val receipt=read(pending)
                    val sha=receipt.getString("outputSha256")
                    verifiedReceipt(receipt,sha)
                    val alreadyAdmitted=previous?.let{it.sha256==sha&&it.length==extent&&registry.retainedOutput(it)}==true
                    if(alreadyAdmitted)return admit(receipt)
                    if(NexusOriginalStore.matches(dest,extent,sha){signal.throwIfCanceled()})return admit(receipt,stageVerified=true)
                    // Torn staging can never become a valid Gallery result.
                    // Retry the same exact recipe from its retained inputs.
                    pending.delete();dest.delete()
                }
                if(dest.exists())require(dest.delete()){"Uncommitted mix could not be reclaimed"}
                if(scratch.exists())require(scratch.delete()){"Incomplete mix could not be reclaimed"}
                val files=layers.associate{it.sound to it.sound.source(c,signal,project)}
                require(if(targetDurationUs==null)extent<=NexusPhoneBudget.spendable(folder)/2 else Math.addExact(naturalExtent,Math.multiplyExact(extent,2L))<=NexusPhoneBudget.spendable(folder)){"Free space for the mix, optional clock fitting and its Library copy."}
                try{
                    val masterPeak=if(mastered&&NexusSoundMasterGain.surveyRequired(layers.map{it.level},voiceBalance))
                        NexusAnimationSound.peak24(clock.placements,files,clock.rate,clock.frames,signal::throwIfCanceled,voiceBalance,spectralBalance)
                        else null
                    val masterGain=masterPeak?.let(NexusSoundMasterGain::gain)?:1.0
                    fun render(output:File,gain:Double):String{
                        val digest=MessageDigest.getInstance("SHA-256")
                        val raw=if(outputFrames==clock.frames)output else File.createTempFile("nexus-natural-mix-",".wav",folder)
                        try{
                        raw.outputStream().use{stream->
                            DigestOutputStream(stream,digest).use{out->
                                out.write(NexusArrangement.header(clock.frames.toInt(),clock.rate,2))
                                var written=44L
                                var nextCheck=0L
                                NexusAnimationSound.renderMaster24(clock.placements,files,clock.rate,clock.frames,signal::throwIfCanceled,voiceBalance,spectralBalance,gain){data,count->
                                    signal.throwIfCanceled()
                                    if(written>=nextCheck){
                                        require(naturalExtent-written<=NexusPhoneBudget.spendable(folder)){"Not enough storage to finish this mix."}
                                        nextCheck=written+8L*1024*1024
                                    }
                                    out.write(data,0,count);written+=count
                                }
                                require(written==naturalExtent)
                                out.flush();stream.fd.sync()
                            }
                        }
                        val naturalSha=NexusCorpusProtocol.hex(digest.digest())
                        require(NexusOriginalStore.matches(raw,naturalExtent,naturalSha){signal.throwIfCanceled()}){"Mix failed byte verification."}
                        if(raw!=output){
                            RandomAccessFile(raw,"r").use{input->RandomAccessFile(output,"rw").use{finished->
                                NexusAudioStudioTiming.render(input,finished,clock.frames,outputFrames,clock.rate,2,signal::throwIfCanceled)
                            }}
                        }
                        val sha=if(raw==output)naturalSha else {
                            val md=MessageDigest.getInstance("SHA-256")
                            output.inputStream().use{stream->val bytes=ByteArray(128*1024);while(true){
                                signal.throwIfCanceled();val n=stream.read(bytes);if(n<0)break;md.update(bytes,0,n)
                            }}
                            NexusCorpusProtocol.hex(md.digest())
                        }
                        require(NexusOriginalStore.matches(output,extent,sha){signal.throwIfCanceled()}){"Final mix failed byte verification."}
                        RandomAccessFile(output,"r").use{wave->
                            NexusSoundWaveContainer.verify(wave,outputFrames,2,null,NexusArrangement.header(outputFrames.toInt(),clock.rate,2))
                        }
                        return sha
                        }finally{if(raw!=output)raw.delete()}
                    }
                    var sha=render(scratch,masterGain)
                    var correction:JSONObject?=null
                    if(verifyOriginalMaster){
                        val before=NexusOriginalVoiceCorrection.measure(scratch,44L,outputFrames,2,signal::throwIfCanceled)
                        val report=JSONObject().put("schema","nexus.original-master-correction/1").put("predecessorSha256",sha)
                            .put("before",before.json()).put("initialGain",masterGain).put("selected",false).put("independentQualityAccepted",false)
                        // A 24-bit integer boundary was actually observed. Compare a
                        // mathematically derived two-unit headroom alternative, same
                        // exact layers, clock, relative gains and spectral balance.
                        // No amplitude change if no measured boundary exists.
                        if(before.clipped>0L&&masterGain>0.0&&extent<=NexusPhoneBudget.spendable(folder)){
                            val trim=masterGain*(8388606.0/8388608.0)
                            val candidate=File.createTempFile("nexus-master-correction-",".wav",folder)
                            try{
                                val revised=render(candidate,trim)
                                val after=NexusOriginalVoiceCorrection.measure(candidate,44L,outputFrames,2,signal::throwIfCanceled)
                                report.put("candidateSha256",revised).put("correctiveGain",trim).put("after",after.json())
                                if(after.clipped<before.clipped&&after.samples==before.samples&&after.nonzero>0){
                                    java.nio.file.Files.move(candidate.toPath(),scratch.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                                    sha=revised;report.put("selected",true)
                                }
                            }catch(e:android.os.OperationCanceledException){throw e}
                            catch(e:Exception){
                                // No failed alternate may replace or invalidate the
                                // already verified native master.
                                require(NexusOriginalStore.matches(scratch,extent,sha){signal.throwIfCanceled()})
                                report.put("correctionDeferred","Alternate master could not complete").put("alternativeFailureType",e.javaClass.simpleName)
                            }finally{candidate.delete()}
                        }else if(before.clipped>0L)report.put("correctionDeferred","actual working storage unavailable")
                        correction=report.put("selectedSha256",sha)
                    }
                    if(requireCleanOriginal){val clean=checkNotNull(correction);val selected=clean.getJSONObject(if(clean.getBoolean("selected"))"after"else "before")
                        require(selected.getLong("nonzero")>0&&selected.getLong("clipped")==0L){"Exact original master retained source parts but did not qualify"}}
                    val overlapProof=if(requiredAudibleSpans.isNotEmpty()){
                        val measurements=JSONArray(requiredAudibleSpans.map{(first,end)->signal.throwIfCanceled()
                            val measured=NexusOriginalVoiceCorrection.measure(scratch,Math.addExact(44L,Math.multiplyExact(first,6L)),end-first,2,signal::throwIfCanceled)
                            require(measured.nonzero>0&&measured.clipped==0L){"Measured simultaneous interval disappeared or clipped in the delivered mix"}
                            JSONObject().put("first",first).put("end",end).put("actual",measured.json())})
                        JSONObject().put("source",sha).put("spanDigest",NexusCorpusProtocol.digest(JSONObject().put("spans",overlapSpans)))
                            .put("observedSpans",requiredAudibleSpans.size).put("measurements",NexusCorpusProtocol.digest(JSONObject().put("measured",measurements)))
                    }else null
                    layers.forEach{it.sound.source(c,signal,project)}
                    signal.throwIfCanceled()
                    val receipt=JSONObject(spec.toString()).put("outputSha256",sha).put("outputBytes",extent)
                    if(mastered){receipt.put("masterGain",masterGain);masterPeak?.let{receipt.put("masterPeak",it)}}
                    correction?.let{receipt.put("masterCorrection",it)}
                    overlapProof?.let{receipt.put("verifiedOverlapPcm",it)}
                    verifiedReceipt(receipt,sha)
                    // The completed render is first made discoverable by its exact
                    // durable pending receipt. An interrupted or uncertain registry
                    // commit can now finish without recomputing the arrangement.
                    java.nio.file.Files.move(scratch.toPath(),dest.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE)
                    syncFolder();write(pending,receipt)
                    return admit(receipt,stageVerified=true)
                }finally{scratch.delete()}
            }
        }
    }
}
