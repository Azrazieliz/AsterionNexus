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
        require(proof.getString("policy")==POLICY&&!proof.getBoolean("claimsCanonicalPronunciation")&&!proof.getBoolean("claimsIntelligibility")&&
            proof.getInt("literalScalarCount")==text.codePointCount(0,text.length)&&proof.getInt("phoneCount")==phones&&
            proof.getString("language").isNotBlank()&&(language.isBlank()||proof.getString("language")==language)&&
            listOf("transcriptDigest","pronunciationDigest").all{NexusCorpusProtocol.sha.matches(proof.getString(it))})
        if(proof.optString("method")=="observed-grapheme-composition"){
            // No probability was measured when signed observed fragments
            // compose a new pronunciation. Verify exact source roots; the
            // native verifier independently reruns the signed composition.
            require(available>=0&&valid==0&&proof.isNull("selectedCandidate")&&
                !proof.getBoolean("rankedAvailableOnly")&&proof.isNull("nativeMeanTokenNll")&&proof.isNull("nativeLogProbability")&&
                proof.getInt("fragmentCount") in 1..phones&&NexusCorpusProtocol.sha.matches(proof.getString("memoryDigest")))
            val evidence=proof.getJSONArray("observedEvidence")
            val roots=(0 until evidence.length()).map{evidence.getString(it)}
            require(roots.isNotEmpty()&&roots.size==roots.toSet().size&&roots.all(NexusCorpusProtocol.sha::matches))
        }else{
            require(proof.isNull("method")&&available>0&&valid in 1..available&&proof.getInt("selectedCandidate") in 0 until available&&
                proof.getBoolean("rankedAvailableOnly")&&proof.getDouble("nativeMeanTokenNll").let{it.isFinite()&&it>=0.0}&&
                proof.getDouble("nativeLogProbability").let{it.isFinite()&&it<=0.0})
        }
        proof.getBoolean("frontierComplete")
    }
}
