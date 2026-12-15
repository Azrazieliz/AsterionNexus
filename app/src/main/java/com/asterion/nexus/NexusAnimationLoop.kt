package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.os.SystemClock
import android.system.Os
import android.util.AtomicFile
import org.asterion.runtime.NativePackage
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.math.sqrt

/** 0 keeps every source sample; 1 removes a *verified* duplicate last
 * sample. A longer overlap retains [L,n-L) then dissolves tail i into
 * head i. Thus the delivered wrap is a real L-1 -> L source transition. */
internal data class E04Repeat(val frames:Int,val overlap:Int){
    init{
        require(frames>=3&&
            (overlap==0||overlap==1||overlap in 3..(frames-1)/2)){"Use at least three overlap frames and leave a middle frame."}
    }
    val count get()=frames-overlap
    val start get()=if(overlap<=1)0 else overlap
    val blend get()=overlap>=3
    val method get()=when(overlap){
        0->"unchanged"
        1->"identical-endpoint"
        else->"e04-c2-premultiplied-linear-srgb/1"
    }
}

/** Diagnostic only. Compare the delivered wrap step and its two changes
 * of velocity against the original, and expose the strongest step within
 * the cut. All channels are normalized premultiplied display code values;
 * invisible RGB never improves or damages the reported result. */
internal class E04Boundary(private val check:()->Unit={}){
    private var first:ByteArray?=null
    private var second:ByteArray?=null
    private var previous:ByteArray?=null
    private var last:ByteArray?=null
    private var peak=0.0
    private var peakIndex=0
    private var seen=0
    private fun energy(a:ByteArray,b:ByteArray,c:ByteArray?=null):Double{
        require(a.size==b.size&&a.isNotEmpty()&&a.size%4==0&&(c==null||c.size==a.size))
        var sum=0.0
        var j=0
        while(j<a.size){
            if(j%65536==0)check()
            val alpha=a[j+3].toInt() and 255
            val beta=(b[j+3].toInt() and 255)*(if(c==null)1 else 2)
            val gamma=if(c==null)0 else c[j+3].toInt() and 255
            val opacity=(alpha-beta+gamma)*255.0
            sum+=opacity*opacity
            for(i in j..j+2){
                val extra=if(c==null)0 else gamma*(c[i].toInt() and 255)
                val delta=(alpha*(a[i].toInt() and 255)-beta*(b[i].toInt() and 255)+extra).toDouble()
                sum+=delta*delta
            }
            j+=4
        }
        return sum/a.size/(65025.0*65025.0)
    }
    fun observe(sample:ByteArray){
        val prior=last
        if(prior==null)first=sample else{
            if(seen==1)second=sample
            val step=energy(prior,sample)
            if(step>peak||seen==1){peak=step;peakIndex=seen}
        }
        previous=prior;last=sample;seen++
    }
    fun identical()=seen>1&&checkNotNull(first).contentEquals(checkNotNull(last))
    fun finish(expected:Int):JSONObject{
        require(seen==expected&&seen>=2)
        val a=checkNotNull(first)
        val z=checkNotNull(last)
        return JSONObject().put("frames",seen).put("exactEndpoints",identical())
            .put("wrapRms",sqrt(energy(z,a))).put("largestInteriorStep",sqrt(peak)).put("stepInto",peakIndex)
            .put("wrapBendRms",sqrt((energy(checkNotNull(previous),z,a)+energy(z,a,checkNotNull(second)))/2))
    }
}

internal object NexusAnimationLoop{
    const val MIME="image/apng"
    private const val SCHEMA="nexus.e04-owner-repeat/1"
    private val p=NexusCorpusProtocol
    private val files=NexusIntegratedResults
    private val store=NexusAnimationTakes
    private val wire=NexusAnimationSequence
    private val signatures=NexusPhoneReview

