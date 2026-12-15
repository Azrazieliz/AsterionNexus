package com.asterion.nexus;

import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import org.junit.Test;

public final class NexusBookWakeTest {
    @Test public void enqueueAfterLastDatabaseReadRearmsOnce(){
        NexusBookWake.State state=new NexusBookWake.State();
        Object owner=new Object();
        state.begin(owner);
        assertTrue(state.defer());
        assertTrue(state.defer());
        assertTrue(state.finish(owner,"outgoing",false,false));
        assertFalse(state.running());
        assertFalse(state.current("outgoing"));
        assertTrue(state.current("successor"));
        assertFalse(state.finish(owner,"outgoing",true,false));
    }
    @Test public void staleStopsCannotEraseNewerRequest(){
        NexusBookWake.State state=new NexusBookWake.State();
        Object old=new Object(),live=new Object();
        state.begin(old);
        state.begin(live);
        assertTrue(state.defer());
        state.stop(old);
        assertFalse(state.finish(old,"old",true,false));
        assertTrue(state.owns(live));
        assertTrue(state.finish(live,"live",false,false));
    }
    @Test public void failedWorkKeepsAndroidBackoffEvenIfAnotherBookArrived(){
        NexusBookWake.State state=new NexusBookWake.State();
        Object owner=new Object();
        state.begin(owner);
        assertTrue(state.defer());
        assertFalse(state.finish(owner,"retry",true,true));
        assertTrue(state.current("retry"));
        assertFalse(state.defer());
    }
    @Test public void legacyEmptyGenerationOnlyCountsUntilDrained(){
        NexusBookWake.State state=new NexusBookWake.State();
        Object owner=new Object();
        assertTrue(state.current(""));
        state.begin(owner);
        assertFalse(state.finish(owner,"",false,false));
        assertFalse(state.current(""));
        assertTrue(state.current("new"));
        state.begin(owner);
        assertTrue(state.finish(owner,"new",true,false));
    }
}
