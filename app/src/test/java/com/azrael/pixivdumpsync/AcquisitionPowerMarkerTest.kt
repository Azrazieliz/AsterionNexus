package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class AcquisitionPowerMarkerTest {
    @get:Rule val folder=TemporaryFolder()

    @Test fun explicitResumeIsSeenByAnIndependentReaderWithoutReissuingPermissions(){
        val privateDirectory=folder.newFolder()
        val main=AcquisitionPowerMarker(privateDirectory)
        val worker=AcquisitionPowerMarker(privateDirectory)
        assertFalse(requireNotNull(worker.read{false}).enabled)
        assertFalse(main.file.exists())
        val first=main.store(true)
        assertEquals(first,worker.read{error("The legacy switch is no longer consulted")})
        val pause=worker.store(false)
        assertEquals(pause,main.read{true})
        val resume=main.store(true)
        assertNotEquals(first,resume)
        assertEquals(resume,worker.read{false})
        assertFalse(worker.ifCurrent(pause){fail("A stale pause cannot cancel the resumed wake")})
        assertFalse(main.ifCurrent(first){fail("An earlier ON cannot stand for this session")})
        var approved=0
        assertTrue(worker.ifCurrent(resume){approved++})
        assertEquals(1,approved)
    }

    @Test fun positivelyPausedResumeKeepsTheSameGenerationAcrossRepeatedOn(){
        val directory=folder.newFolder()
        val main=AcquisitionPowerMarker(directory)
        val receiver=AcquisitionPowerMarker(directory)
        val first=main.resume{false}
        assertTrue(first.changed)
        assertTrue(first.wasPaused)
        assertTrue(first.stamp.enabled)
        assertNotNull(first.stamp.generation)
        val repeated=receiver.resume{error("Do not re-read legacy after a durable state exists")}
        assertFalse(repeated.changed)
        assertFalse(repeated.wasPaused)
        assertEquals(first.stamp,repeated.stamp)
        assertEquals(first.stamp,receiver.read{true})

        receiver.store(false)
        val next=main.resume{true}
        assertTrue(next.changed&&next.wasPaused)
        assertNotEquals(first.stamp,next.stamp)
        assertFalse(receiver.ifCurrent(first.stamp){fail("The preceding ON intent is stale")})
    }

    @Test fun alreadyOnOrUnreadableCannotVouchForAPreviousPause(){
        val marker=AcquisitionPowerMarker(folder.newFolder())
        val already=marker.resume{true}
        assertFalse(already.changed||already.wasPaused)
        assertFalse(marker.file.exists())
        marker.file.writeBytes(byteArrayOf(2))
        val recovery=marker.resume{false}
        assertTrue(recovery.changed)
        assertTrue(recovery.stamp.enabled)
        assertFalse(recovery.wasPaused)
    }

    @Test fun corruptOrUnavailableMarkerNeverFallsBackToDefaultOn(){
        val directory=folder.newFolder()
        val state=AcquisitionPowerMarker(directory)
        state.file.writeBytes(ByteArray(17){if(it==0)2.toByte() else 0.toByte()})
        assertNull(state.read{true})
        state.file.writeBytes(byteArrayOf(1))
        assertNull(state.read{true})
        assertTrue(state.file.delete())
        assertTrue(directory.delete())
        assertNull(state.read{true})
    }
}
