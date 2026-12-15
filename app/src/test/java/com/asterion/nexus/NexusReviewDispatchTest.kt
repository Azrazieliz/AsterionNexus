package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusReviewDispatchTest {
    private val queue=NexusReviewDispatch
    private val profile="E04"
    private val trial="1".repeat(64)
    private val evidence="2".repeat(64)
    private val submitted=1800000000000L
    private val deadline=submitted+604800000L

    private fun grant(detached:Boolean=true)=JSONObject().apply{
        put("schema","nexus.phone-qualification/1")
        put("phase","reserved")
        put("remaining",132)
        if(detached){
            put("reviewProfile",profile)
            put("sealedRequest",JSONObject().put("candidate",trial).put("generation",evidence))
        }else{
            put("request",JSONObject().put("profile",profile).put("generation",evidence)
                .put("target",JSONObject().put("candidateSha256",trial)))
        }
    }

    @Test fun onlyUnacknowledgedEnqueuesAreRecovered(){
        for(detached in listOf(true,false)){
            val state=grant(detached)
            assertNull(queue.pending(state,profile,trial,submitted))
            val first=queue.prepare(state,profile,trial,null,submitted)
            val recovered=JSONObject(state.toString())
            assertEquals(first,queue.pending(recovered,profile,trial,submitted+1))
            assertNull(queue.pending(recovered,"E06",trial,submitted+1))
            assertNull(queue.pending(recovered,profile,evidence,submitted+1))
            recovered.remove("dispatchPending")
            assertNull(queue.pending(recovered,profile,trial,submitted+1))
            assertTrue(queue.authorized(recovered,profile,trial,first,submitted+1))
            recovered.put("phase","observing").put("remaining",51)
            val next=queue.prepare(recovered,profile,trial,first,deadline-1)
            assertNotEquals(next,first)
            assertEquals(submitted,recovered.getLong("queuedAt"))
            assertEquals(51,recovered.getInt("remaining"))
            assertEquals(next,queue.pending(recovered,profile,trial,deadline))
            assertFalse(queue.authorized(recovered,profile,trial,first,deadline))
            assertNull(queue.pending(recovered,profile,trial,deadline+1))
            assertTrue(runCatching{queue.prepare(recovered,profile,trial,next,deadline+1)}.isFailure)
            assertTrue(runCatching{queue.prepare(recovered,profile,trial,first,deadline-1)}.isFailure)
            queue.revoke(recovered)
            assertFalse(queue.authorized(recovered,profile,trial,next,deadline))
            assertFalse(recovered.has("scheduledReview"))
            assertFalse(recovered.has("dispatchPending"))
            assertEquals(51,recovered.getInt("remaining"))
        }
    }

    @Test fun noBackgroundStartFromReservationOrTerminalWork(){
        val state=grant()
        queue.prepare(state,profile,trial,null,submitted)
        for(phase in listOf("withdrawn","routed","delivered","restored","unknown"))
            assertNull(queue.pending(JSONObject(state.toString()).put("phase",phase),profile,trial,submitted))
        assertNull(queue.pending(state,profile,trial,submitted-1))
        assertNull(queue.pending(JSONObject(state.toString()).put("remaining",0),profile,trial,submitted))
        assertNull(queue.pending(JSONObject(state.toString()).put("scheduledReview",trial),profile,trial,submitted))
        val mismatch=JSONObject(state.toString()).put("request",grant(false).getJSONObject("request").put("generation",trial))
        assertNull(queue.pending(mismatch,profile,trial,submitted))
        state.put("reservedOnly",true)
        assertNull(queue.pending(state,profile,trial,submitted))
        assertTrue(runCatching{queue.prepare(state,profile,trial,null,submitted)}.isFailure)
    }
}
