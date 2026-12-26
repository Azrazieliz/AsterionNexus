package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.io.DataInputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.security.MessageDigest

/** Actual global rank map of one immutable previous winner. K04's signed
 * Tone law is still executed by native Files; no style law lives here. */
internal object NexusArtworkStyleRank {
    const val SCHEMA="asterion.artwork-style-rank-frame/1"
    private val p=NexusCorpusProtocol
    private val pins=listOf("namespace","revision","sha256","manifestChunk")
    fun pin(rule:JSONObject)=JSONObject().also{out->
        require(rule.optString("profile")=="K04"&&rule.getJSONObject("model").getString("kind")=="Tone")
        for(key in pins)out.put(key,rule.getString(key))
    }
    class Collector {
        private val bins=Array(3){LongArray(256)}
        private var visible=0L
        fun pixel(row:ByteArray,at:Int){
            if((row[at+3].toInt() and 255)==0)return
            visible=Math.addExact(visible,1)
            for(c in 0..2)bins[c][row[at+c].toInt() and 255]++
        }
        fun observation(width:Int,height:Int,digest:String):Observation?{
            require(width>0&&height>0&&p.sha.matches(digest)&&visible<=width.toLong()*height)
            return if(visible==0L)null else Observation(width,height,digest,visible,Array(3){bins[it].clone()})
        }
    }
    data class Scan(val rasterSha256:String,val observation:Observation?)
    data class Observation(val width:Int,val height:Int,val rasterSha256:String,val visible:Long,val bins:Array<LongArray>){
        init{require(width>0&&height>0&&visible in 1..width.toLong()*height&&p.sha.matches(rasterSha256)&&bins.size==3&&bins.all{it.size==256&&it.all{n->n>=0}&&it.fold(0L){a,z->Math.addExact(a,z)}==visible})}
        val histogramSha256:String get(){
            val md=MessageDigest.getInstance("SHA-256");md.update((SCHEMA+"\u0000").toByteArray(Charsets.UTF_8))
            val bytes=ByteBuffer.allocate(8).order(ByteOrder.LITTLE_ENDIAN)
            fun update(n:Long){bytes.clear();bytes.putLong(n);md.update(bytes.array())}
            update(width.toLong());update(height.toLong());update(visible);md.update(rasterSha256.toByteArray(Charsets.UTF_8))
            for(channel in bins)for(n in channel)update(n)
            return p.hex(md.digest())
        }
        fun wire():JSONObject=JSONObject().put("schema",SCHEMA).put("width",width).put("height",height)
            .put("parentRasterSha256",rasterSha256).put("visible",visible).put("histogramSha256",histogramSha256)
            .put("counts",JSONArray(bins.map{channel->JSONArray(channel.toList())}))
        fun frame(rule:JSONObject)=wire().put("style",pin(rule))
        fun receipt(rule:JSONObject)=frame(rule).apply{remove("counts")}
    }
    fun from(raw:JSONObject):Observation{
        require(raw.getString("schema")==SCHEMA)
        val rows=raw.getJSONArray("counts");require(rows.length()==3)
        val observation=Observation(raw.getInt("width"),raw.getInt("height"),raw.getString("parentRasterSha256"),raw.getLong("visible"),
            Array(3){c->val bins=rows.getJSONArray(c);require(bins.length()==256);LongArray(256){bins.getLong(it)}})
        require(observation.histogramSha256==raw.getString("histogramSha256"));return observation
    }
    /** Digest and histogram share the same exact byte traversal. Fixed-size
     * blocks avoid allocating a full-resolution row or raster. */
    fun scan(file:File,w:Int,h:Int,cancel:()->Unit):Scan{
        require(w>0&&h>0);val expected=Math.multiplyExact(Math.multiplyExact(w.toLong(),h.toLong()),4L)
        require(file.isFile&&file.canonicalFile==file.absoluteFile&&file.length()==expected)
        val hash=MessageDigest.getInstance("SHA-256");val collector=Collector();val block=ByteArray(65536);var left=expected
        DataInputStream(file.inputStream().buffered()).use{input->
            while(left>0){cancel();val n=minOf(left,block.size.toLong()).toInt();input.readFully(block,0,n);hash.update(block,0,n)
                for(at in 0 until n step 4)collector.pixel(block,at);left-=n
            }
            require(input.read()==-1&&file.length()==expected)
        }
        val digest=p.hex(hash.digest());return Scan(digest,collector.observation(w,h,digest))
    }
    fun verify(frame:JSONObject,receipt:JSONObject){
        require(receipt.getString("schema")==SCHEMA&&receipt.getBoolean("globalToneApplied")&&
            receipt.getString("parentRasterSha256")==frame.getString("parentRasterSha256")&&
            receipt.getString("histogramSha256")==frame.getString("histogramSha256")&&
            p.same(receipt.getJSONObject("style"),frame.getJSONObject("style")))
    }
}
