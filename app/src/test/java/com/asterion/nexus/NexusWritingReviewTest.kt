package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusWritingReviewTest {
    private val fields=listOf("family","ask","brief","middle / close","Red / Blue / Gold",
        "2:insert","Olive","protected wording","premise","plan","statement","unknown")

    @Test fun truthDoesNotBecomeTheProducerInstruction(){
        val row=NexusWritingReview.row(fields,65536)
        val plan=row.getJSONObject("writing")
        assertEquals(1,plan.getJSONObject("edit").getInt("index"))
        assertFalse(plan.toString().contains("Olive"))
        assertFalse(plan.toString().contains("protected wording"))
        assertEquals("Olive",row.getJSONObject("writingTruth").getString("added"))
        assertEquals(2,row.getInt("target"))
        assertTrue(NexusJointActivation.changesAllowed("E07"))
    }
    @Test fun aListOrOneFamilyCannotQualifyAndTheConclusionCannotBeReplaced(){
        for((index,value) in listOf(4 to "Red / RED / Gold",4 to "A / B",5 to "3:revise",
            6 to "RED",7 to "short",11 to "maybe")){
            val bad=fields.toMutableList().also{it[index]=value}
            assertTrue(runCatching{NexusWritingReview.row(bad,65536)}.isFailure)
        }
        val repeated=List(24){fields.joinToString("\t")}.joinToString("\n")
        assertTrue(runCatching{NexusWritingReview.originals(repeated,65536)}.isFailure)
    }
}