    data class Edit(val plan:String,val shot:String,val overlap:Int)
    class Artifact(val edit:Edit,val file:File,val codec:NexusAnimationFrames,val digest:ByteArray,
                   val sha:String,val bytes:Long,val receipt:JSONObject)
    private class Cut(val source:NexusAnimationResult,val first:Int,val timing:E04Repeat,val binding:JSONObject,
                      val directory:File,val codec:NexusAnimationFrames,val maximum:Long,val page:Int){
        val key=directory.name
        val file=File(directory,"repeat.apng")
        val pending=AtomicFile(File(directory,"cursor"))
        val complete=AtomicFile(File(directory,"receipt"))
    }
    private fun bind(c:Context,pin:NexusPrivateReviewSource.Binding,edit:Edit,signal:CancellationSignal):Cut{
        NexusPhoneBudget.ready(c,signal)
        require(pin.profile=="E04"&&pin.kind=="integrated"&&p.sha.matches(edit.plan)&&p.uuid.matches(edit.shot))
        val data=files.sequence(c,pin,edit.plan)
        require(data.take.brief==null&&!data.record.has("measuredProduction")){"Choose an unrestricted local take."}
        val index=data.take.shots.indexOfFirst{it.id==edit.shot}
        require(index>=0)
        val total=data.take.shots[index].frames
        val timing=E04Repeat(total,edit.overlap)
        val start=data.take.shots.take(index).fold(0){n,row->Math.addExact(n,row.frames)}
        val observed=data.record.getJSONArray("shotEvidence").getJSONObject(index)
        require(observed.get("id")==edit.shot&&observed.get("frames")==total)
        files.verify(data.file,data.saved,signal)
        val input=data.codec
        val codec=NexusAnimationFrames(input.w,input.h,timing.count,input.fps,true)
        val binding=JSONObject().put("schema",SCHEMA).put("plan",edit.plan).put("shot",edit.shot)
            .put("project",data.take.project).put("producer",pin.sha).put("revision",pin.revision).put("namespace",pin.namespace)
            .put("picture",data.saved.sha).put("decoded",p.hex(data.digest)).put("observation",p.digest(observed))
            .put("offset",start).put("duration",timing.frames).put("frames",codec.count).put("fps",codec.fps)
            .put("overlap",edit.overlap).put("method",timing.method).put("first",timing.start).put("audio",false)
        val directory=store.directory(store.directory(store.base(c,pin),"repeats"),p.digest(binding))
        val resources=NexusIntegratedExecutables.retained(c,pin).admission.resources
        fun grant(key:String)=NexusNativeTaskOptions.positiveInteger(resources,key)
        val free=Runtime.getRuntime().let{it.maxMemory()-(it.totalMemory()-it.freeMemory())}
        require(input.stride*32L<free){"Close other work to inspect this picture size safely."}
        val limit=minOf(grant("output_bytes"),NexusCreatorSpans.STORAGE_LIMIT,codec.limit)
        val page=minOf(input.stride.toLong()/4,free/768,grant("memory_bytes")/512,
            grant("output_bytes")/32,grant("work")/2048).toInt()
        require(page>0||!timing.blend)
        return Cut(data,start,timing,binding,directory,codec,limit,page)
    }
    private fun blend(pin:NexusPrivateReviewSource.Binding,cut:Cut,native:NativePackage,tail:ByteArray,
                      head:ByteArray,step:Int,check:()->Unit):ByteArray{
        if(step==0)return tail
        if(step==cut.timing.overlap-1)return head
        val mixed=ByteArray(tail.size)
        val pixels=tail.size/4
        var first=0
        while(first<pixels){
            check()
            val n=minOf(cut.page,pixels-first)
            val a=tail.copyOfRange(first*4,(first+n)*4)
            val z=head.copyOfRange(first*4,(first+n)*4)
            val q=JSONObject().put("method","nativeAnimationSequence").put("expected",pin.revision)
                .put("mode","repeat-blend").put("binding",cut.key).put("duration",cut.timing.frames)
                .put("overlap",cut.timing.overlap).put("step",step).put("width",cut.codec.w).put("height",cut.codec.h)
                .put("first",first).put("pixels",n).put("tail",wire.hex(a)).put("head",wire.hex(z))
            val r=JSONObject(native.request(q.toString()))
            require(r.get("schema")=="asterion.e04-repeat-blend/1"&&r.get("revision")==pin.revision&&
                r.get("namespace")==pin.namespace&&r.get("qualityAccepted")==false)
            for(name in listOf("binding","duration","overlap","step","width","height","first","pixels"))
                require(r.get(name)==q.get(name))
            require(r.get("head")==wire.sha(z)&&r.get("tail")==wire.sha(a))
            val data=wire.unpack(r.getString("rgba"),4*n)
            require(r.get("sha256")==wire.sha(data))
            data.copyInto(mixed,first*4)
            first+=n
        }
        return mixed
    }

