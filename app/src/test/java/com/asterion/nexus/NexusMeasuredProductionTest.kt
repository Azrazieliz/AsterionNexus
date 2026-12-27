package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusMeasuredProductionTest {
    private fun contract(profile:String):JSONObject {
        val domain=requireNotNull(NexusMeasuredProduction.domain(profile))
        val cap=JSONObject().put("metrics",JSONArray().put(domain.metric))
            .put("exactChecks",JSONArray().put(domain.check))
            .put("conditions",JSONArray(domain.conditions))
        return JSONObject().put("profile",profile).put("activation","whole_revision")
            .put("capabilities",JSONObject().put(NexusJointActivation.operation(profile),cap))
    }

    @Test fun distinctMeasuredCompetenceSurvivesNewerNarrowBranchAndOnlyDirectCoverageSupersedes(){
        fun route(ch:Char,baseline:Char,conditions:List<String>,dependency:String="one"):NexusMeasuredProduction.Route{
            val pin=NexusPrivateReviewSource.Binding("integrated","owner","owner","E07",ch.toString().repeat(64),ch.toString().repeat(64),1)
            val cap=JSONObject().put("conditions",JSONArray(conditions)).put("exactChecks",JSONArray().put("actual-check"))
                .put("metrics",JSONArray().put("actual-metric"))
            val deps=JSONObject().put("K02",dependency)
            val contract=JSONObject().put("capabilities",JSONObject().put("produce/document",cap))
                .put("dependenciesBefore",deps).put("dependenciesAfter",deps)
            return NexusMeasuredProduction.Route(pin,"certificate", "general",null,
                coverage=NexusMeasuredProduction.coverage(contract),comparedBaseline=baseline.toString().repeat(64))
        }
        val rare=route('a','0',listOf("report","earlier-recall"))
        val narrow=route('b','a',listOf("report"))
        assertEquals(listOf(narrow,rare),NexusMeasuredProduction.retainedCombination(listOf(narrow,rare)))
        val covers=route('c','a',listOf("report","earlier-recall","revision"))
        assertEquals(listOf(covers),NexusMeasuredProduction.retainedCombination(listOf(covers,rare)))
        val different=route('d','a',listOf("report","earlier-recall"),"other")
        assertEquals(listOf(different,rare),NexusMeasuredProduction.retainedCombination(listOf(different,rare)))
        val successor=route('f','c',listOf("report","earlier-recall","revision","additional"))
        assertEquals(listOf(successor),NexusMeasuredProduction.retainedCombination(listOf(successor,covers,rare)))
        val notCompared=route('e','b',listOf("report","earlier-recall"))
        assertEquals(listOf(notCompared,rare),NexusMeasuredProduction.retainedCombination(listOf(notCompared,rare)))
    }
    @Test fun wholeRevisionIsNotTheSameAsUnrestrictedUse(){
        for(profile in listOf("E01","E02","E04","E05","E07","E08")){
            val c=contract(profile)
            assertTrue(NexusMeasuredProduction.restricted(profile,c))
            val op=c.getJSONObject("capabilities").getJSONObject(NexusJointActivation.operation(profile))
            op.getJSONArray("conditions").put("another")
            assertTrue(NexusMeasuredProduction.restricted(profile,c))
            op.getJSONArray("metrics").put("second-measure")
            assertTrue(NexusMeasuredProduction.restricted(profile,c))
            op.getJSONArray("exactChecks").put("other-control")
            assertFalse(NexusMeasuredProduction.restricted(profile,c))
        }
    }

    @Test fun aCameraContractMustNotAcquireDrawingAuthorityByReshapingItsConditions(){
        val c=contract("E04")
        assertFalse(NexusMeasuredProduction.drawnInterval(c))
        val cap=c.getJSONObject("capabilities").getJSONObject("produce/animation")
        cap.getJSONArray("conditions").put(NexusAnimationReview.BRACKET)
        assertFalse(NexusMeasuredProduction.drawnInterval(c))
        assertTrue(runCatching{NexusMeasuredProduction.restricted("E04",c)}.isFailure)
        cap.getJSONArray("exactChecks").put(NexusAnimationReview.CHECK)
        assertTrue(NexusMeasuredProduction.drawnInterval(c))
        assertTrue(NexusMeasuredProduction.restricted("E04",c))
        cap.getJSONArray("conditions").put("staged")
        assertFalse(NexusMeasuredProduction.drawnInterval(c))
        assertTrue(runCatching{NexusMeasuredProduction.restricted("E04",c)}.isFailure)
    }

    @Test fun carriedWritingRequiresAnIndependentlyCheckedThirdCondition(){
        val c=contract("E07")
        assertFalse(NexusMeasuredProduction.carriedWriting(c))
        val cap=c.getJSONObject("capabilities").getJSONObject("produce/document")
        cap.getJSONArray("conditions").put(NexusWritingConsequences.CONDITION)
        assertFalse(NexusMeasuredProduction.carriedWriting(c))
        assertTrue(runCatching{NexusMeasuredProduction.restricted("E07",c)}.isFailure)
        cap.getJSONArray("exactChecks").put(NexusWritingConsequences.CHECK)
        assertTrue(NexusMeasuredProduction.carriedWriting(c))
        assertTrue(NexusMeasuredProduction.restricted("E07",c))
        cap.getJSONArray("conditions").put("some-other-kind-of-writing")
        assertFalse(NexusMeasuredProduction.carriedWriting(c))
    }

    @Test fun openSetChecksRequireTheFullMeasuredMatrixAndNeverBroadenIdentityAuthority(){
        val c=contract("E08")
        assertFalse(NexusMeasuredProduction.openSetRoster(c))
        val cap=c.getJSONObject("capabilities").getJSONObject(NexusJointActivation.operation("E08"))
        cap.getJSONArray("conditions").put(NexusIdentificationReview.mixed)
        assertTrue(runCatching{NexusMeasuredProduction.restricted("E08",c)}.isFailure)
        cap.getJSONArray("conditions").put(NexusIdentificationReview.empty)
        cap.getJSONArray("exactChecks").put(NexusIdentificationReview.CHECK)
        assertFalse(NexusMeasuredProduction.openSetRoster(c))
        cap.getJSONArray("exactChecks").put(NexusProductionMatrix.CHECK)
        assertTrue(NexusMeasuredProduction.openSetRoster(c))
        assertTrue(NexusMeasuredProduction.restricted("E08",c))
        cap.getJSONArray("conditions").put("identification")
        assertTrue(runCatching{NexusMeasuredProduction.restricted("E08",c)}.isFailure)
    }

    @Test fun noBroadFallbackFromMissingOrSwappedConditions(){
        val c=contract("E01")
        assertTrue(runCatching{NexusMeasuredProduction.restricted("E02",c)}.isFailure)
        c.getJSONObject("capabilities").getJSONObject("produce/image").put("conditions",JSONArray().put("protected-edit"))
        assertTrue(runCatching{NexusMeasuredProduction.restricted("E01",c)}.isFailure)
        c.put("activation","scoped_components")
        assertTrue(runCatching{NexusMeasuredProduction.restricted("E01",c)}.isFailure)
    }
}
