package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Ordinary Animation receives acquired local semantic hypotheses in addition
 * to the independent original-pixel Motion law. Exact frame custody and
 * clock are checked before the compact learned context is supplied. */
internal object NexusMotionAcquiredEvidence{
    private val p=NexusCorpusProtocol
    fun context(motion:JSONObject?,producerRevision:String):JSONObject?{
        val report=motion?.optJSONObject("acquiredVideoInterpretation")?:return null
        if(report.optString("schema")!="asterion.creator-acquired-motion-video/1"||report.optString("producerRevision")!=producerRevision||
            report.optBoolean("canonicalTruth",true)||report.optBoolean("independentlyAccepted",true)||
            report.optBoolean("physicalMotionEstablishedByInterpretation",true))return null
        val correspondence=motion.optJSONObject("correspondence")?:return null
        if(correspondence.optString("schema")!=NexusOriginalMotionRasters.TRANSPORT||correspondence.optBoolean("previewUsedAsEvidence",true))return null
        val originals=correspondence.getJSONArray("rasters")
        val fps=motion.getInt("clockHz")
        if(report.getInt("originalFrames")!=originals.length()||report.getInt("clockHz")!=fps||fps<=0)return null
        val compact=JSONArray();val windows=report.getJSONArray("windows");var end=0
        for(i in 0 until windows.length()){
            val row=windows.getJSONObject(i);val start=row.getInt("startFrame");val valid=row.getInt("validFrames")
            if(start!=end||valid<=0||start>originals.length()-valid||row.getInt("clockHz")!=fps||
                !p.sha.matches(row.getString("inputDigest"))||!p.sha.matches(row.getString("outputDigest")))return null
            val actual=row.getJSONArray("sourceRasters");if(actual.length()!=valid)return null
            for(k in 0 until valid){
                if(!p.same(actual.getJSONObject(k),originals.getJSONObject(start+k)))return null
            }
            end=start+valid
            val fields=row.optJSONObject("acquiredAgreedFields")?:continue
            if(!row.optBoolean("completeSearch")||row.optBoolean("independentlyAccepted",true)||fields.length()==0)continue
            compact.put(JSONObject().put("startFrame",start).put("endFrameExclusive",end)
                .put("clockHz",fps).put("observedCandidateRoles",fields).put("interpretationDigest",row.getString("outputDigest")))
        }
        if(compact.length()==0)return null
        return JSONObject().put("producerRevision",producerRevision).put("originalFrames",originals.length())
            .put("windows",compact).put("scope","Acquired original video window readings, provisional; not physical trajectories or known identities")
            .put("canonicalTruth",false)
    }
}
