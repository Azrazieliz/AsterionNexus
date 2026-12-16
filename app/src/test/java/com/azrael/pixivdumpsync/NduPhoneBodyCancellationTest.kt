package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class NduPhoneBodyCancellationTest {
    private val owner=NduPhoneBodyCancellation.Owner("one","content://library/bytes","request",9L)

    @Test fun onlyAnExactStopInterruptsTheCurrentBodyOnce(){
        val tasks=mutableListOf<Runnable>()
        val gate=NduPhoneBodyCancellation{tasks.add(it)}
        var calls=0
        val attempt=checkNotNull(gate.bind(owner){calls++})
        assertNull(gate.bind(owner.copy(authority=10L)){calls++})
        gate.revoke(owner.copy(account="two"))
        gate.revoke(owner.copy(uri="content://library/other"))
        gate.revoke(owner.copy(obligation="elsewhere"))
        gate.revoke(owner.copy(authority=8L))
        assertTrue(tasks.isEmpty())
        gate.revoke(owner)
        gate.powerOff()
        assertEquals(0,calls)
        tasks.single().run()
        assertEquals(1,calls)
        assertTrue(attempt.finish())
    }

    @Test fun delayedDisconnectCannotFollowAReplacementOrACompletedReply(){
        val tasks=mutableListOf<Runnable>()
        val gate=NduPhoneBodyCancellation{tasks.add(it)}
        var calls=0
        val prior=checkNotNull(gate.bind(owner){calls++})
        gate.powerOff()
        // The last flush returned before the asynchronous disconnect.
        // Its result still cannot become a part acknowledgement.
        assertTrue(prior.finish())
        val next=checkNotNull(gate.bind(owner.copy(authority=11L)){calls++})
        tasks.single().run()
        gate.revoke(owner)
        assertFalse(next.finish())
        gate.powerOff()
        assertEquals(1,tasks.size)
        assertEquals(0,calls)
    }
}
