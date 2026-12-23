package org.asterion.runtime;

import android.test.AndroidTestCase;
import org.json.JSONObject;

/** The native subset and full census results are distinct terminal states. */
public final class NativeCollectionCompletionTest extends AndroidTestCase {
    public void testOwnerApprovedRosterDoesNotClaimCompletePopulation()throws Exception{
        JSONObject subset=new JSONObject().put("status","active").put("approvedSubsetComplete",true).put("populationComplete",false);
        assertEquals(NativeCollection.Completion.APPROVED_SUBSET,NativeCollection.completion(subset));
        assertTrue(NativeCollection.completionReason(NativeCollection.completion(subset)).contains("owner-approved roster"));
        JSONObject full=new JSONObject().put("status","complete").put("approvedSubsetComplete",false).put("populationComplete",true);
        assertEquals(NativeCollection.Completion.POPULATION,NativeCollection.completion(full));
        assertFalse(NativeCollection.completionReason(NativeCollection.completion(full)).contains("owner-approved roster"));
    }
    public void testStatusAloneAndContradictoryFlagsDoNotEstablishCompletion()throws Exception{
        assertEquals(NativeCollection.Completion.NONE,NativeCollection.completion(new JSONObject().put("status","complete")));
        assertEquals(NativeCollection.Completion.NONE,NativeCollection.completion(
            new JSONObject().put("approvedSubsetComplete",true).put("populationComplete",true)));
    }
}
