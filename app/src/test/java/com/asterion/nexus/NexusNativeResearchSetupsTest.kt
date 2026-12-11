package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusNativeResearchSetupsTest {
    private fun row(id:Char,updated:Long):JSONObject=JSONObject().put("id",id.toString().repeat(64))
        .put("kind","research").put("grantUri","content://owner/grant").put("grantPin","grant")
        .put("workingName","E09.asterion").put("namespace","E09").put("revision","revision")
        .put("keyUri","content://owner/key").put("researchHostKeyUri","content://owner/host")
        .put("dependencies",JSONArray().put("content://owner/dependency")).put("updated",updated)
    @Test fun equivalentOpeningsRetainNewestRepresentative(){
        val old=row('a',1).put("targetNamespace","first")
        val fresh=row('b',2).put("targetNamespace","second")
        assertEquals(listOf(fresh),NexusNativeResearchSetups.distinct(listOf(old,fresh)))
    }
    @Test fun differentAuthorityOrDependenciesAreNeverCollapsed(){
        val a=row('a',1)
        val b=row('b',2).put("researchHostKeyUri","content://owner/other")
        val c=row('c',3).put("dependencies",JSONArray())
        val d=row('d',4).put("researchCalibrationPin","different")
        assertEquals(4,NexusNativeResearchSetups.distinct(listOf(a,b,c,d)).size)
    }
    @Test fun invalidOrUnrelatedRowsAreNotSetupCandidates(){
        assertTrue(NexusNativeResearchSetups.distinct(listOf(row('a',1).put("kind","production"),
            row('b',2).put("keyUri",""),row('c',3).put("dependencies","invalid"))).isEmpty())
    }
}
