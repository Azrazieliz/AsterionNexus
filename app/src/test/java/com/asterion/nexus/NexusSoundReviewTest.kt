package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import org.json.JSONArray
import org.json.JSONObject

class NexusSoundReviewTest {
    @Test fun clockAndConditionAreChosenBeforeOpeningTheReference() {
        val plan=NexusSoundReview.plan("A / B|C / A","117x4x1")
        assertEquals("reprise",plan.condition)
        assertEquals(98462L,requireNotNull(plan.frames))
        assertEquals("development",NexusSoundReview.plan("A / B|C / D","120x4x1").condition)
        assertNull(NexusSoundReview.plan("A / B|C / D","window").frames)
    }

    @Test fun abbreviatedOrAmbiguousFormsCannotCoverTemporalConditions() {
        for(score in listOf("A","A/B/A","A/B|B/A","A/A|B/A","A/B|C/B","A/B|/A")){
            assertTrue(runCatching{NexusSoundReview.plan(score,"120x4x1")}.isFailure)
        }
        for(clock in listOf("120","120x4","0x4x1","120x0x1","120x4x1x2")){
            assertTrue(runCatching{NexusSoundReview.plan("A/B|C/A",clock)}.isFailure)
        }
    }

    @Test fun independentModesUseTheExactSameStudioClockWithoutChangingLegacyPriority() {
        val form=NexusReviewQuestionnaire("E05",true)
        assertEquals(9,form.variants.size)
        val modes=form.variants.filter{it!="Window"}.map { variant->
            val returnToOpening=variant.endsWith("reprise",ignoreCase=true)
            val score=if(returnToOpening)"A\nB | C\nA" else "A\nB | C\nD"
            val row=form.encode(variant,mapOf("family" to "independent","request" to "request","brief" to "brief",
                "score" to score,"bpm" to "137","beats" to "1","bars" to "4","after" to "recording.wav"))
            val plan=NexusSoundReview.plan(row[3],row[4])
            assertEquals(84088L,requireNotNull(plan.frames))
            assertEquals(row[4],NexusSoundReview.clock(plan.search,plan.memory,"137x1x4"))
            plan.condition
        }
        assertEquals(NexusSoundReview.extended,modes.toSet()+"window")
        for(bad in listOf("bars:120x4x1","search-bars:120x4x1","priority:120x4x2","search:window")){
            assertTrue(runCatching{NexusSoundReview.plan("A/B|C/A",bad)}.isFailure)
        }
    }

    @Test fun noPartialOrUnmatchedCertificateCanOpenTheNewControls() {
        val sound=NexusSoundReview
        val checks=listOf("protect-stereo-window-continuation-and-return",sound.CHECK,NexusProductionMatrix.CHECK)
        val cap=JSONObject().put("conditions",JSONArray(sound.extended.toList())).put("exactChecks",JSONArray(checks))
            .put("metrics",JSONArray().put("delivered-arrangement-path"))
        val contract=JSONObject().put("profile","E05").put("activation","whole_revision")
            .put("capabilities",JSONObject().put("produce/sound",cap))
        assertTrue(sound.fullArrangement(contract))
        for(condition in sound.extended){
            cap.put("conditions",JSONArray((sound.extended-condition).toList()))
            assertFalse(sound.fullArrangement(contract))
        }
        cap.put("conditions",JSONArray(sound.extended.toList()))
        for(check in checks){
            cap.put("exactChecks",JSONArray(checks-check))
            assertFalse(sound.fullArrangement(contract))
        }
    }
}
