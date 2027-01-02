package com.asterion.nexus

import org.json.JSONObject
import java.security.MessageDigest

/** Only a pending decoded 64x64 derivative, not a local original.
 * Authenticated source identity, presentation clock, exact ordinal,
 * observed source extent, next ordinal and raster digest are inseparable.
 * A resumed inference page can use these measured pixels without fetching
 * or decoding the original again. No label or semantic authority is added. */
internal class NexusRawVideoCheckpoint private constructor(val meta:JSONObject,val rgb:ByteArray){
    val sha get()=meta.getString("originalSha256")
    val bytes get()=meta.getLong("originalBytes")
    val clock get()=meta.getString("frameClockDigest")
    val track get()=meta.getInt("track")
    val ordinal get()=meta.getLong("ordinal")
    val count get()=meta.getLong("frameCount")
    val next get()=meta.getLong("nextOrdinal")
    val width get()=meta.getInt("width")
    val height get()=meta.getInt("height")
    val position get()=meta.getJSONObject("presentationTime")
    val pixel get()=meta.getString("sampledRasterSha256")
    val finished get()=next==count
    val digest get()=p.digest(meta)
    fun samePosition(sourceBytes:Long,expectedOrdinal:Long,expectedSha:String?,expectedClock:String?,expectedTrack:Int?,expectedCount:Long?):Boolean=
        bytes==sourceBytes&&ordinal==expectedOrdinal&&
            (expectedSha==null||(sha==expectedSha&&clock==expectedClock&&track==expectedTrack&&count==expectedCount))
    companion object{
        private val p=NexusCorpusProtocol
        private const val SCHEMA="nexus.e08-pending-decoded-video-raster/1"
        private fun hash(rgb:ByteArray)=p.hex(MessageDigest.getInstance("SHA-256").digest(rgb))
        fun create(sha:String,bytes:Long,clock:String,track:Int,ordinal:Long,count:Long,next:Long,width:Int,height:Int,
                   position:JSONObject,rgb:ByteArray):NexusRawVideoCheckpoint{
            val metadata=JSONObject().put("schema",SCHEMA).put("originalSha256",sha).put("originalBytes",bytes)
                .put("frameClockDigest",clock).put("track",track).put("ordinal",ordinal).put("frameCount",count)
                .put("nextOrdinal",next).put("width",width).put("height",height).put("presentationTime",p.copy(position))
                .put("sampledRasterSha256",hash(rgb)).put("canonicalWrite",false).put("wholeVideoClassification",false)
            return restore(metadata,rgb,p.digest(metadata))
        }
        fun restore(meta:JSONObject,rgb:ByteArray,expectedDigest:String):NexusRawVideoCheckpoint{
            require(meta.getString("schema")==SCHEMA&&p.sha.matches(expectedDigest)&&p.digest(meta)==expectedDigest)
            require(p.sha.matches(meta.getString("originalSha256"))&&meta.getLong("originalBytes")>0&&
                p.sha.matches(meta.getString("frameClockDigest"))&&meta.getInt("track")>=0&&meta.getInt("width")>0&&meta.getInt("height")>0)
            val ordinal=meta.getLong("ordinal");val count=meta.getLong("frameCount");val next=meta.getLong("nextOrdinal")
            require(ordinal in 0 until count&&next in ordinal+1..count&&(next!=count||ordinal==count-1))
            require(meta.getJSONObject("presentationTime").getLong("denominator")>0)
            meta.getJSONObject("presentationTime").getLong("numerator")
            require(rgb.size==3*64*64&&meta.getString("sampledRasterSha256")==hash(rgb)&&
                meta.get("canonicalWrite")==false&&meta.get("wholeVideoClassification")==false)
            return NexusRawVideoCheckpoint(p.copy(meta),rgb.copyOf())
        }
    }
}
