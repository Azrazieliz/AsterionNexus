package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusDownloadPreferenceChoiceTest {
    private val choice=NexusDownloadPreferenceChoice
    @Test fun unknownAndZeroHaveDistinctConsequences(){
        assertEquals(NexusDownloadPreferenceChoice.Result.EXPLORE,choice.evaluate(NexusDownloadPreferenceChoice.Opportunity(null,100,100)))
        assertEquals(NexusDownloadPreferenceChoice.Result.DEFER,choice.evaluate(NexusDownloadPreferenceChoice.Opportunity(NexusDownloadPreferenceChoice.Value(0,1.0,true),100,100)))
    }
    @Test fun followCannotAuthorizeAnUnwantedRecording(){
        assertEquals(NexusDownloadPreferenceChoice.Result.DEFER,choice.evaluate(NexusDownloadPreferenceChoice.Opportunity(NexusDownloadPreferenceChoice.Value(-80,0.95),100,100,true)))
        assertEquals(NexusDownloadPreferenceChoice.Result.EXPLORE,choice.evaluate(NexusDownloadPreferenceChoice.Opportunity(null,100,100,true)))
        assertEquals(NexusDownloadPreferenceChoice.Result.DEFER,choice.evaluate(NexusDownloadPreferenceChoice.Opportunity(NexusDownloadPreferenceChoice.Value(0,1.0,true),100,100,true)))
        assertEquals(NexusDownloadPreferenceChoice.Result.ACQUIRE,choice.evaluate(NexusDownloadPreferenceChoice.Opportunity(NexusDownloadPreferenceChoice.Value(91,0.9),100,100,true)))
    }
    @Test fun acquisitionChoiceDependsOnConfidenceAndRelativeCost(){
        assertEquals(NexusDownloadPreferenceChoice.Result.EXPLORE,choice.evaluate(NexusDownloadPreferenceChoice.Opportunity(NexusDownloadPreferenceChoice.Value(50,0.2),100,100)))
        assertEquals(NexusDownloadPreferenceChoice.Result.ACQUIRE,choice.evaluate(NexusDownloadPreferenceChoice.Opportunity(NexusDownloadPreferenceChoice.Value(50,0.9),100,100)))
        assertEquals(NexusDownloadPreferenceChoice.Result.DEFER,choice.evaluate(NexusDownloadPreferenceChoice.Opportunity(NexusDownloadPreferenceChoice.Value(50,0.9),1000000000,100)))
    }
    @Test fun unfamiliarExplorationIsValueOfInformationNotAnOwnerRating(){
        val unknown=NexusDownloadPreferenceChoice.Opportunity(null,100,100)
        assertNotNull(choice.explorationValue(unknown,true))
        assertNull(choice.explorationValue(unknown,false))
        assertNull(choice.explorationValue(unknown.copy(memberBytes=null),true))
        assertNull(choice.explorationValue(unknown.copy(typicalBytes=null),true))
        assertNull(choice.explorationValue(unknown.copy(memberBytes=100000),true))
        assertNull(choice.explorationValue(unknown.copy(value=NexusDownloadPreferenceChoice.Value(0,1.0,true)),true))
        assertNull(choice.explorationValue(unknown.copy(value=NexusDownloadPreferenceChoice.Value(-80,0.95)),true))
        // An erroneous weak prior does not forbid an independently novel
        // affordable candidate; it still has to win the agent's selection.
        assertNotNull(choice.explorationValue(unknown.copy(value=NexusDownloadPreferenceChoice.Value(35,0.1)),true))
        assertNull(choice.explorationValue(unknown.copy(value=NexusDownloadPreferenceChoice.Value(90,0.95)),true))
        assertEquals(NexusDownloadPreferenceChoice.Result.EXPLORE,choice.evaluate(unknown))
    }
    @Test fun exploratoryAuthorityCannotOverrideReceivingModuleRules(){
        assertTrue(choice.moduleCanExplore("Books","original",4))
        assertTrue(choice.moduleCanExplore("Audio","original",1))
        assertFalse(choice.moduleCanExplore("Audio","original",8))
        assertFalse(choice.moduleCanExplore("Audio","audiobook",1))
        for(module in listOf("Games","Artworks","Cosplays","Torrents"))assertFalse(choice.moduleCanExplore(module,"original",1,"preference"))
        assertFalse(choice.moduleCanExplore("Selected custom","original",1,"selection"))
        assertTrue(choice.moduleCanExplore("Selective custom","original",1,"preference"))
    }
    @Test fun weakNegativeIsNotAnEstablishedTopic(){
        assertFalse(choice.establishedTopic(-0.2,0.8,4,0))
        assertFalse(choice.establishedTopic(-0.7,0.2,5,0))
        assertFalse(choice.establishedTopic(-0.7,0.9,1,0))
        assertFalse(choice.establishedTopic(-0.7,0.9,3,3))
        assertTrue(choice.establishedTopic(-0.7,0.9,4,1))
    }
    @Test fun missingReferenceRequiresAnActiveCurrentNeed(){
        val need=NexusDownloadPreferenceChoice.ReferenceNeed("project","r1","rear fastening","exact-work",true,true,false)
        assertTrue(choice.projectNeedsOriginal(need))
        assertFalse(choice.projectNeedsOriginal(need.copy(active=false)))
        assertFalse(choice.projectNeedsOriginal(need.copy(required=false)))
        assertFalse(choice.projectNeedsOriginal(need.copy(ownedAlternative=true)))
        assertFalse(choice.projectNeedsOriginal(need.copy(revision="")))
    }
    @Test fun explorationDiscoveryCompetesOnEvidenceNotAForcedRatio(){
        fun direction(key:String,signal:Double,pages:Long,mass:Double)=NexusDownloadPreferenceChoice.Direction(
            key,signal,NexusDownloadPreferenceChoice.DiscoveryHistory(pages,mass))
        val established=direction("positive",0.9,100,95.0)
        val unproductive=direction("exploration",0.2,100,0.0)
        repeat(5){assertEquals("positive",choice.chooseDirection(listOf(established,unproductive),200L+it)!!.key)}
        val promisingUnknown=direction("exploration",1.0,0,0.0)
        assertEquals("exploration",choice.chooseDirection(listOf(established,promisingUnknown),100)!!.key)
        val observation=promisingUnknown.history.observed(4,2)
        assertEquals(1L,observation.pages)
        assertEquals(0.5,observation.productiveMass,0.0)
        assertEquals(0.5,observation.observed(0,0).productiveMass,0.0)
    }
}