    private fun hash(file:File,signal:CancellationSignal):String{
        val sha=MessageDigest.getInstance("SHA-256")
        val block=ByteArray(65536)
        file.inputStream().use{source->
            while(true){
                signal.throwIfCanceled()
                val n=source.read(block)
                if(n<0)break
                require(n>0)
                sha.update(block,0,n)
            }
        }
        return p.hex(sha.digest())
    }
    private fun verified(cut:Cut,edit:Edit,receipt:JSONObject,signal:CancellationSignal):Artifact{
        val file=cut.file
        val n=receipt.getLong("bytes")
        val sha=receipt.getString("sha256")
        require(p.same(cut.binding,receipt.getJSONObject("binding"))&&n in 1..cut.maximum&&
            file.isFile&&file.canonicalFile==file&&file.length()==n&&receipt.get("mime")==MIME&&
            receipt.get("qualityAccepted")==false&&hash(file,signal)==sha)
        val digest=wire.unpack(receipt.getString("orderedRgbaSha256"),32)
        cut.codec.readback(file,digest){signal.throwIfCanceled()}
        return Artifact(edit,file,cut.codec,digest,sha,n,receipt)
    }
    fun open(c:Context,pin:NexusPrivateReviewSource.Binding,edit:Edit,signal:CancellationSignal):Artifact{
        val cut=bind(c,pin,edit,signal)
        return verified(cut,edit,checkNotNull(signatures.load(cut.complete)),signal)
    }

