package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.math.min

/** Raw acoustic observations are not transcripts, identity enrollment or a
 * performance generator. Read exact local originals, normalize only the
 * analysis clock, and provide actual adjacent observed samples to the
 * existing native E06 component curriculum. Large WAVs use random access;
 * compressed originals use the existing private decoder, never the network. */
internal object NexusVoiceAcousticInput {
    const val RATE=48_000
    internal class ShortOriginal(val frames:Long,val required:Long):IllegalArgumentException("The verified acoustic original has only $frames of $required required observed frames")
    private val p=NexusCorpusProtocol
    internal fun projectedFrames(frames:Long,rate:Int):Long{
        require(frames>0&&rate in 8000..192000)
        return if(rate<=RATE)Math.addExact(Math.multiplyExact(frames-1,RATE.toLong())/rate,1)
            else Math.multiplyExact(frames,RATE.toLong())/rate
    }
    /** All positions lie strictly within the observed PCM. For downsampling
     * integrate the overlapping original frame intervals, instead of folding
     * high-frequency energy by selecting a single arbitrary sample. */
    internal fun project(index:Long,sourceFrames:Long,rate:Int,read:(Long)->Float):Float{
        require(index in 0 until projectedFrames(sourceFrames,rate))
        val first=Math.multiplyExact(index,rate.toLong());val at=first/RATE;val phase=first%RATE
        if(rate<=RATE){
            val a=read(at).toDouble();if(phase==0L)return a.toFloat()
            val b=read(at+1).toDouble();return ((a*(RATE-phase)+b*phase)/RATE).toFloat()
        }
        val stop=Math.addExact(first,rate.toLong());var cursor=first;var total=0.0
        while(cursor<stop){
            val frame=cursor/RATE;val end=min(stop,Math.multiplyExact(frame+1,RATE.toLong()))
            total+=read(frame)*(end-cursor);cursor=end
        }
        return (total/rate).toFloat()
    }
    private fun hash(file:File,signal:CancellationSignal):String{
        val digest=MessageDigest.getInstance("SHA-256")
        file.inputStream().use{input->val block=ByteArray(131072);while(true){signal.throwIfCanceled();val n=input.read(block);if(n<0)break;require(n>0);digest.update(block,0,n)}}
        return p.hex(digest.digest())
    }
    fun verify(c:Context,item:NexusRegistry.Item,signal:CancellationSignal):File{
        val file=NexusRegistry(c).original(item)
        require(file.isFile&&NexusOriginalStore.matches(file,item.length,item.sha256){signal.throwIfCanceled()}){
            "The exact approved audio original changed. Nothing was substituted."
        }
        return file
    }
    private fun format(file:File):NexusPcmEdit.Format?=try{RandomAccessFile(file,"r").use{NexusPcmEdit.inspect(it)}}catch(_:IOException){null}
    fun capture(c:Context,item:NexusRegistry.Item,course:NexusCreatorCurriculum,count:Int,signal:CancellationSignal,
                emit:(List<Number>,List<Number>)->Unit){
        val original=verify(c,item,signal)
        captureFile(c,original,item.sha256,item.length,course,count,signal,{verify(c,item,signal);Unit},emit)
        val observer=NexusVoiceObservations.retained(c,signal)
        if(observer!=null)NexusVoiceObservations.observe(c,observer,original,item.sha256,item.length,item.mime,signal,{verify(c,item,signal);Unit})
    }
    /** Caller holds the exact original lease and rechecks the verified source
     * at enrollment. The staged file is always the original, not generated audio. */
    fun captureFile(c:Context,original:File,sha:String,bytes:Long,course:NexusCreatorCurriculum,count:Int,
                    signal:CancellationSignal,current:()->Unit,emit:(List<Number>,List<Number>)->Unit,observeIdentity:Boolean=true){
        current();require(NexusOriginalStore.matches(original,bytes,sha){signal.throwIfCanceled()})
        var temporary:File?=null
        try{
            val directly=format(original)
            val pcm=if(directly!=null)original else File.createTempFile("e06-acoustic-",".wav",c.cacheDir).also{temporary=it
                require(NexusPhoneBudget.spendable(c.cacheDir)>44L){"Free space for actual audio decoding."}
                NexusAnimationOriginalAudio.convertExistingToWav(original,it,signal,acoustic=true)}
            val layout=directly?:checkNotNull(format(pcm))
            require(layout.channels in 1..64&&layout.rate in 8000..192000){"The actual acoustic layout is unsupported by this component."}
            val frames=projectedFrames(layout.frames,layout.rate)
            val required=course.requiredAcousticFrames()
            if(frames<required){
                // Permanent incompatibility is recorded only for an exact
                // decoded clock, never for a missing or failed download.
                current();require(NexusOriginalStore.matches(original,bytes,sha){signal.throwIfCanceled()})
                throw ShortOriginal(frames,required)
            }
            val projection=JSONObject().put("schema","nexus.voice-acoustic-observation/1")
                .put("originalSha256",sha).put("originalBytes",bytes)
                .put("decodedSha256",if(temporary==null)sha else hash(pcm,signal))
                .put("sourceRate",layout.rate).put("sourceChannels",layout.channels).put("sourceFrames",layout.frames)
                .put("decodedBits",layout.bits).put("observedRate",RATE).put("observedFrames",frames)
                .put("projection","channel-mean-rational-linear-or-area/1")
            RandomAccessFile(pcm,"r").use{file->
                val width=layout.bits/8;val block=ByteArray(4096*layout.align)
                var first=-1L;var length=0
                fun observed(i:Long):Float{
                    require(i in 0 until layout.frames);if(i<first||i>=first+length){
                        signal.throwIfCanceled();first=i/4096*4096;length=min(4096L,layout.frames-first).toInt()
                        file.seek(Math.addExact(layout.offset,Math.multiplyExact(first,layout.align.toLong())))
                        file.readFully(block,0,length*layout.align)
                    }
                    val base=(i-first).toInt()*layout.align;var sum=0.0
                    for(ch in 0 until layout.channels){
                        val at=base+ch*width;var value=0
                        for(b in 0 until width)value=value or ((block[at+b].toInt() and 255) shl (8*b))
                        if(width==2)value=value.toShort().toInt() else if(width==3)value=(value shl 8) shr 8
                        sum+=value/(1L shl (layout.bits-1)).toDouble()
                    }
                    return (sum/layout.channels).toFloat()
                }
                val input:(Long)->Float={index->project(index,layout.frames,layout.rate,::observed)}
                course.voiceObserved(sha,frames,projection,count,signal::throwIfCanceled,input,emit)
                val observer=if(observeIdentity)NexusVoiceObservations.retainedWindow(c,signal) else null
                // Each retained lesson now advances the exact whole-source
                // observation clock. Previously the same strongest window
                // was chosen on every visit, even after its receipt existed.
                if(observer!=null)try{
                    NexusVoiceObservations.advanceWindowCoverage(c,observer,projection,count,input,signal,current)
                }catch(e:android.os.OperationCanceledException){throw e}catch(_:Exception){
                    // A missing observation receipt or unavailable observer
                    // is not a failure of the independent acoustic lesson.
                    // Recheck the actual original/authority; never hide its loss.
                    signal.throwIfCanceled();current()
                }
            }
            current();require(NexusOriginalStore.matches(original,bytes,sha){signal.throwIfCanceled()})
        }finally{temporary?.delete()}
    }
}
