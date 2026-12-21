package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusControlAnimationOrdinaryRunTest {
    private val hash="a".repeat(64)
    private val pin=NexusPrivateReviewSource.Binding("integrated",hash,"20000000-0000-4000-8000-000000000002",
        "E04","b".repeat(64),hash,2048L)
    private val take=E04Take(project="owner-project",name="Exact approved take",
        shots=listOf(E04Shot(instruction="Turn toward the light")),brief="c".repeat(64))

    @Test fun previousControlApprovalIsNotRetargetedToTheNextProducerOrAnotherTake(){
        val run=NexusControlAnimation.OrdinaryRun(pin,take,"opening-a")
        var reads=0
        fun verify(binding:NexusPrivateReviewSource.Binding,selected:E04Take){
            run.check(binding,selected){reads++;"opening-a"}
        }
        verify(pin,take)
        val next="d".repeat(64)
        for((binding,plan) in listOf(pin.copy(key=next,sha=next,revision="e".repeat(64)) to take,
            pin to take.copy(name="Another editing choice"))){
            try{verify(binding,plan);fail("Stale authority was used")}catch(_:IllegalArgumentException){}
        }
        assertEquals(1,reads)
    }

    @Test fun aChangedOpeningStopsBeforeAnyFurtherInvocationOrPublication(){
        val run=NexusControlAnimation.OrdinaryRun(pin,take,"opening-a")
        var opening="opening-a"
        var issued=0
        fun checkedWork(work:()->Unit){run.check(pin,take){opening};work()}
        checkedWork{issued++}
        opening="opening-b"
        try{checkedWork{issued++};fail("Retained a result after the producer changed")}
        catch(_:NexusIntegratedExecutables.OrdinaryEditionChanged){}
        assertEquals(1,issued)
        // Independent selection can restore the same accepted exact edition.
        opening="opening-a"
        checkedWork{issued++}
        assertEquals(2,issued)
    }
}
