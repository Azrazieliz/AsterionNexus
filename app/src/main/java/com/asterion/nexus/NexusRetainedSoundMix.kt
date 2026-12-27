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
    data class Saved(val item:NexusRegistry.Item,val queued:Boolean)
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
    fun publish(c:Context,layers:List<Layer>,project:String?,signal:CancellationSignal,voiceBalance:Boolean=false,automaticMaster:Boolean=false):Saved{
        require(!voiceBalance||layers.any{it.sound.profile=="E05"}&&layers.any{it.sound.profile=="E06"}&&layers.all{it.sound.profile in setOf("E05","E06")})
        val clock=timeline(layers)
        signal.throwIfCanceled()
        val files=layers.associate{it.sound to it.sound.source(c,signal,project)}
        val spec=JSONObject().put("schema","nexus.retained-sound-mix/1").put("project",project.orEmpty())
            .put("sampleRate",clock.rate).put("frames",clock.frames).put("quantization","pcm24-stereo")
            .put("sources",JSONArray(layers.map{JSONObject().put("sound",it.sound.json()).put("startUs",it.startUs).put("level",it.level)}))
            .apply{if(voiceBalance)put("mixPolicy",NexusVoiceBalance.POLICY)}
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
            for(field in listOf("outputSha256","outputBytes","libraryLocation","masterPeak","masterGain"))exact.remove(field)
            if(mastered){
                val gain=receipt.getDouble("masterGain")
                require(if(!receipt.has("masterPeak"))gain==1.0&&!NexusSoundMasterGain.surveyRequired(layers.map{it.level},voiceBalance)
                    else gain==NexusSoundMasterGain.gain(receipt.getDouble("masterPeak")))
            }else require(!receipt.has("masterPeak")&&!receipt.has("masterGain"))
            require(NexusCorpusProtocol.digest(exact)==key&&receipt.getString("outputSha256")==previous.sha256&&
                receipt.getLong("outputBytes")==extent&&previous.length==extent&&previous.mime=="audio/wav"){
                "The saved mix receipt differs from this exact layer plan."
            }
            if(registry.verifyOriginal(previous)){
                signal.throwIfCanceled()
                for(layer in layers)if(registry.find(layer.sound.sha)!=null)
                    registry.linkDerivative(previous.sha256,layer.sound.sha,"derived_from",identity)
                return Saved(previous,runCatching{NexusCloudPublication.enqueueIfConnected(c,previous)}.getOrDefault(false))
            }
        }
        require(extent<=NexusPhoneBudget.spendable(c.cacheDir)/2){"Free space for the mix and its Library copy."}
        val dest=File.createTempFile("nexus-sound-mix-",".wav",c.cacheDir)
        try{
            val digest=MessageDigest.getInstance("SHA-256")
            val masterPeak=if(mastered&&NexusSoundMasterGain.surveyRequired(layers.map{it.level},voiceBalance))
                NexusAnimationSound.peak24(clock.placements,files,clock.rate,clock.frames,signal::throwIfCanceled,voiceBalance,spectralBalance)
                else null
            val masterGain=masterPeak?.let(NexusSoundMasterGain::gain)?:1.0
            dest.outputStream().use{stream->
                DigestOutputStream(stream,digest).use{out->
                    out.write(NexusArrangement.header(clock.frames.toInt(),clock.rate,2))
                    var written=44L
                    var nextCheck=0L
                    NexusAnimationSound.renderMaster24(clock.placements,files,clock.rate,clock.frames,signal::throwIfCanceled,voiceBalance,spectralBalance,masterGain){data,count->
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
            require(NexusOriginalStore.matches(dest,extent,sha){signal.throwIfCanceled()}){"Mix failed byte verification."}
            RandomAccessFile(dest,"r").use{wave->
                NexusSoundWaveContainer.verify(wave,clock.frames,2,null,NexusArrangement.header(clock.frames.toInt(),clock.rate,2))
            }
            layers.forEach{it.sound.source(c,signal,project)}
            signal.throwIfCanceled()
            val item=dest.inputStream().use{stream->
                val checked=object:FilterInputStream(stream){
                    override fun read():Int{signal.throwIfCanceled();return super.read()}
                    override fun read(b:ByteArray,off:Int,len:Int):Int{signal.throwIfCanceled();return super.read(b,off,len)}
                }
                registry.ingest(checked,"Mix-${sha.take(12)}.wav","audio/wav","nexus-sound","device",identity,extent,sha)
            }
            require(item.sha256==sha&&item.length==extent&&registry.verifyOriginal(item))
            val receipt=spec.put("outputSha256",sha).put("outputBytes",extent).put("libraryLocation",item.locationId)
            if(mastered){receipt.put("masterGain",masterGain);masterPeak?.let{receipt.put("masterPeak",it)}}
            val out=journal.startWrite()
            try{out.write(NexusCorpusProtocol.utf8(receipt.toString()));journal.finishWrite(out)}
            catch(e:Exception){journal.failWrite(out);throw e}
            for(layer in layers)if(registry.find(layer.sound.sha)!=null)
                registry.linkDerivative(item.sha256,layer.sound.sha,"derived_from",identity)
            signal.throwIfCanceled()
            return Saved(item,runCatching{NexusCloudPublication.enqueueIfConnected(c,item)}.getOrDefault(false))
        }finally{dest.delete()}
    }
}
