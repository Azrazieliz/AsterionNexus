package com.asterion.nexus

import org.json.JSONObject

/** The actual native acquired candidate is checked against exact literal
 * coverage before waveform synthesis. This is not an intelligibility or
 * pronunciation-quality guarantee. */
internal object NexusVoicePronunciationChoice{
    const val POLICY="asterion.voice-acquired-pronunciation-choice/1"
    fun automatic(row:JSONObject)=row.getJSONArray("phones").length()==0&&row.getJSONArray("notes").length()==0
    fun verify(row:JSONObject,text:String,language:String,phones:Int){
        val proof=row.getJSONObject("pronunciationChoice")
        val available=proof.getInt("availableCandidates");val valid=proof.getInt("validCandidates")
        val selected=proof.getInt("selectedCandidate")
        require(proof.getString("policy")==POLICY&&available>0&&valid in 1..available&&selected in 0 until available&&
            proof.getBoolean("rankedAvailableOnly")&&!proof.getBoolean("claimsCanonicalPronunciation")&&!proof.getBoolean("claimsIntelligibility")&&
            proof.getInt("literalScalarCount")==text.codePointCount(0,text.length)&&proof.getInt("phoneCount")==phones&&
            proof.getString("language").isNotBlank()&&(language.isBlank()||proof.getString("language")==language)&&
            proof.getDouble("nativeMeanTokenNll").let{it.isFinite()&&it>=0.0}&&proof.getDouble("nativeLogProbability").let{it.isFinite()&&it<=0.0}&&
            listOf("transcriptDigest","pronunciationDigest").all{NexusCorpusProtocol.sha.matches(proof.getString(it))})
        proof.getBoolean("frontierComplete")
    }
}
