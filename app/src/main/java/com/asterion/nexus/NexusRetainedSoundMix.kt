package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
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
    fun publish(c:Context,layers:List<Layer>,project:String?,signal:CancellationSignal,voiceBalance:Boolean=false,automaticMaster:Boolean=false,verifyOriginalMaster:Boolean=false,requireCleanOriginal:Boolean=false,requiredAudibleSpans:List<Pair<Long,Long>> = emptyList()):Saved{
        require(!requireCleanOriginal||verifyOriginalMaster)
        require(!voiceBalance||layers.any{it.sound.profile=="E05"}&&layers.any{it.sound.profile=="E06"}&&layers.all{it.sound.profile in setOf("E05","E06")})
        val clock=timeline(layers)
        signal.throwIfCanceled()
        val files=layers.associate{it.sound to it.sound.source(c,signal,project)}
        val spec=JSONObject().put("schema","nexus.retained-sound-mix/1").put("project",project.orEmpty())
            .put("sampleRate",clock.rate).put("frames",clock.frames).put("quantization","pcm24-stereo")
            .put("sources",JSONArray(layers.map{JSONObject().put("sound",it.sound.json()).put("startUs",it.startUs).put("level",it.level)}))
            .apply{if(voiceBalance)put("mixPolicy",NexusVoiceBalance.POLICY)}
        require(requiredAudibleSpans.isEmpty()||requireCleanOriginal&&requiredAudibleSpans.all{(first,end)->first>=0&&end>first&&end<=clock.frames})
        val overlapSpans=JSONArray(requiredAudibleSpans.map{(first,end)->JSONObject().put("first",first).put("end",end)})
        if(requiredAudibleSpans.isNotEmpty())spec.put("requiredAudibleSpans",overlapSpans)
        val extent=44+6*clock.frames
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
        val previous=registry.findSourceIdentity("nexus-sound","device",identity)
        if(previous!=null&&(journal.baseFile.exists()||File(journal.baseFile.path+".bak").exists())){
            val receipt=journal.openRead().use{
                require(it.channel.size() in 1..8L*1024*1024)
                JSONObject(it.readBytes().toString(Charsets.UTF_8))
            }
            val exact=JSONObject(receipt.toString())
            for(field in listOf("outputSha256","outputBytes","libraryLocation","masterPeak","masterGain","masterCorrection","verifiedOverlapPcm"))exact.remove(field)
            if(mastered){
                val gain=receipt.getDouble("masterGain")
                require(if(!receipt.has("masterPeak"))gain==1.0&&!NexusSoundMasterGain.surveyRequired(layers.map{it.level},voiceBalance)
                    else gain==NexusSoundMasterGain.gain(receipt.getDouble("masterPeak")))
            }else require(!receipt.has("masterPeak")&&!receipt.has("masterGain"))
            val correction=receipt.optJSONObject("masterCorrection")
            if(verifyOriginalMaster){
                require(correction!=null&&correction.getString("schema")=="nexus.original-master-correction/1"&&
                    correction.getString("selectedSha256")==previous.sha256&&!correction.getBoolean("independentQualityAccepted"))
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
            if(requiredAudibleSpans.isNotEmpty())require(overlapProof!=null&&overlapProof.getString("source")==previous.sha256&&
                overlapProof.getString("spanDigest")==NexusCorpusProtocol.digest(JSONObject().put("spans",overlapSpans))&&overlapProof.getInt("observedSpans")==requiredAudibleSpans.size&&
                NexusCorpusProtocol.sha.matches(overlapProof.getString("measurements")))else require(overlapProof==null)
            require(NexusCorpusProtocol.digest(exact)==key&&receipt.getString("outputSha256")==previous.sha256&&
                receipt.getLong("outputBytes")==extent&&previous.length==extent&&previous.mime=="audio/wav"){
                "The saved mix receipt differs from this exact layer plan."
            }
            if(registry.retainedOutput(previous)){
                signal.throwIfCanceled()
                for(layer in layers)if(registry.find(layer.sound.sha)!=null)
                    registry.linkDerivative(previous.sha256,layer.sound.sha,"derived_from",identity)
                return Saved(previous,runCatching{NexusCloudPublication.enqueueIfConnected(c,previous)}.getOrDefault(false),correction,overlapProof)
            }
        }
        require(extent<=NexusPhoneBudget.spendable(c.cacheDir)/2){"Free space for the mix and its Library copy."}
        val dest=File.createTempFile("nexus-sound-mix-",".wav",c.cacheDir)
        try{
            val masterPeak=if(mastered&&NexusSoundMasterGain.surveyRequired(layers.map{it.level},voiceBalance))
                NexusAnimationSound.peak24(clock.placements,files,clock.rate,clock.frames,signal::throwIfCanceled,voiceBalance,spectralBalance)
                else null
            val masterGain=masterPeak?.let(NexusSoundMasterGain::gain)?:1.0
            fun render(output:File,gain:Double):String{
                val digest=MessageDigest.getInstance("SHA-256")
                output.outputStream().use{stream->
                    DigestOutputStream(stream,digest).use{out->
                        out.write(NexusArrangement.header(clock.frames.toInt(),clock.rate,2))
                        var written=44L
                        var nextCheck=0L
                        NexusAnimationSound.renderMaster24(clock.placements,files,clock.rate,clock.frames,signal::throwIfCanceled,voiceBalance,spectralBalance,gain){data,count->
                            signal.throwIfCanceled()
                            if(written>=nextCheck){
                                require(extent-written<=NexusPhoneBudget.spendable(c.cacheDir)){"Not enough storage to finish this mix."}
                                nextCheck=written+8L*1024*1024
                            }
                            out.write(data,0,count);written+=count
                        }
                        require(written==extent)
                        out.flush();stream.fd.sync()
                    }
                }
                val sha=NexusCorpusProtocol.hex(digest.digest())
                require(NexusOriginalStore.matches(output,extent,sha){signal.throwIfCanceled()}){"Mix failed byte verification."}
                RandomAccessFile(output,"r").use{wave->
                    NexusSoundWaveContainer.verify(wave,clock.frames,2,null,NexusArrangement.header(clock.frames.toInt(),clock.rate,2))
                }
                return sha
            }
            var sha=render(dest,masterGain)
            var correction:JSONObject?=null
            if(verifyOriginalMaster){
                val before=NexusOriginalVoiceCorrection.measure(dest,44L,clock.frames,2,signal::throwIfCanceled)
                val report=JSONObject().put("schema","nexus.original-master-correction/1").put("predecessorSha256",sha)
                    .put("before",before.json()).put("initialGain",masterGain).put("selected",false).put("independentQualityAccepted",false)
                // A 24-bit integer boundary was actually observed. Compare a
                // mathematically derived two-unit headroom alternative, same
                // exact layers, clock, relative gains and spectral balance.
                // No amplitude change if no measured boundary exists.
                if(before.clipped>0L&&masterGain>0.0&&extent<=NexusPhoneBudget.spendable(c.cacheDir)){
                    val trim=masterGain*(8388606.0/8388608.0)
                    val candidate=File.createTempFile("nexus-master-correction-",".wav",c.cacheDir)
                    try{
                        val revised=render(candidate,trim)
                        val after=NexusOriginalVoiceCorrection.measure(candidate,44L,clock.frames,2,signal::throwIfCanceled)
                        report.put("candidateSha256",revised).put("correctiveGain",trim).put("after",after.json())
                        if(after.clipped<before.clipped&&after.samples==before.samples&&after.nonzero>0){
                            java.nio.file.Files.move(candidate.toPath(),dest.toPath(),java.nio.file.StandardCopyOption.ATOMIC_MOVE,java.nio.file.StandardCopyOption.REPLACE_EXISTING)
                            sha=revised;report.put("selected",true)
                        }
                    }catch(e:android.os.OperationCanceledException){throw e}
                    catch(e:Exception){
                        // No failed alternate may replace or invalidate the
                        // already verified native master.
                        require(NexusOriginalStore.matches(dest,extent,sha){signal.throwIfCanceled()})
                        report.put("correctionDeferred","Alternate master could not complete").put("alternativeFailureType",e.javaClass.simpleName)
                    }finally{candidate.delete()}
                }else if(before.clipped>0L)report.put("correctionDeferred","actual working storage unavailable")
                correction=report.put("selectedSha256",sha)
            }
            if(requireCleanOriginal){val clean=checkNotNull(correction);val selected=clean.getJSONObject(if(clean.getBoolean("selected"))"after"else "before")
                require(selected.getLong("nonzero")>0&&selected.getLong("clipped")==0L){"Exact original duet master retained source parts but did not qualify"}}
            val overlapProof=if(requiredAudibleSpans.isNotEmpty()){
                val measurements=JSONArray(requiredAudibleSpans.map{(first,end)->signal.throwIfCanceled()
                    val measured=NexusOriginalVoiceCorrection.measure(dest,Math.addExact(44L,Math.multiplyExact(first,6L)),end-first,2,signal::throwIfCanceled)
                    require(measured.nonzero>0&&measured.clipped==0L){"Measured simultaneous interval disappeared or clipped in the delivered mix"}
                    JSONObject().put("first",first).put("end",end).put("actual",measured.json())})
                JSONObject().put("source",sha).put("spanDigest",NexusCorpusProtocol.digest(JSONObject().put("spans",overlapSpans)))
                    .put("observedSpans",requiredAudibleSpans.size).put("measurements",NexusCorpusProtocol.digest(JSONObject().put("measured",measurements)))
            }else null
            layers.forEach{it.sound.source(c,signal,project)}
            signal.throwIfCanceled()
            val item=dest.inputStream().use{stream->
                val checked=object:FilterInputStream(stream){
                    override fun read():Int{signal.throwIfCanceled();return super.read()}
                    override fun read(b:ByteArray,off:Int,len:Int):Int{signal.throwIfCanceled();return super.read(b,off,len)}
                }
                registry.ingest(checked,"Mix-${sha.take(12)}.wav","audio/wav","nexus-sound","device",identity,extent,sha)
            }
            require(item.sha256==sha&&item.length==extent&&registry.retainedOutput(item))
            val receipt=spec.put("outputSha256",sha).put("outputBytes",extent).put("libraryLocation",item.locationId)
            if(mastered){receipt.put("masterGain",masterGain);masterPeak?.let{receipt.put("masterPeak",it)}}
            correction?.let{receipt.put("masterCorrection",it)}
            overlapProof?.let{receipt.put("verifiedOverlapPcm",it)}
            val out=journal.startWrite()
            try{out.write(NexusCorpusProtocol.utf8(receipt.toString()));journal.finishWrite(out)}
            catch(e:Exception){journal.failWrite(out);throw e}
            for(layer in layers)if(registry.find(layer.sound.sha)!=null)
                registry.linkDerivative(item.sha256,layer.sound.sha,"derived_from",identity)
            signal.throwIfCanceled()
            return Saved(item,runCatching{NexusCloudPublication.enqueueIfConnected(c,item)}.getOrDefault(false),correction,overlapProof)
        }finally{dest.delete()}
    }
}
