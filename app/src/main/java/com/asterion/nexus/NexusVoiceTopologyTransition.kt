package com.asterion.nexus

import org.json.JSONObject

/** An explicitly selected new Voice graph is a candidate against the actual
 * previous edition, not a fictional refinement of incompatible weights.
 * Comparison and competence qualification remain mandatory and independent. */
internal object NexusVoiceTopologyTransition {
    const val SCHEMA="nexus.e06-topology-transition/1"
    const val LIBRARY="nexus.voice.library48k.v2"
    const val STUDIO="nexus.voice.studio48k.v3"
    const val CONCERT="nexus.voice.concert48k.v1"
    const val SYMPHONIC="nexus.voice.symphonic48k.v1"
    const val STUDIO_SUFFIX="nexus.voice.studio48k.v4"
    const val CONCERT_SUFFIX="nexus.voice.concert48k.v2"
    const val SYMPHONIC_SUFFIX="nexus.voice.symphonic48k.v2"
    const val STUDIO_PITCH="nexus.voice.studio48k.v5"
    const val CONCERT_PITCH="nexus.voice.concert48k.v3"
    const val SYMPHONIC_PITCH="nexus.voice.symphonic48k.v3"
    const val STUDIO_RELATIVE_PITCH="nexus.voice.studio48k.v6"
    const val CONCERT_RELATIVE_PITCH="nexus.voice.concert48k.v4"
    const val SYMPHONIC_RELATIVE_PITCH="nexus.voice.symphonic48k.v4"
    const val STUDIO_SPECTRUM="nexus.voice.studio48k.v7"
    const val CONCERT_SPECTRUM="nexus.voice.concert48k.v5"
    const val SYMPHONIC_SPECTRUM="nexus.voice.symphonic48k.v5"
    const val STUDIO_TAIL="nexus.voice.studio48k.v8"
    const val CONCERT_TAIL="nexus.voice.concert48k.v6"
    const val SYMPHONIC_TAIL="nexus.voice.symphonic48k.v6"
    const val STUDIO_SINGING="nexus.voice.studio48k.v9"
    const val CONCERT_SINGING="nexus.voice.concert48k.v7"
    const val SYMPHONIC_SINGING="nexus.voice.symphonic48k.v7"
    const val STUDIO_SCORED="nexus.voice.studio48k.v10"
    const val CONCERT_SCORED="nexus.voice.concert48k.v8"
    const val SYMPHONIC_SCORED="nexus.voice.symphonic48k.v8"
    const val ORCHESTRAL_SCORED="nexus.voice.orchestral48k.v1"
    const val STUDIO_LEXICAL="nexus.voice.studio48k.v11"
    const val CONCERT_LEXICAL="nexus.voice.concert48k.v9"
    const val SYMPHONIC_LEXICAL="nexus.voice.symphonic48k.v9"
    const val ORCHESTRAL_LEXICAL="nexus.voice.orchestral48k.v2"
    private val targets=setOf(LIBRARY,STUDIO,CONCERT,SYMPHONIC,STUDIO_SUFFIX,CONCERT_SUFFIX,SYMPHONIC_SUFFIX,
        STUDIO_PITCH,CONCERT_PITCH,SYMPHONIC_PITCH,STUDIO_RELATIVE_PITCH,CONCERT_RELATIVE_PITCH,SYMPHONIC_RELATIVE_PITCH,STUDIO_SPECTRUM,CONCERT_SPECTRUM,SYMPHONIC_SPECTRUM,STUDIO_TAIL,CONCERT_TAIL,SYMPHONIC_TAIL,STUDIO_SINGING,CONCERT_SINGING,SYMPHONIC_SINGING,STUDIO_SCORED,CONCERT_SCORED,SYMPHONIC_SCORED,ORCHESTRAL_SCORED,STUDIO_LEXICAL,CONCERT_LEXICAL,SYMPHONIC_LEXICAL,ORCHESTRAL_LEXICAL)
    // Keep the 48 kHz observation law separate from learned capacity.
    // The new studio edition changes actual tensor shapes, so it is an
    // independent candidate, never a refinement of incompatible weights.
    fun target(request:JSONObject):String?{
        if(request.getString("profile")!="E06")return null
        val source=request.getJSONObject("proposal").getJSONObject("architecture").getJSONObject("source")
        if(source.getJSONObject("voiceProfile").getString("id")!=LIBRARY)return null
        return source.optString("voiceCapacityEdition",LIBRARY).takeIf{it in targets}
    }
    fun selected(request:JSONObject)=target(request)!=null
    fun record(baseline:NexusPrivateReviewSource.Binding,checkpoint:String?,requestSha:String,target:String=LIBRARY):JSONObject{
        require(baseline.profile=="E06"&&NexusCorpusProtocol.sha.matches(requestSha)&&target in targets)
        return JSONObject().put("schema",SCHEMA).put("baseline",baseline.sha).put("baselineRevision",baseline.revision)
            .put("baselineCheckpoint",checkpoint?:JSONObject.NULL).put("requestSha256",requestSha).put("target",target)
    }
    fun matches(saved:JSONObject?,baseline:NexusPrivateReviewSource.Binding,checkpoint:String?,requestSha:String,target:String?=null):Boolean{
        val selected=target?:saved?.optString("target")?:return false
        return selected in targets&&saved!=null&&NexusCorpusProtocol.same(saved,record(baseline,checkpoint,requestSha,selected))
    }
    fun matchesJournal(journal:JSONObject,baseline:NexusPrivateReviewSource.Binding,prior:JSONObject?):Boolean=
        baseline.profile=="E06"&&matches(journal.optJSONObject("voiceTopologyTransition"),baseline,prior?.optString("checkpointSha256"),journal.getString("requestSha256"))
}
