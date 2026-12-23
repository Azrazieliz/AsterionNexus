package org.asterion.runtime;

import android.test.AndroidTestCase;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.Map;

/** UI scheduler source fixtures; no claim of native job execution. */
public final class NativeAcquisitionBatchTest extends AndroidTestCase {
    public void testLaunchRosterIsImmutableAndNoJobCanBeInjected() {
        ArrayList<String> original=new ArrayList<>(Arrays.asList("art-E01","writing-E07","motion-K06"));
        PackageView.AcquisitionBatchCursor cursor=new PackageView.AcquisitionBatchCursor(original);
        original.add("not-authorized");original.set(0,"different-E01");
        assertEquals(Arrays.asList("art-E01","writing-E07","motion-K06"),cursor.jobs);
        try{cursor.jobs.add("not-authorized");fail("Mutable launch roster");}
        catch(UnsupportedOperationException expected){}
        reject(Arrays.asList("art-E01","../other"));
        reject(Arrays.asList("art-E01","art-E01"));
        reject(Collections.<String>emptyList());
        reject(Collections.nCopies(17,"art-E01"));
    }
    public void testTwoJobsCannotShareAnInputRegistry() {
        Map<String,Object> sessions=new java.util.LinkedHashMap<>();
        Object art=new Object();
        sessions.put("art-E01",art);sessions.put("writing-E07",art);
        try{PackageView.AcquisitionBatchCursor.isolatedRoster(sessions);fail("Overlapping captures could retarget registry");}
        catch(IllegalArgumentException expected){}
        Object writing=new Object();sessions.put("writing-E07",writing);
        Map<String,Object> selected=PackageView.AcquisitionBatchCursor.isolatedRoster(sessions);
        sessions.clear();
        assertSame(art,selected.get("art-E01"));
        assertSame(writing,selected.get("writing-E07"));
    }
    private void reject(java.util.List<String> jobs){
        try{new PackageView.AcquisitionBatchCursor(jobs);fail("Invalid launch roster");}
        catch(IllegalArgumentException expected){}
    }
    public void testOneSlicePerReadyJobWithoutImplicitResumeOrFailureLoop() {
        PackageView.AcquisitionBatchCursor cursor=new PackageView.AcquisitionBatchCursor(
            Arrays.asList("art-E01","writing-E07","motion-K06","voice-E06"));
        Map<String,String> states=new HashMap<>();
        states.put("art-E01","active");states.put("writing-E07","paused");states.put("motion-K06","active");states.put("voice-E06","active");
        java.util.function.Predicate<String> eligible=id->PackageView.AcquisitionBatchCursor.eligible(states.get(id),"voice-E06".equals(id));
        assertEquals("art-E01",cursor.choose(eligible));assertEquals("motion-K06",cursor.choose(eligible));
        states.put("art-E01","complete");
        assertEquals("motion-K06",cursor.choose(eligible));
        states.put("motion-K06","rejected");
        assertNull(cursor.choose(eligible));
    }
}
