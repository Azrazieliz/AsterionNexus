package com.asterion.nexus
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusVoicePronunciationChoiceTest{
    @Test fun unicodeCoverageAndActualBeamReceiptAreBound(){
        val text="A 😺"
        val proof=JSONObject().put("policy",NexusVoicePronunciationChoice.POLICY)
            .put("availableCandidates",3).put("validCandidates",2).put("selectedCandidate",1)
            .put("rankedAvailableOnly",true).put("claimsCanonicalPronunciation",false).put("claimsIntelligibility",false)
            .put("literalScalarCount",3).put("phoneCount",2).put("language","en")
            .put("nativeMeanTokenNll",0.25).put("nativeLogProbability",-7.0).put("frontierComplete",false)
            .put("transcriptDigest","a".repeat(64)).put("pronunciationDigest","b".repeat(64))
        val row=JSONObject().put("pronunciationChoice",proof)
        NexusVoicePronunciationChoice.verify(row,text,"en",2)
        proof.put("literalScalarCount",4)
        try{NexusVoicePronunciationChoice.verify(row,text,"en",2);fail()}catch(_:IllegalArgumentException){}
    }
}
