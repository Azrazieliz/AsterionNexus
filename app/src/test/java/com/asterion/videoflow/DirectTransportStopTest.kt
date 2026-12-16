package com.asterion.videoflow

import java.util.concurrent.CancellationException
import org.junit.Assert.*
import org.junit.Test

class DirectTransportStopTest {
    @Test fun redirectDetachesAndLateReleaseCannotClearThisWorkersNextCall(){
        val pending=mutableListOf<()->Unit>()
        val aborted=mutableListOf<String>()
        val first=DirectTransportStop{pending.add(it)}
        val other=DirectTransportStop{pending.add(it)}
        val redirect=first.watch{aborted.add("redirect")}
        redirect.close()
        val body=first.watch{aborted.add("current")}
        val sibling=other.watch{aborted.add("sibling")}
        redirect.close()
        first.stop()
        first.stop()
        assertTrue(aborted.isEmpty())
        pending.single().invoke()
        assertEquals(listOf("current"),aborted)
        body.close()
        assertTrue(runCatching{first.watch{aborted.add("new")}}.exceptionOrNull() is CancellationException)
        sibling.close()
        other.stop()
        assertEquals(1,pending.size)
    }

    @Test fun bodyClosedBeforeDelayedStopIsNotDisconnectedAgain(){
        val pending=mutableListOf<()->Unit>()
        val worker=DirectTransportStop{pending.add(it)}
        var interrupted=false
        val lease=worker.watch{interrupted=true}
        assertTrue(runCatching{worker.watch{}}.exceptionOrNull() is IllegalStateException)
        worker.stop()
        lease.close()
        pending.single().invoke()
        assertFalse(interrupted)
    }
}
