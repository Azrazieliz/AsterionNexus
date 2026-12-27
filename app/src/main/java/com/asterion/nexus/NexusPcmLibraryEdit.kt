package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import java.io.File
import java.io.RandomAccessFile
import java.io.IOException
import java.security.DigestOutputStream
import java.security.MessageDigest

/** Only exact selected Library originals are edited. The source remains
 * immutable, and the derivative is admitted through the ordinary Library. */
internal object NexusPcmLibraryEdit {
    data class Source(val item:NexusRegistry.Item,val format:NexusPcmEdit.Format,val decodedSha:String?=null)
    data class Saved(val item:NexusRegistry.Item,val result:NexusPcmEdit.Result,val queued:Boolean)
    private fun exact(c:Context,original:NexusRegistry.Item):NexusRegistry.Item =
        requireNotNull(NexusRegistry(c).findLocation(original.locationId,original.sha256))
            .also{require(it.registeredSelectionKey()==original.registeredSelectionKey()){
                "The selected recording changed. Choose it again."
            }}
    private fun active(signal:CancellationSignal){
        signal.throwIfCanceled()
        if(Thread.currentThread().isInterrupted)throw java.io.InterruptedIOException("Audio edit stopped")
    }
    /** A WAV already in a supported PCM format is kept byte-exact. Other
     * media use the existing platform decoder into private 24-bit PCM.
     * Save reopens that same original and rechecks the exact decoded digest. */
    private fun <T> withPcm(c:Context,original:File,signal:CancellationSignal,
                            block:(File,NexusPcmEdit.Format,String?)->T):T{
        val direct=try{RandomAccessFile(original,"r").use{NexusPcmEdit.inspect(it)}}catch(e:IOException){null}
        if(direct!=null)return block(original,direct,null)
        active(signal)
        val stage=File.createTempFile("nexus-decoded-pcm-",".wav",c.cacheDir)
        try{
            val digest=NexusAnimationOriginalAudio.convertExistingToWav(original,stage,signal)
            val format=RandomAccessFile(stage,"r").use{NexusPcmEdit.inspect(it)}
            return block(stage,format,digest)
        }finally{stage.delete()}
    }
    fun inspect(c:Context,original:NexusRegistry.Item,signal:CancellationSignal):Source{
        val item=exact(c,original)
        return NexusCloudRetention.processingFile(c,item){signal.isCanceled}.use{lease->
            active(signal)
            withPcm(c,lease.file,signal){_,format,digest->Source(item,format,digest)}
        }
    }
    fun save(c:Context,source:Source,plan:NexusPcmEdit.Plan,signal:CancellationSignal):Saved{
        val item=exact(c,source.item)
        val registry=NexusRegistry(c)
        val expected=NexusPcmEdit.outputBytes(source.format,plan)
        require(expected<=NexusPhoneBudget.spendable(c.cacheDir)/2){
            "Free space for the edited WAV and its verified Library copy"
        }
        val identity="nexus-pcm-edit-v1:${item.sha256}:${plan.first}:${plan.end}:${plan.channel}:${java.lang.Double.toHexString(plan.gainDb)}"+
            (source.decodedSha?.let{":decoded:$it"}.orEmpty())+
            (if(plan.loopBlendFrames>0)":closed-loop-v1:${plan.loopBlendFrames}" else "")
        var scratch:File?=null
        try{
            registry.job(identity,"QUEUED",0,null)
            return NexusCloudRetention.processingFile(c,item){signal.isCanceled}.use{lease->
                active(signal)
                require(expected<=NexusPhoneBudget.spendable(c.cacheDir)/2){"Not enough storage for the output and Library copy"}
                val output=File.createTempFile("nexus-pcm-edit-",".wav",c.cacheDir).also{scratch=it}
                val digest=MessageDigest.getInstance("SHA-256")
                val result=withPcm(c,lease.file,signal){pcm,f,decodedSha->
                    require(decodedSha==source.decodedSha&&f.offset==source.format.offset&&f.frames==source.format.frames&&
                        f.rate==source.format.rate&&f.channels==source.format.channels&&f.bits==source.format.bits){
                        "The actual decoded recording changed; reopen the source."
                    }
                    require(expected<=NexusPhoneBudget.spendable(c.cacheDir)/2){"Not enough storage for edited and retained WAVs"}
                    RandomAccessFile(pcm,"r").use{inFile->
                        output.outputStream().use{stream->
                            DigestOutputStream(stream,digest).use{out->
                                NexusPcmEdit.edit(inFile,f,plan,out){active(signal)}.also{stream.fd.sync()}
                            }
                        }
                    }
                }
                val sha=digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
                active(signal)
                require(result.bytes==expected&&NexusOriginalStore.matches(output,expected,sha){active(signal)}){
                    "Edited WAV failed independent readback"
                }
                RandomAccessFile(output,"r").use{view->
                    val f=NexusPcmEdit.inspect(view)
                    require(f.frames==result.frames&&f.rate==source.format.rate&&f.bits==source.format.bits&&
                        f.channels==(if(plan.channel<0)source.format.channels else 1)){"Edited WAV layout changed"}
                }
                require(NexusOriginalStore.matches(lease.file,item.length,item.sha256){active(signal)}){"Original changed during editing"}
                exact(c,item);active(signal)
                registry.job(identity,"VERIFIED",expected,null)
                val label=if(plan.loopBlendFrames>0)"loop" else if(plan.channel>=0)"channel ${plan.channel+1}" else "audio edit"
                val kept=output.inputStream().use{registry.ingestForPublication(it,
                    NexusDerivativePolicy.name(item.displayName,label,"wav"),"audio/wav","nexus-derivative",
                    "device",identity,expected,sha)}
                require(kept.sha256==sha&&registry.retainedOutput(kept)){"Saved Library edit failed verification"}
                if(kept.sha256!=item.sha256)registry.linkDerivative(kept.sha256,item.sha256,"derived_from",identity)
                registry.job(identity,"INDEXED",kept.length,null)
                val queued=runCatching{NexusCloudPublication.enqueueIfConnected(c,kept)}.getOrDefault(false)
                Saved(kept,result,queued)
            }
        }catch(e:Exception){
            runCatching{registry.job(identity,"FAILED",0,e.javaClass.simpleName)}
            throw e
        }finally{scratch?.delete()}
    }
}
