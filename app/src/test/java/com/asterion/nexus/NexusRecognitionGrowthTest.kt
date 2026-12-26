package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class NexusRecognitionGrowthTest {
    private fun actual(name:String):JSONObject {
        val root=listOf(File("src/main/assets/asterion"),File("app/src/main/assets/asterion")).first{it.isDirectory}
        return JSONObject(File(root,name).readText())
    }
    @Test fun exactLearnedConsumerAnchorsNotShapeGuesses(){
        val base=actual("recognition-graphs-v2.json")
        val roles=NexusRecognitionGrowth.roles(base)
        assertEquals(listOf("visual-grid-0","visual-grid-1","subject-identity-attributes","taxonomy-structure","identity-interpretation"),roles.map{it.id})
        assertEquals(listOf(1024L,256L,8L,8L,128L),roles.map{it.positions})
        assertEquals(listOf(4,4,4,3,3),roles.map{it.anchors.size})
        val query=roles.single{it.id=="subject-identity-attributes"}
        assertEquals("value/00000139",query.primary.edge)
        assertEquals(setOf("native-observation","native-conditioning","observation-correction"),query.mirrors.map{it.graph}.toSet())
        assertTrue(roles.last().causal);assertTrue(roles.dropLast(1).none{it.causal})
    }
    @Test fun sixHundredMillionActualParameterPlanAndSeparateResourceAccounting(){
        val role=NexusRecognitionGrowth.roles(actual("recognition-graphs-v2.json")).single{it.id=="subject-identity-attributes"}
        val estimate=NexusRecognitionGrowth.estimate(role,8192,10)
        val exact=16L+2L*16*8192+9L*(8192L*8192+8192)
        assertEquals(exact,estimate.newParameters);assertTrue(exact>600_000_000L)
        assertEquals(exact*4L,estimate.masterBytes);assertEquals(exact*16L,estimate.momentBytes)
        assertTrue(estimate.largestOperatorMasterMomentBytes<estimate.candidateAndRetainedBytes)
        val grant=NexusRecognitionGrowth.Grant(64L shl 30,4L shl 30,1_000_000_000_000L)
        assertTrue(estimate.fits(grant))
        val ownerTarget=NexusRecognitionGrowth.plan(role,8192,10,grant=grant,id="recognition-capacity")
        val branch=ownerTarget.getJSONObject("plan").getJSONArray("components").getJSONObject(0)
        assertTrue(branch.getBoolean("deepResidual"));assertTrue(branch.getBoolean("optionalSpecialist"));assertEquals(3,branch.getJSONArray("mirrors").length())
        assertEquals(exact,ownerTarget.getJSONObject("capacity").getLong("actualNewParameterEquation"))
        assertFalse(ownerTarget.getJSONObject("capacity").getBoolean("qualityVerified"))
        // A smaller host grant is reported rather than silently replacing
        // the intended architecture with a tiny mandatory intermediate.
        val narrow=NexusRecognitionGrowth.plan(role,8192,10,grant=NexusRecognitionGrowth.Grant(1L shl 30,128L shl 20,100_000),id="recognition-capacity")
        assertFalse(narrow.getJSONObject("capacity").getBoolean("fitsGivenEstimate"))
        assertEquals(exact,narrow.getJSONObject("capacity").getLong("actualNewParameterEquation"))
    }
}
