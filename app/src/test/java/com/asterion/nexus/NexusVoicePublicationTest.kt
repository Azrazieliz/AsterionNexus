package com.asterion.nexus

import org.json.JSONObject
import org.junit.Test

class NexusVoicePublicationTest {
    @Test fun revisitingTheSameAcousticKeyCannotOverrideTheCurrentGrant(){
        val record=JSONObject()
        NexusVoicePhrases.checkPublication(record,512,512,null)
        check(runCatching{NexusVoicePhrases.checkPublication(record,512,511,null)}.isFailure)
        check(runCatching{NexusVoicePhrases.checkPublication(record,512,512,"hello")}.isFailure)
        record.put("listeningReference","hello")
        NexusVoicePhrases.checkPublication(record,512,512,"hello")
        check(runCatching{NexusVoicePhrases.checkPublication(record,512,512,null)}.isFailure)
        check(runCatching{NexusVoicePhrases.checkPublication(record,512,512,"other")}.isFailure)
    }

    @Test fun retakeIdentityRejoinsBothSourcesAndRejectsChangedOrUnrelatedSpeech(){
        val origin=JSONObject().put("base","a".repeat(64)).put("replacement","b".repeat(64))
            .put("basePhrase",1).put("replacementPhrase",2).put("deltaFrames",-10)
        val producer="c".repeat(64)
        val revision="d".repeat(64)
        val work=NexusCorpusProtocol.digest(JSONObject().put("schema","nexus.voice-local-retake/1").put("origin",origin)
            .put("project","solo").put("revision",revision).put("executable",producer))
        val row=JSONObject().put("schema","nexus.vocal-phrases/1").put("revision",revision).put("executable",producer)
            .put("productionProject","solo").put("audioWork",work).put("scriptDigest",NexusCorpusProtocol.digest(origin))
            .put("frames",316).put("phrases",org.json.JSONArray().put(JSONObject()))
        check(!NexusVoiceRetake.bound(row,producer,revision,"solo"))
        row.put("nativeRetakeSources",origin)
        check(NexusVoiceRetake.bound(row,producer,revision,"solo"))
        check(runCatching{NexusVoiceRetake.bound(row,producer,revision,"other")}.isFailure)
        row.put("listeningReference","previous words")
        check(runCatching{NexusVoiceRetake.bound(row,producer,revision,"solo")}.isFailure)
        row.remove("listeningReference")
        origin.put("replacementPhrase",3)
        row.put("scriptDigest",NexusCorpusProtocol.digest(origin))
        check(runCatching{NexusVoiceRetake.bound(row,producer,revision,"solo")}.isFailure)
    }
}
