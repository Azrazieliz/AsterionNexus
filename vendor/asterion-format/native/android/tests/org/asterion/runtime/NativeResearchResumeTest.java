package org.asterion.runtime;

import android.test.AndroidTestCase;
import java.util.Arrays;
import java.util.List;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;

/** Future Android navigation fixtures. Native research remains the authority. */
public final class NativeResearchResumeTest extends AndroidTestCase {
    private static final String ONE="1111111111111111111111111111111111111111111111111111111111111111";
    private static final String TWO="2222222222222222222222222222222222222222222222222222222222222222";
    private static final String PRODUCER="d5d88680-f42b-4a14-9d26-af401254ce92";

    public void testRecentlyOpenedIdsAreBoundedExactAndScopeIsolated()throws Exception{
        String first=ResearchRunPointers.scope(PRODUCER,ONE),other=ResearchRunPointers.scope(PRODUCER,TWO);
        String encoded=ResearchRunPointers.remember(null,other,"older-revision-only");
        for(int i=0;i<20;i++)encoded=ResearchRunPointers.remember(encoded,first,"research-"+i);
        List<String> expected=Arrays.asList("research-19","research-18","research-17","research-16",
            "research-15","research-14","research-13","research-12");
        assertEquals(expected,ResearchRunPointers.recent(encoded,first));
        assertEquals(Arrays.asList("older-revision-only"),ResearchRunPointers.recent(encoded,other));
        encoded=ResearchRunPointers.remember(encoded,first,"research-15");
        assertEquals("research-15",ResearchRunPointers.recent(encoded,first).get(0));
        assertEquals(ResearchRunPointers.MAX_PER_SCOPE,ResearchRunPointers.recent(encoded,first).size());
        for(int i=0;i<100;i++)encoded=ResearchRunPointers.remember(encoded,ResearchRunPointers.scope(UUID.randomUUID().toString(),ONE),"research-"+i);
        assertEquals(ResearchRunPointers.MAX_TOTAL,new JSONArray(encoded).length());
    }

    public void testPointerIsPersistedBeforeAnyNativeOperation()throws Exception{
        String isolated=ResearchRunPointers.scope(UUID.randomUUID().toString(),ONE);
        new ResearchRunPointers(getContext()).remember(isolated,"research-authenticated-on-reopen");
        ResearchRunPointers reopened=new ResearchRunPointers(getContext());
        assertEquals(Arrays.asList("research-authenticated-on-reopen"),reopened.recent(isolated));
        assertFalse(ResearchRunPointers.validRun("../other-job"));
        assertFalse(ResearchRunPointers.validRun("research-population-17"));
        assertTrue(ResearchRunPointers.recent("not valid JSON",isolated).isEmpty());
    }

    public void testOwnerChoiceCannotBeReboundToAnotherCheckpointOrDisplayedOriginal()throws Exception{
        JSONObject original=new JSONObject().put("run","run-a").put("sequence",7).put("proposalDigest",ONE);
        JSONObject altered=new JSONObject(original.toString());
        assertTrue(NativeResearchPane.sameCheckpoint(original,altered,5,5));
        assertFalse(NativeResearchPane.sameCheckpoint(original,altered,5,6));
        altered.put("run","run-b");
        assertFalse(NativeResearchPane.sameCheckpoint(original,altered,5,5));
        altered.put("run","run-a").put("proposalDigest",TWO);
        assertFalse(NativeResearchPane.sameCheckpoint(original,altered,5,5));
        altered.put("proposalDigest",ONE).put("sequence",8);
        assertFalse(NativeResearchPane.sameCheckpoint(original,altered,5,5));
    }

    public void testExpiredOriginalBlocksReviewEvenBeforeReplanIsFlagged()throws Exception{
        JSONObject observed=new JSONObject().put("phase","review").put("recoveryRequiresReplan",false)
            .put("sourceRecovery",new JSONArray().put(ONE));
        assertTrue(NativeResearchPane.pendingOriginalRecovery(observed));
        observed.put("sourceRecovery",new JSONArray());
        assertFalse(NativeResearchPane.pendingOriginalRecovery(observed));
    }

    public void testNativeReportMustStillMatchCurrentProducerAuthority()throws Exception{
        JSONObject scope=new JSONObject().put("protocol","asterion.research-view/1").put("available",true)
            .put("namespace",PRODUCER).put("revision",ONE);
        JSONObject report=new JSONObject().put("protocol","asterion.native-research/1").put("producer",PRODUCER)
            .put("producerRevision",ONE).put("run","research-authenticated-on-reopen").put("sequence",9);
        assertTrue(NativeResearchPane.matchesReport(report,scope));
        report.put("producerRevision",TWO);
        assertFalse(NativeResearchPane.matchesReport(report,scope));
        report.put("producerRevision",ONE);scope.put("available",false);
        assertFalse(NativeResearchPane.matchesReport(report,scope));
    }
}
