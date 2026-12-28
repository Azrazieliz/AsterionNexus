package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadV11WatchPolicyTest {
    private val old=JSONObject().put("legacyMode",4).put("externalOnly",true).toString()
    @Test fun untouchedMigratedWatchesLoseAcquisitionAuthority(){
        assertEquals(NexusDownloadV11WatchPolicy.Repair.DISCOVERY,
            NexusDownloadV11WatchPolicy.repair("maintain","past+future",emptyList(),old,old))
        assertNotEquals("maintain",NexusDownloadV11WatchPolicy.ACTION)
    }
    @Test fun explicitMaintainActionSurvivesRepair(){
        val promoted=JSONObject(old).put("exceptions",org.json.JSONArray()).put("since",123L).toString()
        assertEquals(NexusDownloadV11WatchPolicy.Repair.NONE,
            NexusDownloadV11WatchPolicy.repair("maintain","future",listOf("alternate"),promoted,old))
    }
    @Test fun uncertainModifiedDefaultsRemainUnarmed(){
        val modified=JSONObject(old).put("unexpected","changed").toString()
        assertEquals(NexusDownloadV11WatchPolicy.Repair.HELD_DISCOVERY,
            NexusDownloadV11WatchPolicy.repair("maintain","past+future",emptyList(),modified,old))
        assertEquals(NexusDownloadV11WatchPolicy.Repair.NONE,
            NexusDownloadV11WatchPolicy.repair("discover","past+future",emptyList(),old,old))
    }
    @Test fun exactWatchResultsCannotBeConfusedWithOrdinaryQueries(){
        val key=NexusDownloadV11WatchPolicy.resultKey("search:abc")
        assertTrue(NexusDownloadV11WatchPolicy.isResultKey(key))
        assertFalse(NexusDownloadV11WatchPolicy.isResultKey("ordinary query"))
        assertNotEquals(key,NexusDownloadV11WatchPolicy.resultKey("search:def"))
    }
}
