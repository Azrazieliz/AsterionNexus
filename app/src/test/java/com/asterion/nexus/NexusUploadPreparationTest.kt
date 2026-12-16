package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusUploadPreparationTest{
    private val done=NexusUploadPreparation.Report(NexusUploadPreparation.End.COMPLETE,"Results")

    @Test fun rotationReattachesOnlyToItsOwnCurrentPreparation(){
        val session=NexusUploadPreparation()
        assertNull(session.begin())
        session.attach(false)
        val ticket=requireNotNull(session.begin())
        session.progress(ticket,"2 of 5")
        session.attach(true)
        assertSame(ticket,session.state.value?.ticket)
        assertEquals("2 of 5",session.state.value?.progress)
        assertNull(session.begin())
        val other=NexusUploadPreparation()
        other.attach(false)
        other.finish(ticket,done)
        assertNull(other.state.value)
        session.finish(ticket,done)
        val result=requireNotNull(session.state.value)
        session.attach(true)
        assertSame(done,session.state.value?.report)
        session.acknowledge(result)
        val next=requireNotNull(session.begin())
        session.acknowledge(result)
        session.stop(ticket)
        session.finish(ticket,done)
        assertSame(next,session.state.value?.ticket)
        assertFalse(next.stopped())
    }
    @Test fun processDeathCanOnlyRestoreAHistoricalWarning(){
        val session=NexusUploadPreparation()
        session.attach(true)
        val frame=requireNotNull(session.state.value)
        assertEquals(NexusUploadPreparation.End.RESTARTED,frame.report?.end)
        assertNull(session.begin())
        session.acknowledge(frame)
        session.attach(true)
        assertNull(session.state.value)
    }
    @Test fun explicitStopSurvivesRotationAndCannotBeUndoneByLateProgress(){
        val session=NexusUploadPreparation()
        session.attach(false)
        val ticket=requireNotNull(session.begin())
        session.stop(ticket)
        val stopping=session.state.value
        session.attach(true)
        session.progress(ticket,"Late")
        assertSame(stopping,session.state.value)
        assertTrue(ticket.stopped())
        val refusal=NexusUploadPreparation.Report(NexusUploadPreparation.End.ACCESS_CHANGED,"Reopen")
        session.finish(ticket,refusal)
        session.finish(ticket,done)
        assertSame(refusal,session.state.value?.report)
    }
}
