package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** The editable input is one named cue, not a cached series of poses.
 * E04 computes the response after interpolating the owner's normal keys.
 * reference is stereo RMS in thousandths of full scale at maximum response. */
internal data class E04Pulse(val cue:String,val channel:String,val amount:Int,val reference:Int=100){
    init{
        require(NexusCorpusProtocol.uuid.matches(cue)&&reference in 1..1000)
        require(when(channel){
            "hinge"->amount in -180..180&&amount!=0
            "opacity","shape"->amount in 1..100
            else->false
        })
    }
    fun json()=JSONObject().put("schema",SCHEMA).put("cue",cue).put("channel",channel)
        .put("amount",amount).put("reference",reference)
    fun overlap(item:E04Cue.Placement,first:Int,frames:Int,fps:Int,rate:Int):Boolean{
        val a=E04Cue.tick(first,fps,rate)
        val z=E04Cue.tick(Math.addExact(first,frames),fps,rate)
        return item.cue.id==cue&&maxOf(a,item.first)<minOf(z,item.until)
    }
    fun verified(sample:JSONObject,frames:Int,cues:List<E04Cue>):JSONObject{
        val row=sample.getJSONObject("pulse")
        val source=cues.single{it.id==cue}.sound.sha
        require(row.get("schema")==SCHEMA&&row.get("cue")==cue&&row.get("source")==source&&row.getInt("frames")==frames)
        val active=row.getInt("activeFrames")
        val peak=row.getDouble("peak")
        val digest=row.getString("powerSha256")
        require(active in 0..frames&&peak in 0.0..1.0&&(peak==0.0)==(active==0)&&NexusCorpusProtocol.sha.matches(digest))
        return proof(cue,source,frames,active,peak,digest)
    }
    companion object {
        const val SCHEMA="e04.cue-energy/1"
        fun read(row:JSONObject):E04Pulse{
            require(row.get("schema")==SCHEMA)
            return E04Pulse(row.getString("cue"),row.getString("channel"),row.get("amount") as Int,
                row.get("reference") as Int).also{require(NexusCorpusProtocol.same(row,it.json()))}
        }
        internal fun proof(cue:String,source:String,frames:Int,active:Int,peak:Double,digest:String)=
            JSONObject().put("schema",SCHEMA).put("cue",cue).put("source",source).put("frames",frames)
                .put("activeFrames",active).put("peak",peak).put("powerSha256",digest)

        /** Render just the selected stem using the exact same PCM quantizer,
         * fades and resampling as the MOV. Accumulate signed stereo sample
         * squares, not a microphone signal, a guessed beat or a transcript.
         * Floor(sample * F / R) is the inverse of the ceil-based frame cuts.
         * Int16 squared × 2 × 65535 still fits a signed Long exactly. */
        internal fun power(item:E04Cue.Placement,file:File,first:Int,count:Int,fps:Int,rate:Int,check:()->Unit):LongArray{
            require(first>=0&&count>0&&fps in 1..65535&&rate in 8000..65535)
            val a=maxOf(item.first,E04Cue.tick(first,fps,rate))
            val z=minOf(item.until,E04Cue.tick(Math.addExact(first,count),fps,rate))
            val result=LongArray(count)
            if(a>=z)return result
            var at=a
            NexusAnimationSound.range(listOf(item),mapOf(item.cue.sound to file),rate,a,z,check){bytes,length->
                val samples=ByteBuffer.wrap(bytes,0,length).order(ByteOrder.LITTLE_ENDIAN)
                while(samples.hasRemaining()){
                    val index=Math.toIntExact(at*fps/rate-first)
                    val l=samples.short.toLong();val r=samples.short.toLong()
                    result[index]+=l*l+r*r
                    at++
                }
            }
            require(at==z)
            return result
        }
    }
}

/** O(active cue sources + active layers × learned window), not O(movie).
 * A cut does not rewind its soundtrack. A shortened draft gets the same
 * power for every displayed frame as the corresponding final window. */
