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
    @Test fun aCarriedChangeKeepsIndependentTruthOutOfEveryControl(){
        val items=fields.toMutableList().also{it[5]="1:revise"}
        items+=listOf("flow = dry / mill = idle","flow = full / mill = turning","A quiet street / Across the valley")
        val record=NexusWritingReview.row(items,65536)
        val plan=record.getJSONObject("writing")
        val controls=plan.getJSONArray("carryDigests")
        assertEquals(2,controls.length())
        assertEquals(NexusCorpusProtocol.digest("Carry the reviewed change forward where it affects this section. "+
            "Keep unrelated wording and facts. Requested change: revise\nOriginal section direction: middle"),controls.getString(0))
        for(secret in listOf("turning","flow","Across the valley","Olive"))assertFalse(plan.toString().contains(secret))
        assertEquals(2,record.getJSONObject("writingTruth").getJSONArray("consequences").length())
        for((index,value) in listOf(1 to "Use flow=full",5 to "2:revise",6 to "fold = red",
            13 to "flow = dry / mill = moving",13 to "flow = full / lake = idle",14 to "Too short")){
            val bad=items.toMutableList().also{it[index]=value}
            assertTrue(runCatching{NexusWritingReview.row(bad,65536)}.isFailure)
        }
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
