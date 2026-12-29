package com.asterion.nexus

import org.json.JSONObject
import kotlin.math.abs
import kotlin.math.max

/** Cross-body authored motion reuse from actual original native project
 * output. No copied source body, external reference, canonical Motion or
 * independent capture/quality assertion. */
internal object NexusProjectRigDonor {
    private val p=NexusCorpusProtocol
    const val SCHEMA="nexus.project-rig-motion-donor/1"
    fun proof(target:JSONObject,finished:JSONObject,sourceModel:String,clipKey:String,clip:JSONObject,ordinal:Int):JSONObject{
        NexusProjectRigReference.validate(target)
        val frames=clip.getInt("frames");val fps=clip.getInt("fps")
        val motion=clip.getJSONObject("witness").getJSONObject("motion")
        require(clip.getString("schema")=="asterion.e04-general-rig-clip/1"&&clip.getString("sourceSha256")==sourceModel&&
            clip.getBoolean("sourceUnchanged")&&!clip.getBoolean("qualityAccepted")&&frames>1&&fps>0&&frames%fps==0&&
            (motion.optBoolean("sourceBoundDirectLearnedLocalRotations")||motion.optBoolean("sourceBoundDirectLearnedLocalTranslations"))&&
            motion.optInt("learnedTrackCount")>0&&motion.optInt("actualCheckedSkinSamples")==frames&&motion.opt("rasterIkUsed")==false&&
            motion.opt("originalGeometryMaterialAndBindPreserved")==true&&motion.opt("independentCaptureClaimed")==false)
        return JSONObject().put("schema",SCHEMA).put("project",target.getString("project")).put("targetRig",p.digest(target))
            .put("targetModel",target.getJSONObject("output").getString("sha")).put("sourceModel",sourceModel)
            .put("finishedSource",finished).put("clipKey",clipKey).put("clipSha256",clip.getString("sha256"))
            .put("clipBytes",clip.getLong("bytes")).put("clipReceiptSha256",p.digest(clip)).put("ordinal",ordinal)
            .put("sourceTracks",motion.getInt("learnedTrackCount")).put("frames",frames).put("fps",fps)
            .put("ownerSelected",false).put("independentMotionQualityAccepted",false).also{validate(it,target)}
    }
    fun validate(proof:JSONObject,target:JSONObject){
        require(proof.getString("schema")==SCHEMA&&proof.get("ownerSelected")==false&&proof.get("independentMotionQualityAccepted")==false&&
            proof.getString("project")==target.getString("project")&&proof.getString("targetRig")==p.digest(target)&&
            proof.getString("targetModel")==target.getJSONObject("output").getString("sha")&&proof.getString("sourceModel")!=proof.getString("targetModel"))
        for(k in listOf("sourceModel","targetModel","clipKey","clipSha256","clipReceiptSha256"))require(p.sha.matches(proof.getString(k)))
        val finished=proof.getJSONObject("finishedSource")
        require(finished.getString("project")==proof.getString("project")&&finished.getString("schema")=="nexus.finished-original-motion-observation/1"&&
            finished.get("independentQualityAccepted")==false&&p.sha.matches(finished.getString("nativeReceiptSha256")))
        require(proof.getLong("clipBytes")>=64&&proof.getInt("ordinal")>=0&&proof.getInt("sourceTracks")>0&&proof.getInt("frames")>1&&
            proof.getInt("fps")>0&&proof.getInt("frames")%proof.getInt("fps")==0)
    }
    fun direction(target:JSONObject,proof:JSONObject):String{
        validate(proof,target)
        return "Develop the next original project scene with the retained distinct body and the exact earlier authored joint movement. Retarget the earlier editable native local motion on its actual clock without transferring the donor body, materials or identity.\n"+target.getString("brief")
    }
    fun nativeAccepted(proof:JSONObject,native:JSONObject):Boolean=runCatching{
        val frames=proof.getInt("frames");val fps=proof.getInt("fps")
        val motion=native.getJSONObject("witness").getJSONObject("motion")
        val seconds=motion.getJSONArray("originalSeconds")
        val duration=(frames-1).toDouble()/fps
        // GLTF stores ordinary native clocks as f32; allow only one
        // representational clock ULP, never an omitted/repeated frame.
        val tolerance=max(Math.ulp(duration.toFloat()).toDouble(),1e-8)
        val channels=motion.getJSONArray("transferredChannels")
        val observations=(0 until channels.length()).map(channels::getJSONObject)
        val sourceKeys=observations.map{it.getInt("sourceNode") to it.getString("path")}
        val targetKeys=observations.map{it.getInt("targetNode") to it.getString("path")}
        val continuity=motion.getJSONObject("editableContinuity")
        native.getString("schema")=="asterion.e04-general-rig-clip/1"&&native.getString("sourceSha256")==proof.getString("targetModel")&&
            native.getInt("frames")==frames&&native.getInt("fps")==fps&&native.getBoolean("sourceUnchanged")&&!native.getBoolean("qualityAccepted")&&
            motion.getString("schema")=="asterion.e04-authored-structural-retarget/1"&&motion.getString("targetSha256")==proof.getString("targetModel")&&
            motion.getString("donorSha256")==proof.getString("clipSha256")&&motion.getInt("originalClipOrdinal")==proof.getInt("ordinal")&&
            seconds.length()==2&&abs(seconds.getDouble(0))<=tolerance&&abs(seconds.getDouble(1)-duration)<=tolerance&&
            motion.getJSONArray("unresolvedOriginalChannels").length()==0&&channels.length()==proof.getInt("sourceTracks")&&
            sourceKeys.distinct().size==sourceKeys.size&&targetKeys.distinct().size==targetKeys.size&&
            (sourceKeys+targetKeys).all{it.first>=0&&it.second in setOf("rotation","translation")}&&
            observations.all{it.optBoolean("originalCurveClockQualified")}&&
            motion.getJSONArray("jointCorrespondences").length()>0&&motion.getInt("actualCheckedSkinSamples")==frames&&
            continuity.getBoolean("sourceCurveAndSkinCompared")&&continuity.getBoolean("serializedKeysAndInterpolationVerified")&&
            continuity.getInt("sampledFallbackTracks")==0&&motion.getBoolean("originalGeometryMaterialAndBindPreserved")&&
            motion.getBoolean("unmappedTargetJointsRetained")&&motion.getBoolean("sourceAuthoredMotion")&&!motion.getBoolean("independentCaptureClaimed")&&
            !motion.getBoolean("rasterIkUsed")&&!motion.getBoolean("independentMotionQualityVerified")
    }.getOrDefault(false)
    fun rendered(proof:JSONObject,target:JSONObject,record:JSONObject,take:JSONObject):Boolean=runCatching{
        validate(proof,target)
        if(!NexusProjectRigReference.rendered(target,record,take)||take.getInt("fps")!=proof.getInt("fps")||
            record.getInt("frames")!=proof.getInt("frames"))return@runCatching false
        val rows=record.getJSONArray("shotEvidence")
        (0 until rows.length()).all{nativeAccepted(proof,rows.getJSONObject(it).getJSONObject("generalRig").getJSONObject("native"))}
    }.getOrDefault(false)
}
