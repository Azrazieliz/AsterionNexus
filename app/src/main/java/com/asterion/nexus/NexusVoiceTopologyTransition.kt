package com.asterion.nexus

import org.json.JSONObject

/** An explicitly selected new Voice graph is a candidate against the actual
 * previous edition, not a fictional refinement of incompatible weights.
 * Comparison and competence qualification remain mandatory and independent. */
internal object NexusVoiceTopologyTransition {
    const val SCHEMA="nexus.e06-topology-transition/1"
    fun selected(request:JSONObject)=request.getString("profile")=="E06"&&
        request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
            .getJSONObject("voiceProfile").getString("id")=="nexus.voice.library48k.v2"
    fun record(baseline:NexusPrivateReviewSource.Binding,checkpoint:String?,requestSha:String):JSONObject{
        require(baseline.profile=="E06"&&NexusCorpusProtocol.sha.matches(requestSha))
        return JSONObject().put("schema",SCHEMA).put("baseline",baseline.sha).put("baselineRevision",baseline.revision)
            .put("baselineCheckpoint",checkpoint?:JSONObject.NULL).put("requestSha256",requestSha).put("target","nexus.voice.library48k.v2")
    }
    fun matches(saved:JSONObject?,baseline:NexusPrivateReviewSource.Binding,checkpoint:String?,requestSha:String):Boolean=
        saved!=null&&NexusCorpusProtocol.same(saved,record(baseline,checkpoint,requestSha))
    fun matchesJournal(journal:JSONObject,baseline:NexusPrivateReviewSource.Binding,prior:JSONObject?):Boolean=
        baseline.profile=="E06"&&matches(journal.optJSONObject("voiceTopologyTransition"),baseline,prior?.optString("checkpointSha256"),journal.getString("requestSha256"))
}
