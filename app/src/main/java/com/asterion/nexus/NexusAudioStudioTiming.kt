package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject
import java.io.File
import java.io.FilterInputStream
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.math.*

/** Frame-exact, bounded time-domain overlap/add of a newly rendered
 * performance. Sample rate and local pitch periods stay on the original
 * clock. The natural native take remains private and independently verified.
 * This is an audio delivery operation, not a new Voice model. */
internal object NexusAudioStudioTiming{
    fun targetFrames(micros:Long,rate:Int):Long=
        Math.addExact(Math.multiplyExact(micros,rate.toLong()),500_000L)/1_000_000L
    private fun sample(bytes:ByteArray,i:Int):Int{
        val n=(bytes[i].toInt() and 255) or ((bytes[i+1].toInt() and 255) shl 8) or ((bytes[i+2].toInt() and 255) shl 16)
        return (n shl 8) shr 8
    }
    private fun store(bytes:ByteArray,i:Int,n:Int){
        bytes[i]=n.toByte();bytes[i+1]=(n shr 8).toByte();bytes[i+2]=(n shr 16).toByte()
    }
    internal fun render(source:RandomAccessFile,out:RandomAccessFile,frames:Long,target:Long,rate:Int,channels:Int,check:()->Unit){
        require(frames>0&&target>0&&target<=Int.MAX_VALUE&&rate>0&&channels>0)
        val stride=Math.multiplyExact(channels,3)
        val window=minOf(frames,target,maxOf(2L,rate/50L)).toInt()
        val hop=maxOf(1,window/2)
        val offsetSearch=maxOf(1,rate/200)
        val maximumStart=frames-window
        fun read(start:Long,length:Int):ByteArray{
            require(start>=0&&start+length<=frames)
            return ByteArray(Math.multiplyExact(length,stride)).also{source.seek(44+start*stride);source.readFully(it)}
        }
        out.setLength(0);out.write(NexusArrangement.header(target.toInt(),rate,channels))
        var previous=read(0,window)
        var written=0L
        fun emit(bytes:ByteArray,count:Int){
            val length=minOf(count.toLong(),target-written).toInt()
            if(length>0){out.write(bytes,0,length*stride);written+=length}
        }
        while(written+window<target){
            check();emit(previous,hop)
            val overlap=window-hop
            val wanted=((written.toDouble()/maxOf(1L,target-window))*maximumStart).roundToLong().coerceIn(0,maximumStart)
            val lower=maxOf(0,wanted-offsetSearch)
            val upper=minOf(maximumStart,wanted+offsetSearch)
            val region=read(lower,Math.toIntExact(upper-lower+window))
            var chosen=wanted;var best=Double.NEGATIVE_INFINITY
            // Phase-match the common overlap. A normalized channel-aware
            // correlation avoids preferring loud unrelated windows.
            val step=maxOf(1,rate/8000)
            for(at in lower..upper step step.toLong()){
                var dot=0.0;var a=0.0;var b=0.0
                val local=(at-lower).toInt()
                for(i in 0 until overlap step step)for(ch in 0 until channels){
                    val x=sample(previous,(hop+i)*stride+ch*3).toDouble()
                    val y=sample(region,(local+i)*stride+ch*3).toDouble()
                    dot+=x*y;a+=x*x;b+=y*y
                }
                val correlation=if(a>0&&b>0)dot/sqrt(a*b) else 0.0
                val score=correlation-0.01*abs(at-wanted)/maxOf(1,offsetSearch)
                if(score>best){best=score;chosen=at}
            }
            val local=Math.toIntExact((chosen-lower)*stride)
            val next=region.copyOfRange(local,local+window*stride)
            for(i in 0 until overlap)for(ch in 0 until channels){
                val weight=(i+1.0)/(overlap+1.0)
                val before=sample(previous,(hop+i)*stride+ch*3)
                val after=sample(next,i*stride+ch*3)
                store(next,i*stride+ch*3,(before*(1.0-weight)+after*weight).roundToInt().coerceIn(-8388608,8388607))
            }
            previous=next
        }
        emit(previous,window)
        require(written==target){"The fitted performance did not reach the requested sample clock."}
        NexusSoundWaveContainer.finalizePcm(out,target,channels,NexusArrangement.header(target.toInt(),rate,channels),check)
    }
    fun publish(c:Context,saved:NexusIntegratedResults.Saved,micros:Long,signal:CancellationSignal):NexusRegistry.Item{
        val sound=E04Sound.approve(c,saved,signal,saved.project)
        val target=targetFrames(micros,sound.rate)
        require(target>0&&target<=Int.MAX_VALUE){"Duration exceeds the installed WAV container."}
        val extent=NexusSoundWaveContainer.alignedBytes(target,sound.channels)
        val spec=JSONObject().put("schema","nexus.audio-clock-fit/1").put("source",sound.json())
            .put("targetFrames",target).put("sampleRate",sound.rate).put("method","phase-matched-overlap-add/1")
        val key=NexusCorpusProtocol.digest(spec)
        val registry=NexusRegistry(c);val identity="clock-fit/1/$key"
        val dir=File(c.noBackupFilesDir.canonicalFile,"nexus-audio-clock-fit").also{require(it.isDirectory||it.mkdirs())}
        fun complete(item:NexusRegistry.Item):NexusRegistry.Item{
            require(item.length==extent&&registry.retainedOutput(item))
            RandomAccessFile(registry.original(item),"r").use{wave->
                NexusSoundWaveContainer.verify(wave,target,sound.channels,
                    NexusSoundWaveContainer.pad(target,sound.channels).takeIf{it!=0},NexusArrangement.header(target.toInt(),sound.rate,sound.channels))
            }
            val receipt=android.util.AtomicFile(File(dir,"$key.json"))
            val f=receipt.startWrite()
            try{f.write(JSONObject(spec.toString()).put("outputSha256",item.sha256).put("location",item.locationId).toString().toByteArray());receipt.finishWrite(f)}
            catch(e:Exception){receipt.failWrite(f);throw e}
            runCatching{NexusCloudPublication.enqueueIfConnected(c,item)}
            return item
        }
        registry.findSourceIdentity("nexus-sound","device",identity)?.let{prior->
            if(prior.length==extent&&registry.retainedOutput(prior))return complete(prior)
        }
        require(extent<=NexusPhoneBudget.spendable(dir)/2){"Not enough available storage for the fitted recording."}
        val output=File(dir,"$key.part")
        val source=sound.source(c,signal,saved.project)
        try{
            RandomAccessFile(source,"r").use{input->RandomAccessFile(output,"rw").use{
                if(sound.samples.toLong()==target){
                    input.seek(0);it.setLength(0);val buffer=ByteArray(128*1024)
                    while(true){signal.throwIfCanceled();val n=input.read(buffer);if(n<0)break;it.write(buffer,0,n)}
                    NexusSoundWaveContainer.finalizePcm(it,target,sound.channels,NexusArrangement.header(target.toInt(),sound.rate,sound.channels),signal::throwIfCanceled)
                }else render(input,it,sound.samples.toLong(),target,sound.rate,sound.channels,signal::throwIfCanceled)
            }}
            require(output.length()==extent)
            val md=MessageDigest.getInstance("SHA-256")
            output.inputStream().use{stream->val b=ByteArray(128*1024);while(true){signal.throwIfCanceled();val n=stream.read(b);if(n<0)break;md.update(b,0,n)}}
            val sha=NexusCorpusProtocol.hex(md.digest())
            val item=output.inputStream().use{stream->
                registry.ingest(object:FilterInputStream(stream){
                    override fun read():Int{signal.throwIfCanceled();return super.read()}
                    override fun read(b:ByteArray,off:Int,len:Int):Int{signal.throwIfCanceled();return super.read(b,off,len)}
                },"Voice-${sha.take(12)}.wav","audio/wav","nexus-sound","device",identity,extent,sha)
            }
            require(item.sha256==sha&&item.length==extent&&registry.retainedOutput(item))
            return complete(item)
        }finally{output.delete()}
    }
}
