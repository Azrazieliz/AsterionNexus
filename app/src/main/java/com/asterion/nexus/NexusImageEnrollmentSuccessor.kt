package com.asterion.nexus

import org.json.JSONObject

/** Host continuity binding, not a native authorization or a learned model.
 * Stage independently verifies actual signed historical and new source Readers;
 * native acquisition verifies them again before preserving numerical state. */
internal object NexusImageEnrollmentSuccessor {
    private val p=NexusCorpusProtocol
    private val fields=setOf("maximum_nodes","maximum_parameters","maximum_tensor_elements","maximum_total_elements")
    private const val OFFER=9007199254740991L
    private const val SCHEMA="nexus.verified-image-source-enrollment/1"
    private fun offer()=JSONObject().also{j->fields.forEach{j.put(it,OFFER)}}
    fun useful(s:NexusArtworkTrainingSetup.Source,admission:NexusNativeTaskOptions.Admission):Boolean{
        val memory=admission.resources.getLong("memory_bytes");val store=admission.maximumStoreBytes
        val old=NexusArtworkArchitectureGrant.admitted(s.limits,s.enrollmentLimits,memory,store)
        val next=NexusArtworkArchitectureGrant.admitted(s.limits,offer(),memory,store)
        return fields.any{next.getLong(it)>old.getLong(it)}
    }
    fun binding(profile:String,namespace:String,parent:String,parentSha:String,next:String,nextSha:String,
                receipt:JSONObject,oldLimits:JSONObject):JSONObject{
        require(profile in setOf("E01","E02")&&p.uuid.matches(namespace)&&listOf(parent,parentSha,next,nextSha).all(p.sha::matches)&&parent!=next)
        require(receipt.getString("schema")=="asterion.verified-image-source-enrollment/1"&&receipt.getString("profile")==profile&&
            receipt.getString("namespace")==namespace&&receipt.getString("parentRevision")==parent&&receipt.getString("successorRevision")==next&&
            receipt.getBoolean("actualSourceTopologyUnchanged")&&!receipt.getBoolean("checkpointTransferred"))
        val marker=receipt.getJSONObject("enrollment")
        require(marker.getString("profile")==profile&&marker.getString("parentRevision")==parent&&
            marker.getString("parentManifestChunk")==receipt.getString("parentManifestChunk")&&
            listOf("parentManifestChunk","profileRecord","mechanismRecord","oldEnrollmentRecord","newEnrollmentRecord").all{p.sha.matches(marker.getString(it))}&&
            p.sha.matches(receipt.getString("successorManifestChunk"))&&marker.getString("oldEnrollmentRecord")!=marker.getString("newEnrollmentRecord")&&
            marker.getBoolean("sourceTopologyUnchanged")&&!marker.getBoolean("numericalAllocation")&&!marker.getBoolean("checkpointTransferred"))
        require(p.same(marker.getJSONObject("oldLimits"),oldLimits)&&p.same(marker.getJSONObject("newLimits"),offer())&&fields.any{oldLimits.getLong(it)<OFFER})
        return JSONObject().put("schema",SCHEMA).put("profile",profile).put("namespace",namespace)
            .put("parentRevision",parent).put("parentSha",parentSha).put("successorRevision",next).put("successorSha",nextSha).put("nativeReceipt",p.copy(receipt))
    }
    fun matches(b:JSONObject,profile:String,namespace:String,parent:String,parentSha:String,next:String,nextSha:String):Boolean=runCatching{
        val receipt=b.getJSONObject("nativeReceipt")
        val canonical=binding(profile,namespace,parent,parentSha,next,nextSha,receipt,receipt.getJSONObject("enrollment").getJSONObject("oldLimits"))
        p.same(b,canonical)
    }.getOrDefault(false)
    fun sameSource(old:NexusArtworkTrainingSetup.Source,next:NexusArtworkTrainingSetup.Source):Boolean=
        old.profile==next.profile&&old.architecture==next.architecture&&old.construction==next.construction&&old.preparation==next.preparation&&old.metadata==next.metadata&&
        p.same(old.limits,next.limits)&&p.same(old.optimizer,next.optimizer)&&p.same(old.profileContract,next.profileContract)&&p.same(old.exportPolicy,next.exportPolicy)&&
        old.sourceExtent.toString()==next.sourceExtent.toString()&&old.dependencyCount==next.dependencyCount&&p.same(next.enrollmentLimits,offer())
}
