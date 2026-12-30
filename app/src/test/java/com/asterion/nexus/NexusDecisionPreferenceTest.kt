package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusDecisionPreferenceTest {
    @Test fun genuineOwnerNeutralOverridesEvenHighPrediction(){
        val known=NexusDecisionPreference.recommendation(0,100,1.0,false,false,false,0)
        val unknown=NexusDecisionPreference.recommendation(null,null,null,false,false,false,0)
        assertEquals(known.priority,unknown.priority)
        assertTrue(known.reason.startsWith("Your own judgment"))
        assertTrue(unknown.reason.startsWith("Exploration"))
    }
    @Test fun contextualSelectionCannotBecomeNumericAppreciationOrVetoExplicitSearch(){
        val unknown=NexusDecisionPreference.recommendation(null,null,null,false,false,false,0)
        val dislike=NexusDecisionPreference.recommendation(-100,100,1.0,true,true,true,100)
        val contextual=NexusDecisionPreference.recommendation(null,null,null,true,true,true,100)
        assertTrue(dislike.priority>0);assertTrue(dislike.priority<unknown.priority)
        assertTrue(contextual.priority>unknown.priority)
        assertTrue(contextual.reason.contains("appreciation not yet established"))
    }
    @Test fun calibratedUncertaintyChangesRankingButDoesNotRewritePrediction(){
        val weak=NexusDecisionPreference.recommendation(null,80,0.1,false,false,false,0)
        val strong=NexusDecisionPreference.recommendation(null,20,1.0,false,false,false,0)
        assertTrue(strong.priority>weak.priority)
        assertEquals(-10.0,NexusDecisionPreference.referenceOrder(-10,90,1.0),0.0)
        assertEquals(0.0,NexusDecisionPreference.referenceOrder(null,100,0.0),0.0)
    }
}
