package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusAnimationEditorialTest{
    private val asset=NexusIntegratedResults.Saved("sample","E04","take","image/apng","output-0.apng",128,
        "a".repeat(64),0)
    private val take=NexusAnimationEditorial.Take(asset,listOf(
        NexusAnimationEditorial.Cut("opening",24),NexusAnimationEditorial.Cut("close",36)),"b".repeat(64),true)

    @Test fun anUnverifiedOrDifferentCutCannotCompleteReview(){
        val blank=NexusAnimationEditorial.Status(emptyMap(),false)
        val view=NexusAnimationEditorial.View(0,24,24,asset.sha,true)
        val first=NexusAnimationEditorial.transition(take,blank,0,view,NexusAnimationEditorial.Action.ACCEPT_CUT)
        assertThrows(IllegalArgumentException::class.java){
            NexusAnimationEditorial.transition(take,first,1,view,NexusAnimationEditorial.Action.ACCEPT_CUT)
        }
        assertThrows(IllegalArgumentException::class.java){
            NexusAnimationEditorial.transition(take,first,0,null,NexusAnimationEditorial.Action.ACCEPT_TAKE)
        }
        val observed=view.copy(shot=1,frames=36,displayed=35)
        val second=NexusAnimationEditorial.transition(take,first,1,observed,NexusAnimationEditorial.Action.ACCEPT_CUT)
        assertEquals(35,second.decisions[1]?.displayed)
        val accepted=NexusAnimationEditorial.transition(take,second,1,null,NexusAnimationEditorial.Action.ACCEPT_TAKE)
        assertTrue(accepted.accepted)
        val reopened=NexusAnimationEditorial.transition(take,accepted,1,null,NexusAnimationEditorial.Action.REOPEN_CUT)
        assertFalse(reopened.accepted)
        assertEquals(setOf(0),reopened.decisions.keys)
    }
}
