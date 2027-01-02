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
            .put("transcriptDigest",NexusVoicePronunciationChoice.transcriptDigest(text)).put("pronunciationDigest","b".repeat(64))
        val row=JSONObject().put("pronunciationChoice",proof)
        NexusVoicePronunciationChoice.verify(row,text,"en",2)
        proof.put("literalScalarCount",4)
        try{NexusVoicePronunciationChoice.verify(row,text,"en",2);fail()}catch(_:IllegalArgumentException){}
    }
    @Test fun observedFragmentsNeverMasqueradeAsMeasuredDecoderProbability(){
        val text="いあい"
        val proof=JSONObject().put("policy",NexusVoicePronunciationChoice.POLICY).put("method","observed-grapheme-composition")
            .put("availableCandidates",0).put("validCandidates",0).put("selectedCandidate",JSONObject.NULL)
            .put("rankedAvailableOnly",false).put("claimsCanonicalPronunciation",false).put("claimsIntelligibility",false)
            .put("literalScalarCount",3).put("phoneCount",3).put("language","ja")
            .put("nativeMeanTokenNll",JSONObject.NULL).put("nativeLogProbability",JSONObject.NULL).put("frontierComplete",true)
            .put("transcriptDigest",NexusVoicePronunciationChoice.transcriptDigest(text)).put("pronunciationDigest","b".repeat(64))
            .put("memoryDigest","c".repeat(64)).put("fragmentCount",3).put("observedEvidence",org.json.JSONArray(listOf("d".repeat(64))))
        val row=JSONObject().put("pronunciationChoice",proof)
        NexusVoicePronunciationChoice.verify(row,text,"ja",3)
        assertThrows(IllegalArgumentException::class.java){NexusVoicePronunciationChoice.verify(row,text,"en",3)}
        proof.put("nativeLogProbability",-0.1)
        assertThrows(IllegalArgumentException::class.java){NexusVoicePronunciationChoice.verify(row,text,"ja",3)}
    }
    @Test fun exactHistoricalDigestRejectsSameLengthUnseenJapaneseSubstitution(){
        val text="明日は雨です。"
        assertEquals("03e5e622b947c8a85d756eb331ab2fa7f213b18fe1a08db191d5d7f91fbe6992",NexusVoicePronunciationChoice.transcriptDigest(text))
        assertEquals("ddf3d2ab2efbad5d27a0fd7870f0a6304f88e03e6a65bec78598e25589049bdb",NexusVoicePronunciationChoice.transcriptDigest("< / </tag>\n\t\u0001\"\\😺"))
        val proof=JSONObject().put("policy",NexusVoicePronunciationChoice.POLICY).put("availableCandidates",1).put("validCandidates",1).put("selectedCandidate",0)
            .put("rankedAvailableOnly",true).put("claimsCanonicalPronunciation",false).put("claimsIntelligibility",false)
            .put("literalScalarCount",text.codePointCount(0,text.length)).put("phoneCount",3).put("language","ja")
            .put("nativeMeanTokenNll",0.2).put("nativeLogProbability",-1.0).put("frontierComplete",true)
            .put("transcriptDigest",NexusVoicePronunciationChoice.transcriptDigest(text)).put("pronunciationDigest","b".repeat(64))
        val row=JSONObject().put("pronunciationChoice",proof)
        NexusVoicePronunciationChoice.verify(row,text,"ja",3)
        assertThrows(IllegalArgumentException::class.java){NexusVoicePronunciationChoice.verify(row,"明日は雪です。","ja",3)}
        assertThrows(IllegalArgumentException::class.java){NexusVoicePronunciationChoice.verify(row,text,"ja",3,true)}
        assertEquals("ccb2e1341b603213ddd6492a5ed673162584666ff875617e8d2be34027a4984b",NexusVoicePronunciationChoice.transcriptDigest("か\u3099"))
        assertEquals(NexusVoicePronunciationChoice.transcriptDigest("か\u3099"),NexusVoicePronunciationChoice.transcriptDigest("が"))
    }
    @Test fun requiredNativeWitnessBindsLiteralAndActualPhoneSequence(){
        val text="明日は雨です。";val digest=NexusVoicePronunciationChoice.transcriptDigest(text)
        val proof=JSONObject().put("policy",NexusVoicePronunciationChoice.POLICY).put("availableCandidates",1).put("validCandidates",1).put("selectedCandidate",0)
            .put("rankedAvailableOnly",true).put("claimsCanonicalPronunciation",false).put("claimsIntelligibility",false)
            .put("literalScalarCount",text.codePointCount(0,text.length)).put("phoneCount",3).put("language","ja")
            .put("nativeMeanTokenNll",0.2).put("nativeLogProbability",-1.0).put("frontierComplete",true)
            .put("transcriptDigest",digest).put("pronunciationDigest","b".repeat(64))
        val phones=listOf(12L,37L,9L);val phoneDigest=NexusVoicePronunciationChoice.phoneSequenceDigest(phones)
        assertEquals("3ad03c0e241bf5e73c2c6931e01bd4dab5af442c9f87ddc53e75a543cfdfa6fd",phoneDigest)
        val witness=JSONObject().put("policy",NexusVoicePronunciationChoice.READBACK).put("rawLiteralSha256",NexusCorpusProtocol.digest(text))
            .put("transcriptDigest",digest).put("pronunciationDigest","b".repeat(64)).put("phoneSequenceDigest",phoneDigest).put("phoneCount",3)
            .put("claimsIdentity",false).put("claimsIntelligibility",false)
        val segments=org.json.JSONArray(phones.map{JSONObject().put("phone",it)})
        val row=JSONObject().put("pronunciationChoice",proof).put("pronunciationReadback",witness).put("timeline",JSONObject().put("segments",segments))
        NexusVoicePronunciationChoice.verify(row,text,"ja",3,true)
        segments.getJSONObject(1).put("phone",38);assertThrows(IllegalArgumentException::class.java){NexusVoicePronunciationChoice.verify(row,text,"ja",3,true)}
        segments.getJSONObject(1).put("phone",37);witness.put("rawLiteralSha256",NexusCorpusProtocol.digest("明日は雪です。"));assertThrows(IllegalArgumentException::class.java){NexusVoicePronunciationChoice.verify(row,text,"ja",3,true)}
    }

}