internal class E04PulseSession private constructor(
    private val first:Int,private val fps:Int,private val rate:Int,
    private val links:Map<Int,E04Pulse>,private val items:Map<String,E04Cue.Placement>,
    private val sources:Map<E04Sound,File>,private val check:()->Unit
){
    private class Witness{
        private val digest=MessageDigest.getInstance("SHA-256")
        var peak=0.0;var active=0;var frames=0
        var pending=""
        var activeWindow=0

        fun begin(power:LongArray,offset:Int){
            require(frames==offset&&pending.isEmpty())
            activeWindow=0
            val window=MessageDigest.getInstance("SHA-256")
            val encoded=ByteBuffer.allocate(8)
            for(sum in power){
                encoded.putLong(0,sum)
                window.update(encoded.array());digest.update(encoded.array())
                if(sum!=0L){active++;activeWindow++}
            }
            pending=NexusCorpusProtocol.hex(window.digest())
        }
        fun record(node:JSONObject,cue:E04Cue,offset:Int,count:Int){
            require(node.get("schema")==E04Pulse.SCHEMA&&node.get("cue")==cue.id&&node.get("source")==cue.sound.sha&&
                node.getInt("offset")==offset&&node.getInt("frames")==count&&pending.isNotEmpty()&&
                node.get("powerSha256")==pending){"The animation runtime did not use the exact timed cue window"}
            val maximum=node.getDouble("peak");val changed=node.getInt("activeFrames")
            require(maximum in 0.0..1.0&&changed in 0..count&&changed==activeWindow&&(maximum==0.0)==(changed==0))
            peak=maxOf(peak,maximum);pending="";frames=Math.addExact(frames,count)
        }
        fun end(cue:E04Cue,count:Int):JSONObject{
            require(count==frames&&pending.isEmpty()&&(active==0)==(peak==0.0))
            return E04Pulse.proof(cue.id,cue.sound.sha,count,active,peak,NexusCorpusProtocol.hex(digest.digest()))
        }
    }
    private val witnesses=links.mapValues{Witness()}
    fun attach(input:JSONArray,offset:Int,count:Int){
        val data=mutableMapOf<String,LongArray>()
        val available=Runtime.getRuntime().let{it.maxMemory()-it.totalMemory()+it.freeMemory()}
        require(Math.multiplyExact(count*256L,links.size.toLong())<=available/4){"Free memory for this performance window"}
        for((layer,pulse) in links){
            check()
            val item=items.getValue(pulse.cue)
            val power=data.getOrPut(pulse.cue){
                E04Pulse.power(item,sources.getValue(item.cue.sound),Math.addExact(first,offset),count,fps,rate,check)
            }
            witnesses.getValue(layer).begin(power,offset)
            input.getJSONObject(layer).put("pulse",pulse.json().put("source",item.cue.sound.sha)
                .put("first",first).put("fps",fps).put("rate",rate).put("offset",offset)
                .put("power",JSONArray().apply{for(value in power)put(value)}))
        }
    }
    fun observe(row:JSONObject,index:Int,offset:Int,count:Int){
        val pulse=links[index]
        if(pulse==null){require(!row.has("pulse"));return}
        witnesses.getValue(index).record(row.getJSONObject("pulse"),items.getValue(pulse.cue).cue,offset,count)
    }
    fun evidence(index:Int,frames:Int):JSONObject?=links[index]?.let{pulse->
        witnesses.getValue(index).end(items.getValue(pulse.cue).cue,frames)
    }

    class Sources(private val c:Context,private val take:E04Take,private val frames:Int,private val signal:CancellationSignal){
        private val verified=mutableMapOf<E04Sound,File>()
        private val placements by lazy{val rate=take.mixRate;take.cues.associate{it.id to it.place(frames,take.fps,rate)}}
        fun stem(shot:E04Shot,first:Int):E04ShapeStem?{
            val response=shot.surface?.skin?.morph?.response?:return null
            NexusPhoneBudget.ready(c,signal)
            val item=placements.getValue(response.cue)
            val sound=item.cue.sound
            require(take.project.isNotBlank()){"Use a cue from this rig’s project"}
            val file=verified.getOrPut(sound){sound.source(c,signal,take.project)}
            return E04ShapeStem(first,shot.frames,take.fps,take.mixRate,response,item,file){NexusPhoneBudget.ready(c,signal)}
        }
        fun open(shot:E04Shot,first:Int):E04PulseSession?{
            val links=shot.layers.mapIndexedNotNull{i,layer->layer.pulse?.let{i to it}}.toMap()
            if(links.isEmpty())return null
            val rate=take.mixRate
            for(pulse in links.values){
                NexusPhoneBudget.ready(c,signal)
                val item=placements.getValue(pulse.cue)
                require(pulse.overlap(item,first,shot.frames,take.fps,rate))
                val sound=item.cue.sound
                verified.getOrPut(sound){sound.source(c,signal,take.project.takeIf{it.isNotBlank()})}
            }
            return E04PulseSession(first,take.fps,rate,links,placements,verified){NexusPhoneBudget.ready(c,signal)}
        }
    }
}
