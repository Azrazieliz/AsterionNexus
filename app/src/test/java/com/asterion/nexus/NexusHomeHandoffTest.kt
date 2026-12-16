package com.asterion.nexus

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class NexusHomeHandoffTest {
    @Test fun cancellingWhileThePrivateQueueIsBeingSavedIgnoresItsLateResult()=runBlocking{
        val guard=NexusHomeHandoff()
        val waiting=CompletableDeferred<java.util.function.Consumer<Boolean>>()
        var delivered=false
        guard.prepare(this){
            awaitPlaybackDispatch{waiting.complete(it)}
            delivered=true
        }
        val callback=waiting.await()
        guard.cancel()
        callback.accept(true)
        kotlinx.coroutines.yield()
        assertFalse(delivered)
        assertFalse(awaitPlaybackDispatch{it.accept(false)})
        assertTrue(awaitPlaybackDispatch{it.accept(true)})
    }
    @Test fun changingFolderStopsPreparationAndRetiresThePlayerCallback()=runBlocking{
        val guard=NexusHomeHandoff()
        val started=CompletableDeferred<Any>()
        val stopped=CompletableDeferred<Unit>()
        guard.prepare(this){ticket->
            started.complete(ticket)
            try{awaitCancellation()}finally{stopped.complete(Unit)}
        }
        val first=started.await()
        val ready=CompletableDeferred<Any>()
        guard.prepare(this){ticket->ready.complete(ticket)}
        stopped.await()
        val second=ready.await()
        assertFalse(guard.accepts(first))
        assertTrue(guard.accepts(second))
        guard.cancel()
        assertFalse(guard.accepts(second))
    }
    @Test fun delayedQueueCannotReopenAfterLeavingAndReturningToHome(){
        val guard=NexusHomeHandoff()
        val tap=guard.begin()
        assertTrue(guard.accepts(tap))
        guard.cancel()
        assertFalse(guard.accepts(tap))
        val returned=guard.begin()
        assertFalse(guard.accepts(tap))
        assertTrue(guard.accepts(returned))
    }

    @Test fun laterSelectionSupersedesAnEarlierQueueWrite(){
        val guard=NexusHomeHandoff()
        val firstVideo=guard.begin()
        val book=guard.begin()
        assertFalse(guard.accepts(firstVideo))
        assertTrue(guard.accepts(book))
    }
}
