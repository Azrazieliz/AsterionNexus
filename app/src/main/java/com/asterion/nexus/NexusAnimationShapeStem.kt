package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** A response consumes a frame interval, never all samples of a track.
 * The opening frame is also needed in every window for planted contact.
 * A silent draft and a final movie use identical underlying cue timing. */
internal class E04ShapeStem(
    private val first:Int,private val frames:Int,private val fps:Int,private val rate:Int,
    val drive:E04Pulse,val item:E04Cue.Placement,private val file:File,private val check:()->Unit
){
    private val p=NexusCorpusProtocol
    private val sound=item.cue.sound
    private val stamp=file.lastModified()
    init{require(drive.channel=="shape"&&drive.overlap(item,first,frames,fps,rate))}
    private val opening by lazy{E04Pulse.power(item,file,first,1,fps,rate,check).single()}
    private val clock=JSONObject().put("schema","e04.shape-sound/1").put("response",drive.json())
        .put("source",sound.sha).put("profile",sound.profile).put("producer",sound.producer)
        .put("namespace",sound.namespace).put("revision",sound.revision).put("timing",p.digest(item.json()))
        .put("first",first).put("fps",fps).put("rate",rate)
    val start=p.digest(clock)
    private fun stable(){
        check()
        require(file.isFile&&file.canonicalFile==file&&file.length()==sound.bytes&&file.lastModified()==stamp){
            "The shape’s source cue changed. Restore the original or unlink its response."
        }
    }
    fun window(offset:Int,n:Int,prior:String?=null):JSONObject{
        stable()
        require(offset in 0 until frames&&n in 1..frames-offset)
        val available=Runtime.getRuntime().let{it.maxMemory()-it.totalMemory()+it.freeMemory()}
        require(n*256L<=available/4){"Free working memory for the selected cue window"}
        val power=E04Pulse.power(item,file,Math.addExact(first,offset),n,fps,rate,check)
        if(offset==0)require(power.first()==opening)
        stable()
        return JSONObject().put("schema","e04.shape-window/1").put("source",sound.sha).put("cue",drive.cue)
            .put("first",first).put("fps",fps).put("rate",rate).put("offset",offset).put("openingPower",opening)
            .put("prior",prior).put("power",JSONArray().apply{for(value in power)put(value)})
    }
    fun proof(count:Int,end:String):JSONObject{
        stable()
        require(count in 1..frames&&p.sha.matches(end))
        return p.copy(clock).put("frames",count).put("start",start).put("weightDigest",end)
    }

    companion object{
        fun disclose(shape:E04Sculpt,row:JSONObject):JSONObject{
            val response=checkNotNull(shape.response)
            val p=NexusCorpusProtocol
            val body=p.copy(row)
            val end=body.remove("weightDigest") as String
            val count=body.remove("frames") as Int
            val start=body.remove("start") as String
            require(p.sha.matches(end)&&count>0&&p.digest(body)==start&&body.get("schema")=="e04.shape-sound/1")
            require(p.same(body.getJSONObject("response"),response.json())&&body.getString("profile") in setOf("E05","E06")&&
                p.uuid.matches(body.getString("namespace"))&&body.getInt("fps") in 1..65535&&body.getInt("rate") in 8000..65535&&
                body.getInt("first")>=0)
            for(name in listOf("source","producer","revision","timing"))require(p.sha.matches(body.getString(name)))
            require(body.length()==11)
            return p.copy(row)
        }
    }
}

/** Compare the final exported f32 weights, not a recomputed loudness
 * curve, against the weights that actually reached E04's skinner. */
internal class E04WeightChain(start:String,first:Int=0){
    private val p=NexusCorpusProtocol
    private val md=MessageDigest.getInstance("SHA-256")
    private val last=NexusAnimationSequence.unpack(start,32)
    private val sample=ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
    private var next=first
    fun add(frame:Int,weight:Float){
        require(frame==next&&weight in 0f..1f)
        sample.putInt(0,frame);sample.putFloat(4,weight)
        md.update(last);md.update(sample.array())
        require(md.digest(last,0,last.size)==last.size)
        next++
    }
    fun finish(frames:Int):String{require(next==frames);return p.hex(last)}
}
