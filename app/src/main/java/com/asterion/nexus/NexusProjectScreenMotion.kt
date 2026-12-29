package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Exact project-owned authored K06 motion, evaluated on the actual source
 * raster's receiver clock. Different frames are required, not just a
 * manifest claiming Motion capability. */
internal object NexusProjectScreenMotion {
    private val p=NexusCorpusProtocol
    const val SCHEMA="nexus.project-screen-motion/1"
    fun fieldDigest(positions:List<Array<DoubleArray?>>,check:()->Unit={}):String?{
        require(positions.size>1)
        val hash=MessageDigest.getInstance("SHA-256")
        val first=arrayOfNulls<DoubleArray>(16);var varying=false
        for(frame in positions){
            check();require(frame.size==16)
            val law=JSONArray()
            for((index,value) in frame.withIndex()){
                if(value==null)law.put(JSONObject.NULL)
                else{
                    require(value.size==2&&value.all(Double::isFinite))
                    val previous=first[index]
                    if(previous==null)first[index]=value.copyOf()
                    else if(previous.indices.any{value[it]!=previous[it]})varying=true
                    // Same exact aggregation as the ordinary native sequence.
                    law.put(JSONArray(listOf(listOf(value).sumOf{it[0]},listOf(value).sumOf{it[1]})))
                }
            }
            val encoded=p.canonical(law)
            hash.update(p.utf8(encoded))
        }
        return if(varying)p.hex(hash.digest()) else null
    }
    fun proof(project:String,sourceDigest:String,original:JSONObject,motionPin:JSONObject,uri:String,field:String,frames:Int,fps:Int):JSONObject{
        val proof=JSONObject().put("schema",SCHEMA).put("project",project).put("authoredReferenceSource",sourceDigest)
            .put("original",original).put("motion",motionPin).put("uri",uri).put("fieldSha256",field)
            .put("frames",frames).put("fps",fps).put("ownerSelected",false).put("independentQualityAccepted",false)
        validate(proof);return proof
    }
    fun validate(proof:JSONObject){
        require(proof.getString("schema")==SCHEMA&&proof.get("ownerSelected")==false&&proof.get("independentQualityAccepted")==false&&
            p.uuid.matches(proof.getString("project"))&&p.sha.matches(proof.getString("authoredReferenceSource"))&&p.sha.matches(proof.getString("fieldSha256"))&&
            proof.getInt("frames")>1&&proof.getInt("fps")>0&&proof.getString("uri").isNotBlank())
        val o=proof.getJSONObject("original");require(p.sha.matches(o.getString("sha256"))&&o.getLong("bytes")>0&&o.getInt("width")>0&&o.getInt("height")>0)
        val motion=proof.getJSONObject("motion");require(motion.getString("profile")=="K06"&&p.sha.matches(motion.getString("sha256")))
        require(motion.getString("namespace").isNotBlank()&&motion.getString("revision").isNotBlank()&&motion.getString("manifestChunk").isNotBlank())
    }
    fun consumed(proof:JSONObject,sourceDigest:String,record:JSONObject):Boolean{
        validate(proof)
        val frames=proof.getInt("frames");val fps=proof.getInt("fps")
        if(proof.getString("authoredReferenceSource")!=sourceDigest||record.optString("projection")!="asterion.e04-authored-screen-motion/1"||
            record.optString("project")!=proof.getString("project")||record.optInt("frames")!=frames||record.optInt("fps")!=fps||
            record.opt("exactTiming")!=true)return false
        val layout=record.optJSONObject("layout")?:return false
        if(layout.optInt("width")!=proof.getJSONObject("original").getInt("width")||
            layout.optInt("height")!=proof.getJSONObject("original").getInt("height"))return false
        val evidence=record.optJSONArray("shotEvidence")?:return false
        if(evidence.length()!=1)return false
        val shot=evidence.getJSONObject(0);val actual=shot.optJSONObject("authoredScreenMotion")?:return false
        val sources=actual.optJSONArray("motionSources")?:return false
        val clock=actual.optJSONObject("clock")?:return false
        return shot.optInt("frames")==frames&&p.sha.matches(shot.optString("rgbaSha256"))&&
            actual.optString("schema")==record.getString("projection")&&actual.optString("originalSha256")==proof.getJSONObject("original").getString("sha256")&&
            p.sha.matches(actual.optString("restProjectionSha256"))&&actual.optString("fieldSha256")==proof.getString("fieldSha256")&&
            actual.opt("inventedSourcePixels")==false&&clock.optInt("frames")==frames&&clock.optInt("fps")==fps&&
            sources.length()==1&&p.same(sources.getJSONObject(0),proof.getJSONObject("motion"))
    }
}
