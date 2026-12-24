package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import java.io.File
import java.io.RandomAccessFile
import java.security.DigestOutputStream
import java.security.MessageDigest

/** Only exact selected Library originals are edited. The source remains
 * immutable, and the derivative is admitted through the ordinary Library. */
internal object NexusPcmLibraryEdit {
    data class Source(val item:NexusRegistry.Item,val format:NexusPcmEdit.Format)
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
    fun inspect(c:Context,original:NexusRegistry.Item,signal:CancellationSignal):Source{
        val item=exact(c,original)
        return NexusCloudRetention.processingFile(c,item){signal.isCanceled}.use{lease->
            active(signal)
            RandomAccessFile(lease.file,"r").use{Source(item,NexusPcmEdit.inspect(it))}
        }
    }
    fun save(c:Context,source:Source,plan:NexusPcmEdit.Plan,signal:CancellationSignal):Saved{
        val item=exact(c,source.item)
        val registry=NexusRegistry(c)
        val expected=NexusPcmEdit.outputBytes(source.format,plan)
        require(expected<=NexusPhoneBudget.spendable(c.cacheDir)/2){
            "Free space for the edited WAV and its verified Library copy"
        }
        val identity="nexus-pcm-edit-v1:${item.sha256}:${plan.first}:${plan.end}:${plan.channel}:${java.lang.Double.toHexString(plan.gainDb)}"
        var scratch:File?=null
        try{
            registry.job(identity,"QUEUED",0,null)
            return NexusCloudRetention.processingFile(c,item){signal.isCanceled}.use{lease->
                active(signal)
                require(expected<=NexusPhoneBudget.spendable(c.cacheDir)/2){"Not enough storage for the output and Library copy"}
                val output=File.createTempFile("nexus-pcm-edit-",".wav",c.cacheDir).also{scratch=it}
                val digest=MessageDigest.getInstance("SHA-256")
                val result=RandomAccessFile(lease.file,"r").use{inFile->
                    val f=NexusPcmEdit.inspect(inFile)
                    require(f.offset==source.format.offset&&f.frames==source.format.frames&&
                        f.rate==source.format.rate&&f.channels==source.format.channels&&f.bits==source.format.bits)
                    output.outputStream().use{stream->
                        DigestOutputStream(stream,digest).use{out->
                            NexusPcmEdit.edit(inFile,f,plan,out){active(signal)}.also{stream.fd.sync()}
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
                val label=if(plan.channel>=0)"channel ${plan.channel+1}" else "audio edit"
                val kept=output.inputStream().use{registry.ingestForPublication(it,
                    NexusDerivativePolicy.name(item.displayName,label,"wav"),"audio/wav","nexus-derivative",
                    "device",identity,expected,sha)}
                require(kept.sha256==sha&&registry.verifyOriginal(kept)){"Saved Library edit failed verification"}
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
