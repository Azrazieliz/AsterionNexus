package org.asterion.runtime;

import android.test.AndroidTestCase;
import java.io.IOException;
import org.json.JSONObject;

/** Failure classification and retained child eligibility only; no provider calls. */
public final class PopulationTransportRecoveryTest extends AndroidTestCase {
    public void testOnlyActualSourceAvailabilityCanDefer()throws Exception{
        assertTrue(NexusResearch.sourceTransportCanBeDeferred(new IOException("E_UNAVAILABLE: exact original")));
        assertTrue(NexusResearch.sourceTransportCanBeDeferred(new IOException("web wrapper",new java.net.SocketTimeoutException())));
        assertFalse(NexusResearch.sourceTransportCanBeDeferred(new IOException("E_UNAVAILABLE: wrapper",new IOException("E_INTEGRITY: pin changed"))));
        assertFalse(NexusResearch.sourceTransportCanBeDeferred(new IOException("E_PENDING: wrapper",new org.json.JSONException("invalid reply"))));
        assertFalse(NexusResearch.sourceTransportCanBeDeferred(new IOException("E_CANCELLED: paused")));
    }
    public void testExactChildMustStillBeWaitingWithoutAnOwnerDecision()throws Exception{
        JSONObject state=new JSONObject().put("phase","awaiting-host").put("pending",new JSONObject().put("digest","exact"));
        assertTrue(NexusResearch.stillTransportBlocked(state));
        state.put("decisions",new JSONObject().put("candidate","exclude"));
        assertFalse(NexusResearch.stillTransportBlocked(state));
        state.put("phase","review").remove("decisions");
        assertFalse(NexusResearch.stillTransportBlocked(state));
    }
}
