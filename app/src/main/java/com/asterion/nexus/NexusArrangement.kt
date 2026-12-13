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

/** Every continuation sees the exact last 512 stereo frames already
 * committed. A checksum chain binds the stream to form, revision and seed. */
internal object NexusArrangement {
    private const val RATE=16000
    private val p=NexusCorpusProtocol
    private fun header(frames:Int)=ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply{
        put("RIFF".toByteArray());putInt(36+6*frames);put("WAVEfmt ".toByteArray());putInt(16)
        putShort(1);putShort(2);putInt(RATE);putInt(6*RATE);putShort(6);putShort(24)
        put("data".toByteArray());putInt(6*frames)
    }.array()
    private fun prefix(file:RandomAccessFile,frames:Int):JSONArray{
        val bytes=ByteArray(512*6)
        file.seek(44L+(frames-512)*6L);file.readFully(bytes)
        val out=JSONArray()
        for(ch in 0..1)for(i in 0 until 512){
            val offset=6*i+3*ch
            out.put((bytes[offset].toInt() and 255) or ((bytes[offset+1].toInt() and 255) shl 8) or (bytes[offset+2].toInt() shl 16))
        }
        return out
    }

    fun run(c:Context,pin:NexusPrivateReviewSource.Binding,brief:String,lines:List<String>,bpm:Int,beats:Int,bars:Int,
            seed:String,artist:JSONObject?,signal:CancellationSignal,progress:(String)->Unit){
        require(pin.profile=="E05"&&pin.kind=="integrated")
        require(brief.isNotBlank()&&p.utf8(brief).size<=94&&seed.isNotBlank())
        require(bpm in 30..300&&beats in 1..16&&bars in 1..128&&lines.size in 1..128)
        val sections=lines.map{line->
            line.split('|').map{it.trim()}.distinct().also{options->
                require(options.size in 1..4&&options.all{it.isNotBlank()&&p.utf8(it).size<=95}){"Use 1–4 alternatives up to 95 UTF-8 bytes per section"}
            }
        }
        val count=sections.size*bars
        fun end(i:Int)=(i.toLong()*bars*beats*60*RATE+bpm/2)/bpm
        val frames=end(sections.size)
        require(frames in 512..RATE*1800L){"Keep the arrangement within 30 minutes"}
        val knowledge=NexusVisualKnowledge.production(c,"E05",listOfNotNull(artist),signal)
        val record=JSONObject().put("schema","nexus.sound-arrangement/2").put("revision",pin.revision).put("executable",pin.sha)
            .put("brief",brief).put("bars",count).put("beats",beats).put("bpm",bpm).put("seed",p.digest(seed))
            .put("choices",JSONArray(lines)).put("rules",knowledge).put("frames",frames).put("sampleRate",RATE)
        NexusVisualKnowledge.read(c,pin,signal){native->
            fun invoke(q:JSONObject):JSONObject{
                signal.throwIfCanceled()
                val response=JSONObject(native.request(q.put("method","nativeSoundSequence").put("instruction",brief)
                    .put("expected",pin.revision).toString()))
                require(response.getString("revision")==pin.revision)
                return response
            }
            val planned=mutableListOf<String>()
            val comparisons=JSONArray()
            for((i,options) in sections.withIndex()){
                progress("Considering section ${i+1} of ${sections.size}")
                var retained=options.first()
                var formLoss=Double.POSITIVE_INFINITY
                var scoreLoss=Double.POSITIVE_INFINITY
                val evidence=JSONArray()
                if(options.size>1)for(option in options){
                    val context=planned.toMutableList()
                    while(p.utf8((context+option).joinToString("\n")).size>95)context.removeAt(0)
                    val form=(context+option).joinToString("\n")
                    val r=invoke(JSONObject().put("mode","arrange").put("form",form).put("score",option))
                    val a=r.getDouble("formNll");val b=r.getDouble("scoreNll")
                    require(a.isFinite()&&b.isFinite())
                    evidence.put(r.put("proposal",option))
                    // Respect supplied priority on conflict or equal evidence.
                    if(a<=formLoss&&b<=scoreLoss&&(a<formLoss||b<scoreLoss)){formLoss=a;scoreLoss=b;retained=option}
                }
                planned.add(retained);comparisons.put(evidence)
            }
            // Earlier occurrences always address a finished, journal-verified interval.
            val recurrence=planned.mapIndexed{i,phrase->planned.indexOf(phrase).takeIf{it<i}?:-1}
            record.put("sectionSource",JSONArray(recurrence))
            record.put("plan",JSONArray(planned)).put("alternatives",comparisons)
            val key=p.digest(record)
            val dir=File(c.noBackupFilesDir,"nexus-arrangement/$key")
            require(dir.isDirectory||dir.mkdirs()||dir.isDirectory)
            val wave=File(dir,"stream.wav")
            val journal=File(dir,"windows")
            RandomAccessFile(journal,"rw").use{log->
                (log.channel.tryLock()?:error("Arrangement in use")).use{
                    RandomAccessFile(wave,"rw").use{pcm->
                        require(dir.usableSpace+pcm.length()>12*frames+(64L shl 20)){"Insufficient working space"}
                        pcm.seek(0);pcm.write(header(frames.toInt()))
                        var position=0;var section=0;var ordinal=0
                        var chain=MessageDigest.getInstance("SHA-256").digest(p.utf8(key))
                        fun hash(bytes:ByteArray):ByteArray{
                            val d=MessageDigest.getInstance("SHA-256");d.update(chain);return d.digest(bytes)
                        }
                        while(position<frames){
                            signal.throwIfCanceled()
                            while(position>=end(section+1))section++
                            val offset=36L*ordinal
                            val start=44L+6L*position
                            val remaining=(end(section+1)-position).toInt()
                            if(log.length()>=offset+36){
                                log.seek(offset)
                                val n=log.readInt()
                                require(n in 1..min(remaining,2048))
                                val expected=ByteArray(32);log.readFully(expected)
                                val data=ByteArray(6*n)
                                pcm.seek(start);pcm.readFully(data)
                                chain=hash(data)
                                require(chain.contentEquals(expected)){"Arrangement journal differs from recorded samples"}
                                position+=n
                            }else{
                                val q=JSONObject().put("mode","continue").put("score",planned[section])
                                    .put("seed",p.digest("$key/$position")).put("knowledge",knowledge)
                                if(position>0)q.put("prefix",prefix(pcm,position))
                                val first=recurrence[section]
                                if(first>=0){
                                    val phase=position-end(section)
                                    val at=end(first)+phase.coerceAtMost(end(first+1)-end(first)-512)
                                    require(at>=0&&at+512<=position)
                                    q.put("motif",prefix(pcm,at.toInt()+512))
                                }
                                val r=invoke(q)
                                require(r.optBoolean("recalled",false)==(first>=0))
                                val codes=r.getJSONArray("pcm24")
                                val available=r.getInt("frames")
                                require(available in 1488..2048&&codes.length()==2*available&&r.getInt("sampleRate")==RATE)
                                val n=min(remaining,available)
                                val data=ByteArray(6*n)
                                for(i in 0 until n*2){
                                    val code=codes.getInt(i)
                                    require(code in -8388608..8388607)
                                    for(k in 0..2)data[3*i+k]=(code shr (8*k)).toByte()
                                }
                                pcm.seek(start);pcm.write(data)
                                chain=hash(data)
                                // Publish a run of records only after the PCM bytes are durable.
                                pcm.fd.sync()
                                log.seek(offset);log.writeInt(n);log.write(chain)
                                if(ordinal%16==0)log.fd.sync()
                                position+=n
                            }
                            if(ordinal++%8==0)progress("Section ${section+1} · ${position/RATE} of ${frames/RATE} seconds")
                        }
                        require(position.toLong()==frames)
                        pcm.setLength(44+6*frames);pcm.fd.sync();log.fd.sync()
                        signal.throwIfCanceled()
                        record.put("chain",p.hex(chain)).put("windows",ordinal)
                        NexusIntegratedResults.retainSound(c,pin,wave,record)
                        log.setLength(0);log.fd.sync();pcm.setLength(0)
                    }
                }
            }
        }
    }
}
