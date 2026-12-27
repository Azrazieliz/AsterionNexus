package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Operational K06 usage, not artistic acceptance or an assertion that a
 * particular file caused the outcome. The final independently read-back E04
 * raster, exact original signed law bank, actual native editable rig
 * projection and complete delivered clip clock must all agree. */
internal object NexusCreatorMotionUseCore {
    const val SCHEMA="nexus.creator-downstream-motion-use/1"
    private val p=NexusCorpusProtocol
    private data class Clip(val native:JSONObject,val ranges:MutableList<Pair<Int,Int>>)
    fun measure(pin:NexusPrivateReviewSource.Binding,manifest:String,receipt:JSONObject,receiptSha:String):JSONObject?{
        require(pin.profile=="K06"&&p.sha.matches(manifest)&&p.sha.matches(receiptSha))
        if(receipt.optString("profile")!="E04")return null
        val result=receipt.optJSONObject("nativeResult")?:return null
        if(result.opt("qualityAccepted")!=false||result.opt("exactTiming")!=true||result.has("rigGuidance"))return null
        fun isPin(row:JSONObject)=row.optString("profile")==pin.profile&&row.optString("namespace")==pin.namespace&&
            row.optString("revision")==pin.revision&&row.optString("sha256")==pin.sha&&row.optString("manifestChunk")==manifest
        val knowledge=result.optJSONArray("knowledge")?:return null
        val motions=(0 until knowledge.length()).mapNotNull{knowledge.optJSONObject(it)}.filter{it.optString("profile")=="K06"}
        if(motions.distinctBy{it.optString("sha256")}.size!=1||motions.none(::isPin))return null
        val files=receipt.optJSONArray("files")?:return null
        val output=(0 until files.length()).mapNotNull{files.optJSONObject(it)}.singleOrNull{
            it.optString("mime")=="image/apng"&&it.optString("sha256")==result.optString("encodedApngSha256")
        }?:return null
        val outputSha=output.getString("sha256")
        if(!p.sha.matches(outputSha)||output.optLong("bytes")<=0||!p.sha.matches(result.optString("orderedRgbaSha256")))return null
        val fps=result.optInt("fps",0);val frames=result.optInt("frames",0)
        if(fps<=0||frames<=0)return null
        val shots=result.optJSONArray("shotEvidence")?:return null
        val clips=LinkedHashMap<String,Clip>();var total=0L
        for(i in 0 until shots.length()){
            val shot=shots.optJSONObject(i)?:return null
            val count=shot.optInt("frames",0)
            if(count<=0||!p.sha.matches(shot.optString("rgbaSha256")))return null
            total=Math.addExact(total,count.toLong())
            val rig=shot.optJSONObject("generalRig")?:return null
            val native=rig.optJSONObject("native")?:return null
            if(rig.optString("schema")!="nexus.e04-general-rig-layer/1"||
                native.optString("schema")!="asterion.e04-general-rig-clip/1"||native.opt("sourceUnchanged")!=true||
                native.opt("qualityAccepted")!=false||native.optInt("fps")!=fps||native.optLong("bytes")<=0||
                !p.sha.matches(native.optString("sourceSha256"))||!p.sha.matches(rig.optString("renderDigest")))return null
            val digest=native.optString("sha256")
            if(!p.sha.matches(digest)||rig.optString("sha256")!=digest)return null
            val law=native.optJSONObject("witness")?.optJSONObject("motion")?.optJSONObject("responsiveK06")?:return null
            val actual=law.optJSONArray("actualLaws")?:return null
            if(actual.length()!=1||!isPin(actual.getJSONObject(0))||law.opt("absoluteRestScreenDisplacement")!=true||
                law.opt("opticalFlowClaimed")!=false||!p.sha.matches(law.optString("bankSha256"))||
                law.optInt("frames")!=native.optInt("frames")||law.optLong("bytes")<=0)return null
            val end=native.optInt("frames",0);if(end<=0)return null
            val range=rig.optJSONArray("clipRange")
            val startAt=if(range!=null)range.optInt(0,-1)else 0
            val endAt=if(range!=null)range.optInt(1,-1)else end
            if(range!=null&&range.length()!=2||startAt<0||endAt<=startAt||endAt>end||endAt-startAt!=count)return null
            val clip=clips.getOrPut(digest){Clip(native,mutableListOf())}
            if(!p.same(clip.native,native))return null
            clip.ranges.add(startAt to endAt)
        }
        if(total!=frames.toLong()||clips.isEmpty())return null
        var samples=0L;var before=0.0;var after=0.0;val observed=JSONArray()
        for((digest,clip) in clips){
            var next=0
            for((from,to) in clip.ranges.sortedBy{it.first}){
                if(from!=next)return null;next=to
            }
            if(next!=clip.native.getInt("frames"))return null
            val motion=clip.native.getJSONObject("witness").getJSONObject("motion")
            if(motion.optString("schema")!="asterion.e04-general-affine-motion/1"||
                motion.opt("originalRestScalePreserved")!=true)return null
            val n=motion.optLong("observedJointSamples",0L)
            val prior=motion.optDouble("projectedSquaredErrorBefore",Double.NaN)
            val final=motion.optDouble("projectedSquaredErrorAfter",Double.NaN)
            if(n<=0||!prior.isFinite()||prior<0||!final.isFinite()||final<0)return null
            samples=Math.addExact(samples,n);before+=prior;after+=final
            if(!before.isFinite()||!after.isFinite())return null
            observed.put(JSONObject().put("actualEditableRigSha256",digest).put("completeRenderedFrames",next)
                .put("observedJointSamples",n).put("projectedSquaredErrorBefore",prior).put("projectedSquaredErrorAfter",final)
                .put("bankSha256",motion.getJSONObject("responsiveK06").getString("bankSha256")))
        }
        return JSONObject().put("schema",SCHEMA).put("outputSha256",outputSha).put("receiptSha256",receiptSha)
            .put("verifiedPositiveUse",before>after&&samples>0).put("diagnosticFailure",after>before)
            .put("actualProjectedFitBefore",before).put("actualProjectedFitAfter",after).put("actualJointSamples",samples)
            .put("exactDeliveredFrames",frames).put("fps",fps).put("actualRenderedClips",observed)
            .put("selectedSingleLaw",true).put("sourceMotionCaptureIndependentlyObserved",false)
            .put("productionQualityAccepted",false).put("causalUtilityEstablished",false)
    }
}
