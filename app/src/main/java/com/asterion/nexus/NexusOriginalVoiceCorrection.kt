package com.asterion.nexus

import android.content.Context
import android.net.Uri
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import kotlin.math.sqrt

/** Actual delivered PCM is the trigger and comparator. The alternative is
 * the ordinary native E06 performance of the exact same original phrase,
 * then ordinary exact-phrase replacement verifies unrelated bytes. No
 * inferred intelligibility, performer identity or personal judgement. */
internal object NexusOriginalVoiceCorrection {
    private val p=NexusCorpusProtocol
    internal data class Pcm(val samples:Long,val nonzero:Long,val clipped:Long,val rms:Double){
        val saturation get()=clipped.toDouble()/samples
        fun json()=JSONObject().put("samples",samples).put("nonzero",nonzero).put("clipped",clipped).put("rms",rms)
    }
    internal fun measure(file:File,offset:Long,frames:Long,channels:Int,check:()->Unit):Pcm{
        require(offset>=44&&frames>0&&channels>0)
        val samples=Math.multiplyExact(frames,channels.toLong())
        val bytes=Math.multiplyExact(samples,3L)
        require(offset<=file.length()-bytes)
        var remaining=samples;var nonzero=0L;var clipped=0L;var energy=0.0
        val block=ByteArray(65535)
        RandomAccessFile(file,"r").use{wave->
            wave.seek(offset)
            while(remaining>0){
                check();val n=minOf(remaining,block.size/3L).toInt()
                wave.readFully(block,0,n*3)
                for(i in 0 until n){
                    val k=i*3
                    val value=(block[k].toInt() and 255) or ((block[k+1].toInt() and 255) shl 8) or (block[k+2].toInt() shl 16)
                    if(value!=0)nonzero++
                    if(value==8388607||value==-8388608)clipped++
                    val normalized=value/8388608.0;energy+=normalized*normalized
                }
                remaining-=n
            }
        }
        return Pcm(samples,nonzero,clipped,sqrt(energy/samples.toDouble()))
    }
    internal fun improves(old:Pcm,next:Pcm):Boolean=when{
        old.nonzero==0L->next.nonzero>0L&&next.clipped==0L
        old.clipped>0L->next.nonzero>0L&&next.saturation<old.saturation&&next.rms>0.0
        else->false
    }
    private fun phrase(take:NexusVoiceRetake.Take,index:Int,signal:CancellationSignal):Pcm{
        val item=take.phrases[index]
        return measure(take.wave,Math.addExact(item.offset,3L*take.channels*item.pause),item.frames.toLong(),take.channels,signal::throwIfCanceled)
    }
    private fun address(saved:NexusIntegratedResults.Saved)=JSONObject().put("id",saved.id).put("sha",saved.sha)
        .put("file",saved.file).put("bytes",saved.bytes).put("revision",saved.revision).put("producer",saved.producer)
    private fun open(c:Context,row:JSONObject,signal:CancellationSignal):NexusVoiceRetake.Take{
        val uri=Uri.Builder().scheme("content").authority(c.packageName+".generated-content").appendPath("E06")
            .appendPath(row.getString("id")).appendPath(row.getString("file")).build()
        val (saved,file)=NexusIntegratedResults.resolve(c,uri)
        require(saved.sha==row.getString("sha")&&saved.producer==row.getString("producer")&&saved.revision==row.getString("revision")&&saved.bytes==row.getLong("bytes"))
        NexusIntegratedResults.verify(file,saved,signal)
        return NexusVoiceRetake.inspect(c,saved,signal)
    }
    data class Result(val saved:NexusIntegratedResults.Saved,val unresolvedSilent:Boolean,val unresolvedClipping:Boolean)
    fun correct(c:Context,initial:NexusIntegratedResults.Saved,script:String,initiative:String,
                history:JSONArray,signal:CancellationSignal,checkpoint:()->Unit):Result{
        var best=NexusVoiceRetake.inspect(c,initial,signal)
        require(best.saved.project!=null&&best.data.getString("scriptDigest")==p.digest(script)&&
            best.data.getString("originalInitiative")==initiative)
        val lines=NexusVoicePhrases.scriptRows(script,literal=true)
        require(lines.size==best.phrases.size)
        val pin=NexusIntegratedExecutables.retainedBinding(c,"E06",best.saved.producer)
        val tried=mutableSetOf<Int>()
        // Reopen only actual retained successful replacements. Their source
        // hashes and protected phrase bytes are independently rechecked.
        for(i in 0 until history.length()){
            val row=history.getJSONObject(i);val target=row.getInt("target")
            require(row.getString("base")==best.saved.sha&&target in lines.indices)
            tried.add(target)
            if(row.getBoolean("improved")){
                val next=open(c,row.getJSONObject("result"),signal)
                NexusVoiceRetake.verifyScopedEdit(best,next,target,signal)
                require(improves(phrase(best,target,signal),phrase(next,target,signal)))
                best=next
            }
        }
        var silent=false;var clipped=false
        for(target in lines.indices){
            signal.throwIfCanceled()
            val before=phrase(best,target,signal)
            var retained=before
            if(target !in tried&&(before.nonzero==0L||before.clipped>0L)){
                val basis=JSONObject().put("initiative",initiative).put("base",best.saved.sha).put("phrase",target)
                    .put("defect",before.json())
                val literal=lines[target].getString("text")
                val attempt=JSONObject().put("base",best.saved.sha).put("target",target)
                    .put("originalLiteralSha256",p.digest(literal)).put("before",before.json()).put("improved",false)
                var replacement:NexusVoiceRetake.Take?=null
                try{
                    val donorResult=NexusVoicePhrases.produce(c,pin,literal,p.digest(basis),0,null,false,signal,
                        project=best.saved.project,literalText=true,originalInitiative=initiative,progress={})
                    val donor=NexusVoiceRetake.inspect(c,donorResult,signal)
                    require(donor.phrases.size==1&&donor.data.getString("scriptDigest")==p.digest(literal))
                    val after=phrase(donor,0,signal)
                    attempt.put("donor",address(donor.saved)).put("alternative",after.json())
                    if(improves(before,after)&&NexusVoiceRetake.matching(best,donor)){
                        val edited=NexusVoiceRetake.render(c,best,donor,target,0,signal){}
                        val exact=NexusVoiceRetake.inspect(c,edited,signal)
                        NexusVoiceRetake.verifyScopedEdit(best,exact,target,signal)
                        val delivered=phrase(exact,target,signal)
                        require(delivered==after&&improves(before,delivered)){"The actual selected replacement did not preserve the measured gain"}
                        attempt.put("improved",true).put("result",address(edited)).put("delivered",delivered.json())
                        replacement=exact;retained=delivered
                    }
                }catch(e:android.os.OperationCanceledException){throw e}
                catch(e:Exception){
                    if(signal.isCanceled||NexusResidentBudget.retryablePressure(e))throw e
                    attempt.put("failureType",e.javaClass.simpleName)
                }
                history.put(attempt);checkpoint()
                replacement?.let{best=it}
            }
            silent=silent||retained.nonzero==0L;clipped=clipped||retained.clipped>0L
        }
        return Result(best.saved,silent,clipped)
    }
}
