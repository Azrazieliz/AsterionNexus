package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusAstraTrainingStateTest {
    @Test fun creativeSelectorOmitsAnalysisWithoutRemovingItsMachineRole(){
        assertEquals(listOf("E01","E02","E03","E04","E05","E06","E07","E09"),NexusTrainingPresentationPolicy.profiles)
        assertFalse(NexusTrainingPresentationPolicy.hasLibrary("E09"))
        assertTrue(NexusTrainingPresentationPolicy.hasLocal("E09"))
        for(profile in listOf("E01","E02","E05")){
            assertTrue(NexusTrainingPresentationPolicy.hasLocal(profile))
            assertTrue(NexusTrainingPresentationPolicy.hasLibrary(profile))
            assertFalse(NexusTrainingPresentationPolicy.localDefault(profile))
        }
    }
    @Test fun studyUsesExactLastCommittedSampleNotAnUnrelatedImage(){
        val hash="ab".repeat(32)
        val current=JSONObject().put("protocol","asterion.native-corpus-acquisition/1").put("sourceRevision","exact revision")
            .put("progress",JSONObject().put("step",42).put("last",JSONObject().put("step",42)
                .put("evidence",org.json.JSONArray(listOf(hash,hash,"unverified name")))))
        val pin=checkNotNull(NexusTrainingPresentationPolicy.studyPin(current))
        assertEquals(42L,pin.step)
        assertEquals(listOf(hash),pin.roots)
        current.getJSONObject("progress").getJSONObject("last").put("step",41)
        assertNull(NexusTrainingPresentationPolicy.studyPin(current))
        assertNull(NexusTrainingPresentationPolicy.studyPin(JSONObject().put("cover",hash)))
    }
    @Test fun onlyCommittedCorpusEvidenceBecomesProgress(){
        val receipt=JSONObject("""{"progress":{"coverage":{"schema":"asterion.committed-corpus-coverage/1","corpora":{
            "training":{"availableOccurrences":10,"distinctOccurrences":3,"consumedOccurrences":25},
            "other":{"availableOccurrences":8,"distinctOccurrences":5},
            "invalid":{"availableOccurrences":3,"distinctOccurrences":6}
        }}}}""")
        val verified=NexusTrainingPresentationPolicy.coverage(receipt)
        assertEquals(listOf("other","training"),verified.map{it.label})
        assertEquals(3L,verified.last().processed)
        assertEquals(10L,verified.last().total)
        assertEquals(.3f,verified.last().percent!!,.0001f)
        assertTrue(NexusTrainingPresentationPolicy.coverage(JSONObject("""{"processed":1000}""")).isEmpty())
    }
}
