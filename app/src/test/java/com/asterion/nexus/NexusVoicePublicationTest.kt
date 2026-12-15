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
}