    fun prepare(c:Context,pin:NexusPrivateReviewSource.Binding,edit:Edit,signal:CancellationSignal,
                report:(String)->Unit):Artifact=NexusPhoneBudget.exclusive(c,signal){
        report("Checking the completed take…")
        val cut=bind(c,pin,edit,signal)
        signatures.load(cut.complete)?.let{return@exclusive verified(cut,edit,it,signal)}
        require(NexusMeasuredProduction.current(c,pin,null)==null)
        val prior=signatures.load(cut.pending)
        require(prior==null||prior.get("binding")==cut.key)
        val through=prior?.getInt("frames")?:0
        val extent=prior?.getLong("bytes")?:0L
        require(through in 0..cut.codec.count&&extent in 0..cut.maximum)
        require(cut.file.canonicalFile==cut.file&&(!cut.file.exists()||
            cut.file.isFile&&Os.stat(cut.file.path).st_nlink.toLong()==1L)){"The private repeat stage is in use."}
        require(cut.file.length()>=extent)
        if(cut.file.length()!=extent)RandomAccessFile(cut.file,"rw").use{it.setLength(extent)}
        var nextCheck=0L
        fun check(){
            signal.throwIfCanceled()
            val now=SystemClock.elapsedRealtime()
            if(now>=nextCheck){NexusPhoneBudget.ready(c,signal);nextCheck=now+500}
        }
        val source=E04Boundary(::check)
        val output=E04Boundary(::check)
        val chain=MessageDigest.getInstance("SHA-256")
        var witness=p.utf8(cut.key)
        var available=0L
        var charged=extent
        fun admit(bytes:Long){
            check()
            require(bytes in charged..cut.maximum){"The E04 repeat would exceed this edition’s output allowance."}
            val delta=bytes-charged
            if(available<delta)available=minOf(
                (NexusPhoneBudget.spendable(cut.directory)-65536L).coerceAtLeast(0L),maxOf(delta,1L shl 20))
            require(available>=delta){"Storage reserve reached. Resume the repeat after freeing space."}
            charged=bytes;available-=delta
        }
        var saved=extent
        var nextSave=0L
        val resume=NexusAnimationFrames.Resume(through,extent,{rgba->
            check()
            output.observe(rgba)
            chain.update(witness)
            witness=chain.digest(rgba)
        },{
            require(checkNotNull(prior).get("chain")==p.hex(witness)){"The retained overlap prefix changed."}
        },{frames,bytes,sync->
            val now=SystemClock.elapsedRealtime()
            if(frames==cut.codec.count||bytes-saved>=(4L shl 20)||now>=nextSave){
                sync()
                signatures.save(cut.pending,JSONObject().put("binding",cut.key).put("frames",frames)
                    .put("bytes",bytes).put("chain",p.hex(witness)))
                saved=bytes;nextSave=now+1500L
                report("Preparing repeat · "+frames+" / "+cut.codec.count+" frames")
            }
        })
        val data=cut.source
        val timing=cut.timing
        fun render(native:NativePackage?):ByteArray=cut.codec.resume(cut.file,::admit,resume){writer->
            val original=MessageDigest.getInstance("SHA-256")
            val second=MessageDigest.getInstance("SHA-256")
            val prefix=if(timing.blend)data.codec.open(data.file,data.digest)else null
            prefix.use{head->
                if(head!=null)repeat(cut.first){check();head.next()}
                data.codec.open(data.file,data.digest).use{stream->
                    repeat(data.codec.count){frame->
                        check()
                        val raw=stream.next()
                        val i=frame-cut.first
                        if(i !in 0 until timing.frames)return@repeat
                        source.observe(raw)
                        if(timing.blend&&i<timing.overlap)original.update(raw)
                        val target=i-timing.start
                        if(target !in 0 until timing.count)return@repeat
                        val step=i-(timing.frames-timing.overlap)
                        val early=if(head!=null&&step>=0)head.next().also{second.update(it)}else null
                        if(target>=through){
                            val rgba=if(early==null)raw else blend(pin,cut,checkNotNull(native),raw,early,step,::check)
                            writer.frame(rgba)
                        }
                    }
                    stream.finish()
                }
                if(head!=null)require(MessageDigest.isEqual(original.digest(),second.digest())){"The opening pictures changed."}
            }
        }
        if(through>0)report("Checking "+through+" retained repeat frames…")
        val digest=if(timing.blend&&through<timing.count)NexusVisualKnowledge.read(c,pin,signal){render(it)}else render(null)
        if(timing.overlap==1&&!source.identical()){
            cut.pending.delete()
            require(cut.file.delete())
            error("The endpoints differ. Keep them both or choose a transition.")
        }
        files.verify(data.file,data.saved,signal)
        report("Checking repeat timing, pixels and wrap motion…")
        val record=JSONObject().put("binding",cut.binding).put("bytes",cut.file.length())
            .put("sha256",hash(cut.file,signal)).put("mime",MIME).put("orderedRgbaSha256",p.hex(digest))
            .put("before",source.finish(timing.frames)).put("after",output.finish(timing.count))
            .put("qualityAccepted",false)
        val result=verified(cut,edit,record,signal)
        check()
        signatures.save(cut.complete,record)
        require(p.same(checkNotNull(signatures.load(cut.complete)),record))
        result
    }
}
