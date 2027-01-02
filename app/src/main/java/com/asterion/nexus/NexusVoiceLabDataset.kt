package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.security.MessageDigest
import kotlin.math.*

/** Known non-musical acoustic exercises and independently inspected, actual
 * E06 output bytes. A test of waveform continuation is not evidence that
 * a voice sounds human, identifies an artist or pronounces a phone. */
internal object NexusVoiceLabDataset {
    /** Welford variance per channel, preserving the actual PCM clock. DC,
     * channel offsets and silence are not acoustic learning examples.
     * Keep an exact adjacent-change count without assuming voice identity. */
    internal class AcousticAccumulator(private val channels:Int){
        private val means=DoubleArray(channels)
        private val sumSquares=DoubleArray(channels)
        private val previous=LongArray(channels)
        private val counts=LongArray(channels)
        var changes=0L
            private set
        fun sample(channel:Int,pcm:Long,value:Double){
            val n=++counts[channel]
            if(n>1&&pcm!=previous[channel])changes++
            previous[channel]=pcm
            val delta=value-means[channel]
            means[channel]+=delta/n
            sumSquares[channel]+=delta*(value-means[channel])
        }
        fun acRms()=sqrt(sumSquares.sum().coerceAtLeast(0.0)/counts.sum().coerceAtLeast(1L))
        fun maximumDc()=means.maxOf{abs(it)}
    }
    private val p=NexusCorpusProtocol
    const val RATE=NexusVoiceLabSignals.RATE
    internal val constructionFamilies=NexusVoiceLabSignals.constructionFamilies
    internal val sealedFamilies=NexusVoiceLabSignals.sealedFamilies
    internal fun waveform(family:String,round:String)=NexusVoiceLabSignals.waveform(family,round)
    private fun sha(raw:ByteArray)=p.hex(MessageDigest.getInstance("SHA-256").digest(raw))
    internal fun measure(file:File,s:CancellationSignal):JSONObject=RandomAccessFile(file,"r").use{r->
        val f=NexusPcmEdit.inspect(r)
        require(f.rate in 8000..192000&&f.channels in 1..64&&NexusVoiceAcousticInput.projectedFrames(f.frames,f.rate)>=10000)
        val width=f.bits/8;val block=ByteArray(f.align*4096)
        var energy=0.0;var peak=0.0;var clipped=0L;var frames=0L
        val acoustic=AcousticAccumulator(f.channels)
        r.seek(f.offset)
        while(frames<f.frames){
            s.throwIfCanceled();val n=minOf(4096L,f.frames-frames).toInt();r.readFully(block,0,n*f.align)
            for(j in 0 until n*f.channels){val at=j*width;var x=0L
                for(k in 0 until width)x=x or ((block[at+k].toLong() and 255L) shl (k*8))
                val sign=1L shl (f.bits-1);val sample=(x xor sign)-sign
                val v=sample.toDouble()/sign;energy+=v*v;peak=max(peak,abs(v))
                acoustic.sample(j%f.channels,sample,v)
                if(sample==(-sign)||sample==sign-1)clipped++
            };frames+=n
        }
        val rms=sqrt(energy/(frames*f.channels))
        JSONObject().put("schema","nexus.voice-lab-readback/2").put("frames",frames).put("rate",f.rate).put("channels",f.channels)
            .put("rms",rms).put("peak",peak).put("clippedSamples",clipped)
            .put("acRms",acoustic.acRms()).put("maximumChannelDc",acoustic.maximumDc()).put("changedSamples",acoustic.changes)
            // Numerical health only, not a content/voice classification or
            // an assertion of human perceptual quality. The existing level
            // criterion now measures real alternating signal, not DC power.
            .put("testPassed",acoustic.acRms()>1e-5&&acoustic.changes>0L&&clipped==0L).put("claimsVocalIdentity",false)
    }
    internal fun population(c:Context,dir:File,lab:String,excluded:(String)->Boolean,s:CancellationSignal):JSONObject{
        val construction=mutableListOf<JSONObject>();val sealed=mutableListOf<JSONObject>()
        fun fileRow(file:File,digest:String,work:String,origin:String,score:Double,receipt:JSONObject?=null,features:JSONObject?=null):JSONObject?{
            s.throwIfCanceled();if(excluded(digest))return null
            val proof=features?.getJSONObject("test")?:measure(file,s)
            if(!proof.getBoolean("testPassed"))return null
            return JSONObject().put("sha256",digest).put("bytes",file.length()).put("work",work).put("origin",origin)
                .put("file",file.name).put("test",proof).put("testBinding",NexusVoiceLabFeatures.binding(digest,file.length(),proof)).put("preference",score).apply{if(receipt!=null)put("receipt",receipt)}
        }
        fun exercise(family:String,holdout:Boolean){

            val raw=waveform(family,lab);val digest=sha(raw);val file=File(dir,"$digest.wav")
            require(file.canonicalFile==file)
            if(!file.isFile)file.outputStream().use{out->out.write(raw);out.fd.sync()}
            require(NexusOriginalStore.matches(file,raw.size.toLong(),digest){s.throwIfCanceled()})
            val row=checkNotNull(fileRow(file,digest,"acoustic-exercise:"+family,"authored-independent-exercise",50.0))
            require(row.getJSONObject("test").getLong("frames")==RATE.toLong())
            if(holdout)sealed.add(row)else construction.add(row)
        }
        val publicSpeech=NexusNeutralVoiceDataset.prepare(c,dir,excluded,s)
        construction.addAll(publicSpeech.filter{it.getString("publicRole")=="construction"})
        sealed.addAll(publicSpeech.filter{it.getString("publicRole")=="sealed"})
        constructionFamilies.forEach{exercise(it,false)};sealedFamilies.forEach{exercise(it,true)}
        val slots=NexusCreatorCurriculum.STEPS-construction.size
        val order=compareByDescending<JSONObject>{it.getDouble("preference")}.thenBy{it.getString("sha256")}
        val bank=NexusVoiceLabBatch(slots,{row:JSONObject->row.getString("sha256")},order)
        val witnessOrder=compareByDescending<JSONObject>{it.getJSONObject("delivery").getJSONObject("deficiencies").length()}.thenBy{it.getString("sha256")}
        val witnesses=NexusVoiceLabBatch(slots,{row:JSONObject->row.getString("sha256")},witnessOrder)
        NexusIntegratedResults.visitReceipts(c){parent->
            s.throwIfCanceled();try{
                val raw=File(parent,"receipt.json").readBytes()
                val receipt=JSONObject(raw.toString(Charsets.UTF_8))
                if(receipt.optString("profile")!="E06")return@visitReceipts
                val candidates=NexusIntegratedResults.receiptRows(parent).filter{it.mime=="audio/wav"&&!excluded(it.sha)}
                if(candidates.isEmpty())return@visitReceipts
                val digest=sha(raw)
                for(saved in candidates){
                    val f=File(parent,saved.file)
                    val features=NexusVoiceLabFeatures.observe(c,saved,digest,f,s)
                    val delivery=features.getJSONObject("delivery")
                    if(delivery.getJSONObject("deficiencies").length()>0)witnesses.consider(JSONObject().put("sha256",saved.sha)
                        .put("receiptSha256",digest).put("producer",saved.producer).put("delivery",delivery))
                    // An actual documented delivery error can suggest an
                    // independent corrective exercise, never become a good
                    // target solely because the waveform is non-silent.
                    if(NexusVoiceLabFeedback.knownFailure(delivery))continue
                    val refs=NexusKnowledgeObservationQueue.references(receipt).map{it.namespace}.distinct().sorted()
                    val group="voice-own-output:"+p.digest(JSONArray(refs).toString())
                    val feedback=NexusKnowledgeRatings.feedback(c,receipt,saved)
                    fileRow(f,saved.sha,group,"verified-own-output",NexusKnowledgeRatings.preference(feedback),
                        JSONObject().put("id",saved.id).put("sha256",digest).put("file",saved.file),features)?.let(bank::consider)
                }
            }catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(_:Exception){s.throwIfCanceled()}
        }
        // A signed numerical checkpoint trains one bounded bank. Any
        // remaining verified outputs automatically receive further banks;
        // the user does not have to press Train again.
        val failures=witnesses.selected();val evidence=failures.map{it.getJSONObject("delivery")}
        val focus=NexusVoiceLabFeedback.acousticFocus(evidence)
        if(focus!=null){exercise(focus,false);exercise("$focus-holdout",true)}
        val availableOwn=bank.selected();val own=availableOwn.take(NexusCreatorCurriculum.STEPS-construction.size)
        construction.addAll(own)
        return JSONObject().put("schema","nexus.voice-lab-population/1").put("construction",JSONArray(construction))
            .put("sealed",JSONArray(sealed)).put("ownOutputCount",own.size).put("publicSpeechFit",publicSpeech.count{it.getString("publicRole")=="construction"}).put("publicSpeechHeld",publicSpeech.count{it.getString("publicRole")=="sealed"})
            .put("correctiveWitnesses",JSONArray(failures)).put("correctiveRoles",NexusVoiceLabFeedback.roles(evidence))
            .put("correctiveFocus",focus?:JSONObject.NULL).put("remainingOwnOutputs",bank.remaining||availableOwn.size>own.size||witnesses.remaining)
    }
    fun open(c:Context,dir:File,row:JSONObject,s:CancellationSignal):File{
        if(row.has(NexusNeutralVoiceDataset.FIELD))return NexusNeutralVoiceDataset.open(c,dir,row,s)
        val sha=row.getString("sha256");val bytes=row.getLong("bytes")
        val source=row.optJSONObject("receipt")
        val file=if(source==null)File(dir,"$sha.wav")else{
            val checked=NexusIntegratedResults.evolutionReceipt(c,source.getString("id"),source.getString("sha256"),s)
            require(checked.getString("profile")=="E06")
            val uri=android.net.Uri.Builder().scheme("content").authority(c.packageName+".generated-content")
                .appendPath("E06").appendPath(source.getString("id")).appendPath(source.getString("file")).build()
            NexusIntegratedResults.resolve(c,uri).also{require(it.first.sha==sha&&it.first.bytes==bytes)}.second
        }
        require(file.canonicalFile==file&&NexusOriginalStore.matches(file,bytes,sha){s.throwIfCanceled()})
        val saved=row.getJSONObject("test")
        if(row.has("testBinding")){
            // The exact original SHA above proves the deterministic
            // independently measured feature row still describes these
            // bytes; signed new populations need no second full scan.
            require(row.getString("testBinding")==NexusVoiceLabFeatures.binding(sha,bytes,saved)&&saved.getBoolean("testPassed"))
            return file
        }
        val actual=measure(file,s)
        // Older signed populations remain replayable with their original
        // numerical proof. New banks always receive the stronger measurement.
        // Do not silently rewrite an enrolled or accepted population binding.
        if(saved.optString("schema")=="nexus.voice-lab-readback/1"){
            actual.put("schema","nexus.voice-lab-readback/1")
            listOf("acRms","maximumChannelDc","changedSamples").forEach(actual::remove)
            actual.put("testPassed",actual.getDouble("rms")>1e-5&&actual.getLong("clippedSamples")==0L)
        }
        require(p.same(actual,saved))
        return file
    }
}
