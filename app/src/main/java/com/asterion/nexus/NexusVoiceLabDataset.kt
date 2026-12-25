package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.io.RandomAccessFile
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest
import kotlin.math.*

/** Known non-musical acoustic exercises and independently inspected, actual
 * E06 output bytes. A test of waveform continuation is not evidence that
 * a voice sounds human, identifies an artist or pronounces a phone. */
internal object NexusVoiceLabDataset {
    private val p=NexusCorpusProtocol
    const val RATE=48000
    internal val constructionFamilies=listOf("open-resonance","nasal-resonance","breath-pulse","low-resonance")
    internal val sealedFamilies=listOf("narrow-resonance","rough-phonation","aperiodic-breath")
    internal fun waveform(family:String,round:String):ByteArray{
        require(family in constructionFamilies+sealedFamilies)
        val seed=p.digest("$family/$round").take(12).toLong(16)
        val random=java.util.Random(seed);val frames=RATE
        val formants=when(family){
            "open-resonance"->doubleArrayOf(800.0,1200.0,2600.0)
            "nasal-resonance"->doubleArrayOf(280.0,1400.0,2400.0)
            "breath-pulse"->doubleArrayOf(510.0,1700.0,2800.0)
            "low-resonance"->doubleArrayOf(360.0,910.0,2100.0)
            "narrow-resonance"->doubleArrayOf(300.0,2260.0,3050.0)
            "rough-phonation"->doubleArrayOf(620.0,1580.0,2480.0)
            else->doubleArrayOf(430.0,1350.0,3300.0)
        }
        val hz=95.0+(seed%110);var phase=0.0;var low=0.0
        val b=ByteBuffer.allocate(44+frames*2).order(ByteOrder.LITTLE_ENDIAN)
        b.put("RIFF".toByteArray()).putInt(36+frames*2).put("WAVEfmt ".toByteArray()).putInt(16)
            .putShort(1).putShort(1).putInt(RATE).putInt(RATE*2).putShort(2).putShort(16)
            .put("data".toByteArray()).putInt(frames*2)
        for(i in 0 until frames){
            val t=i.toDouble()/RATE;val envelope=sin(PI*t).pow(.55)*(0.65+0.35*sin(2*PI*3.1*t).pow(2))
            phase+=2*PI*hz*(1+.035*sin(2*PI*1.7*t))/RATE
            val noise=(random.nextDouble()*2-1);low=.92*low+.08*noise
            var voice=0.0
            for(h in 1..36){val f=h*hz
                val gain=formants.sumOf{peak->exp(-((f-peak)/190).pow(2)/2.0)}/sqrt(h.toDouble())
                voice+=sin(phase*h)*gain*.10
            }
            val ratio=when(family){"aperiodic-breath"->0.0;"breath-pulse"->.35;"rough-phonation"->.72;else->.92}
            val value=(envelope*(ratio*voice+(1-ratio)*(noise-low)*.25)).coerceIn(-.9,.9)
            b.putShort((value*32767).roundToInt().toShort())
        }
        return b.array()
    }
    private fun sha(raw:ByteArray)=p.hex(MessageDigest.getInstance("SHA-256").digest(raw))
    internal fun measure(file:File,s:CancellationSignal):JSONObject=RandomAccessFile(file,"r").use{r->
        val f=NexusPcmEdit.inspect(r)
        require(f.rate in 8000..192000&&f.channels in 1..64&&NexusVoiceAcousticInput.projectedFrames(f.frames,f.rate)>=10000)
        val width=f.bits/8;val block=ByteArray(f.align*4096)
        var energy=0.0;var peak=0.0;var clipped=0L;var frames=0L
        r.seek(f.offset)
        while(frames<f.frames){
            s.throwIfCanceled();val n=minOf(4096L,f.frames-frames).toInt();r.readFully(block,0,n*f.align)
            for(j in 0 until n*f.channels){val at=j*width;var x=0L
                for(k in 0 until width)x=x or ((block[at+k].toLong() and 255L) shl (k*8))
                val sign=1L shl (f.bits-1);val sample=(x xor sign)-sign
                val v=sample.toDouble()/sign;energy+=v*v;peak=max(peak,abs(v))
                if(sample==(-sign)||sample==sign-1)clipped++
            };frames+=n
        }
        val rms=sqrt(energy/(frames*f.channels))
        JSONObject().put("schema","nexus.voice-lab-readback/1").put("frames",frames).put("rate",f.rate).put("channels",f.channels)
            .put("rms",rms).put("peak",peak).put("clippedSamples",clipped)
            .put("testPassed",rms>1e-5&&clipped==0L).put("claimsVocalIdentity",false)
    }
    internal fun population(c:Context,dir:File,lab:String,excluded:Set<String>,s:CancellationSignal):JSONObject{
        val construction=mutableListOf<JSONObject>();val sealed=mutableListOf<JSONObject>()
        fun fileRow(file:File,digest:String,work:String,origin:String,score:Double,receipt:JSONObject?=null):JSONObject?{
            s.throwIfCanceled();if(digest in excluded)return null
            val proof=measure(file,s)
            if(!proof.getBoolean("testPassed"))return null
            return JSONObject().put("sha256",digest).put("bytes",file.length()).put("work",work).put("origin",origin)
                .put("file",file.name).put("test",proof).put("preference",score).apply{if(receipt!=null)put("receipt",receipt)}
        }
        for(family in constructionFamilies+sealedFamilies){
            val raw=waveform(family,lab);val digest=sha(raw);val file=File(dir,"$digest.wav")
            require(file.canonicalFile==file)
            if(!file.isFile)file.outputStream().use{out->out.write(raw);out.fd.sync()}
            require(NexusOriginalStore.matches(file,raw.size.toLong(),digest,s::throwIfCanceled))
            val row=checkNotNull(fileRow(file,digest,"acoustic-exercise:"+family,"authored-independent-exercise",50.0))
            require(row.getJSONObject("test").getLong("frames")==RATE.toLong())
            if(family in sealedFamilies)sealed.add(row)else construction.add(row)
        }
        val own=mutableListOf<JSONObject>()
        NexusIntegratedResults.visitReceipts(c){parent->
            s.throwIfCanceled();try{
                val raw=File(parent,"receipt.json").readBytes()
                val receipt=JSONObject(raw.toString(Charsets.UTF_8))
                if(receipt.optString("profile")!="E06")return@visitReceipts
                val digest=sha(raw);val verified=NexusIntegratedResults.evolutionReceipt(c,parent.name,digest,s)
                for(saved in NexusIntegratedResults.receiptRows(parent).filter{it.mime=="audio/wav"}){
                    val f=File(parent,saved.file)
                    val refs=NexusKnowledgeObservationQueue.references(verified).map{it.namespace}.distinct().sorted()
                    val group="voice-own-output:"+p.digest(JSONArray(refs).toString())
                    val feedback=NexusKnowledgeRatings.feedback(c,verified,saved)
                    fileRow(f,saved.sha,group,"verified-own-output",NexusKnowledgeRatings.preference(feedback),
                        JSONObject().put("id",saved.id).put("sha256",digest).put("file",saved.file))?.let(own::add)
                }
            }catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(_:Exception){s.throwIfCanceled()}
        }
        // The existing native component has 16 construction windows per
        // journal. Reserve independent exercises; prioritise rated new
        // outputs within this batch, retaining unselected originals for
        // later rounds. No rating is an acceptance threshold.
        construction.addAll(own.distinctBy{it.getString("sha256")}.sortedWith(compareByDescending<JSONObject>{it.getDouble("preference")}
            .thenBy{it.getString("sha256")}).take(NexusCreatorCurriculum.STEPS-construction.size))
        return JSONObject().put("schema","nexus.voice-lab-population/1").put("construction",JSONArray(construction))
            .put("sealed",JSONArray(sealed))
    }
    fun open(c:Context,dir:File,row:JSONObject,s:CancellationSignal):File{
        val sha=row.getString("sha256");val bytes=row.getLong("bytes")
        val source=row.optJSONObject("receipt")
        val file=if(source==null)File(dir,"$sha.wav")else{
            val checked=NexusIntegratedResults.evolutionReceipt(c,source.getString("id"),source.getString("sha256"),s)
            require(checked.getString("profile")=="E06")
            val uri=android.net.Uri.Builder().scheme("content").authority(c.packageName+".generated-content")
                .appendPath("E06").appendPath(source.getString("id")).appendPath(source.getString("file")).build()
            NexusIntegratedResults.resolve(c,uri).also{require(it.first.sha==sha&&it.first.bytes==bytes)}.second
        }
        require(file.canonicalFile==file&&NexusOriginalStore.matches(file,bytes,sha,s::throwIfCanceled))
        require(p.same(measure(file,s),row.getJSONObject("test")))
        return file
    }
}
