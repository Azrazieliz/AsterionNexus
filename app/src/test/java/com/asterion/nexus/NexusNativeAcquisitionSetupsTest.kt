package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusNativeAcquisitionSetupsTest {
    private fun row(id:Char,updated:Long):JSONObject=JSONObject().put("id",id.toString().repeat(64))
        .put("kind","acquisition").put("grantUri","content://owner/grant").put("grantPin","grant")
        .put("workingName","E09.asterion").put("namespace","E09").put("revision","revision").put("job","job")
        .put("keyUri","content://owner/key").put("dependencies",JSONArray().put("content://owner/dep"))
        .put("state","paused").put("mode","advance").put("updated",updated)
    private fun creator(row:JSONObject)=row.put("kind","creator").put("creatorGrantUri","content://owner/creator")
        .put("creatorGrantPin","review").put("creatorKeyUri","content://owner/target").put("reviewerUri","content://owner/reviewer")
    @Test fun equivalentOpeningsUseNewest(){
        val recent=row('b',2)
        assertEquals(listOf(recent),NexusNativeAcquisitionSetups.distinct(listOf(row('a',1),recent)))
    }
    @Test fun distinctSignersEvidenceAndCreatorAuthorityRemainDistinct(){
        val a=row('a',1)
        val b=row('b',2).put("keyUri","content://owner/other")
        val c=creator(row('c',3))
        val d=creator(row('d',4)).put("reviewerUri","content://owner/other-reviewer")
        val e=row('e',5).put("grantPin","new-evidence")
        assertEquals(5,NexusNativeAcquisitionSetups.distinct(listOf(a,b,c,d,e)).size)
    }
    @Test fun incompleteAndCancelledRecordsCannotBeRestoredAsSetups(){
        assertTrue(NexusNativeAcquisitionSetups.distinct(listOf(row('a',1).put("state","cancelled"),
            creator(row('b',2)).put("reviewerUri",""),row('c',3).put("unreadable",true))).isEmpty())
    }
}
