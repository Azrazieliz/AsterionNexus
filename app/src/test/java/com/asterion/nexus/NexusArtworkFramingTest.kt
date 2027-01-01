package com.asterion.nexus

import org.junit.Assert.*
import org.json.JSONObject
import org.json.JSONArray
import org.junit.Test

class NexusArtworkFramingTest {
    @Test fun exactThemeSelectionsDoNotOverwriteDifferentFilesOrVersions(){
        val selections=linkedMapOf(
            "theme-a" to NexusArtworkPlan.ThemeSelection("v2",mapOf("/shared/control" to 0.25),mapOf("/shared/option" to JSONObject.quote("actual"))),
            "theme-b" to NexusArtworkPlan.ThemeSelection("v1",mapOf("/shared/control" to -0.75))
        )
        val original=NexusArtworkPlan(themeSelections=selections)
        val wire=original.continuousWire()
        val reopened=NexusArtworkJobs.plan(wire)
        assertEquals(selections,reopened.themeSelections)
        assertEquals(NexusCorpusProtocol.canonical(wire),NexusCorpusProtocol.canonical(reopened.continuousWire()))
        assertFalse(NexusArtworkPlan().continuousWire().has("themeSelections"))
    }
    @Test fun fileDefinedThemeChoicesAndNumericControlsKeepExactTypes(){
        val version=JSONObject("""{
          "taskContext":{"mode":"near","lighting":true,"amount":2},
          "contextControls":[
             {"path":"/mode","options":[{"value":"near","label":"Near"},{"value":"far","label":"Far"}]},
             {"path":"/lighting"},
             {"path":"/amount","minimum":1,"maximum":4}
          ]
        }""")
        val actual=NexusArtworkKnowledge.scoreContext(version,mapOf("/amount" to 3.0),
            mapOf("/mode" to JSONObject.quote("far"),"/lighting" to "false"))
        assertEquals("far",actual.getString("mode"))
        assertFalse(actual.getBoolean("lighting"))
        assertEquals(3L,actual.getLong("amount"))
        assertEquals("near",version.getJSONObject("taskContext").getString("mode"))
        assertTrue(runCatching{NexusArtworkKnowledge.scoreContext(version,emptyMap(),mapOf("/mode" to JSONObject.quote("other")))}.isFailure)
        assertTrue(runCatching{NexusArtworkKnowledge.scoreContext(version,mapOf("/amount" to 7.0))}.isFailure)
    }
    @Test fun portraitAndWideLayoutsKeepOriginalPixelProportion(){
        val portrait=NexusArtworkFraming.candidates(512,512,1536,2048,true)
        assertEquals(NexusArtworkFraming.Crop(64,0,384,512),portrait.first())
        assertEquals(listOf(64,0,128),portrait.map{it.x})
        val landscape=NexusArtworkFraming.candidates(768,512,2560,1440,true)
        assertEquals(NexusArtworkFraming.Crop(0,40,768,432),landscape.first())
        assertEquals(listOf(40,0,80),landscape.map{it.y})
    }
    @Test fun sameRatioAndHistoricalJournalDoNotChangeGeometry(){
        assertEquals(listOf(NexusArtworkFraming.Crop(0,0,384,512)),NexusArtworkFraming.candidates(384,512,1536,2048,true))
        assertEquals(listOf(NexusArtworkFraming.Crop(0,0,512,512)),NexusArtworkFraming.candidates(512,512,1536,2048,false))
    }
    @Test fun actualCropNeverInterpolatesOrChangesSourceChannels(){
        val pixels=ByteArray(4*6*4){it.toByte()}
        val crop=NexusArtworkFraming.Crop(1,2,2,3)
        val expected=(2 until 5).flatMap{y->(4*(y*4+1) until 4*(y*4+3)).map{pixels[it]}}.toByteArray()
        assertArrayEquals(expected,crop.bytes(pixels,4,6))
    }
    @Test fun oldArtworkPlansStillReopenWithoutMutatingTheirRequestIdentity(){
        // Actual historical wire had no newer feature fields. Construct
        // that wire, not a new plan with today's later defaults enabled.
        val legacy=JSONObject().put("schema","nexus.artwork-five-phases/1").put("candidates",3)
            .put("steps",JSONObject.NULL).put("themeVersion",JSONObject.NULL).put("themeScores",JSONObject())
            .put("preference",JSONObject.NULL)
        assertEquals(NexusCorpusProtocol.canonical(legacy),NexusCorpusProtocol.canonical(NexusArtworkJobs.plan(legacy).wire()))
        assertEquals(1,NexusArtworkJobs.plan(legacy).candidates)
        val migratedCreation=NexusArtworkJobs.plan(legacy).continuousWire()
        assertEquals("continuous/1",migratedCreation.getString("creationProtocol"))
        assertFalse(migratedCreation.has("candidates"))
        assertNotEquals(NexusCorpusProtocol.digest(legacy),NexusCorpusProtocol.digest(migratedCreation))
        assertFalse(legacy.has("frameFit"))
        assertEquals("stretch/legacy",NexusArtworkJobs.plan(legacy).frameFit)
        assertFalse(NexusArtworkJobs.plan(legacy).subjectReconciliation)
        assertFalse(NexusArtworkJobs.plan(legacy).observeLatentPreference)
        assertFalse(NexusArtworkJobs.plan(legacy).globalContextFusion)
        assertFalse(NexusArtworkJobs.plan(legacy).overlapEvidence)
        assertFalse(NexusArtworkJobs.plan(legacy).textureCodecAlternative)
        assertFalse(NexusArtworkJobs.plan(legacy).sharedFoundationLattice)
        assertFalse(NexusArtworkJobs.plan(legacy).analyticFoundation)
        assertFalse(NexusArtworkJobs.plan(legacy).lateGlobalRefinement)
        assertFalse(NexusArtworkJobs.plan(legacy).transparentPointLight)
        assertFalse(NexusArtworkJobs.plan(legacy).transparentAreaLight)
        assertFalse(NexusArtworkJobs.plan(legacy).localPerspectiveGeometry)
        assertFalse(NexusArtworkJobs.plan(legacy).localOverlapSupport)
        assertFalse(NexusArtworkJobs.plan(legacy).sceneAxisLayout)
        assertFalse(NexusArtworkJobs.plan(legacy).physicalPackedResidual)
        assertFalse(NexusArtworkJobs.plan(legacy).physicalPlanarRefraction)
        assertFalse(NexusArtworkJobs.plan(legacy).physicalCharacterInstances)
        val current=NexusArtworkPlan().wire()
        assertEquals("aspect-native/1",NexusArtworkJobs.plan(current).frameFit)
        assertTrue(NexusArtworkJobs.plan(current).subjectReconciliation)
        assertTrue(NexusArtworkJobs.plan(current).observeLatentPreference)
        assertTrue(NexusArtworkJobs.plan(current).globalContextFusion)
        assertTrue(NexusArtworkJobs.plan(current).overlapEvidence)
        assertTrue(NexusArtworkJobs.plan(current).textureCodecAlternative)
        assertTrue(NexusArtworkJobs.plan(current).sharedFoundationLattice)
        assertTrue(NexusArtworkJobs.plan(current).analyticFoundation)
        assertTrue(NexusArtworkJobs.plan(current).lateGlobalRefinement)
        assertTrue(NexusArtworkJobs.plan(current).transparentPointLight)
        assertTrue(NexusArtworkJobs.plan(current).transparentAreaLight)
        assertTrue(NexusArtworkJobs.plan(current).localPerspectiveGeometry)
        assertTrue(NexusArtworkJobs.plan(current).localOverlapSupport)
        assertTrue(NexusArtworkJobs.plan(current).sceneAxisLayout)
        assertTrue(NexusArtworkJobs.plan(current).physicalPackedResidual)
        assertTrue(NexusArtworkJobs.plan(current).physicalPlanarRefraction)
        assertTrue(NexusArtworkJobs.plan(current).physicalCharacterInstances)
    }
    @Test fun noCharacterCanTradeItsIdentityForAnotherAndMissingEvidenceIsNotAGain(){
        fun review(a:Double,b:Double?=null,contrast:Double=0.1)=JSONObject()
            .put("errors",JSONObject().put("identity/subject-0/color",a).also{if(b!=null)it.put("identity/subject-1/color",b)})
            .put("saturationBoundary",0.0).put("ambiguous",JSONArray())
            .put("scales",JSONArray(listOf(contrast,contrast,contrast))).put("observedResolution",JSONArray(listOf(128,128)))
        val plan=NexusArtworkPlan();val before=review(0.7,0.3)
        assertTrue(plan.improvesObservedIdentity(before,review(0.4,0.3)))
        assertFalse(plan.improvesObservedIdentity(before,review(0.0,0.4)))
        assertFalse(plan.improvesObservedIdentity(before,review(0.0)))
        assertFalse(plan.improvesObservedIdentity(before,review(0.4,0.3,0.001)))
    }

}
