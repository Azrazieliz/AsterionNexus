package org.asterion.runtime;

import android.test.AndroidTestCase;

/** Source fixtures for the actual Creator panel's single-slice scheduler. */
public final class CreatorRunControlTest extends AndroidTestCase {
    public void testPauseBeforeSettledAdvanceDoesNotStartANewSlice(){
        PackageView.CreatorRunControl run=new PackageView.CreatorRunControl();
        run.open(true);
        assertEquals("inspect",run.next(false));
        assertNull(run.next(false));
        assertTrue(run.settled("inspect",false));
        assertEquals("advance",run.next(false));
        run.pause();
        assertNull(run.next(false));
        assertTrue(run.settled("advance",false));
        assertNull(run.next(false));
        run.open(true); // Duplicate delivery to the same visible panel is not resume.
        assertNull(run.next(false));
        run.resume();
        assertEquals("inspect",run.next(false));
        assertTrue(run.settled("inspect",false));
        assertEquals("advance",run.next(false));
    }

    public void testConfirmedCancelSurvivesDismissAndFailedAdvance(){
        PackageView.CreatorRunControl run=new PackageView.CreatorRunControl();
        run.open(true);
        assertEquals("inspect",run.next(false));
        assertTrue(run.settled("inspect",false));
        assertEquals("advance",run.next(false));
        run.cancel();
        run.dismiss();
        assertTrue(run.outstanding());
        assertFalse(run.settled("inspect",false));
        assertNull(run.next(false));
        assertTrue(run.settled("advance",true));
        assertEquals("cancel",run.next(false));
        assertTrue(run.settled("cancel",false));
        assertNull(run.next(true));
        assertFalse(run.outstanding());
    }

    public void testTerminalCheckpointIsNotCancelledOrRestarted(){
        PackageView.CreatorRunControl run=new PackageView.CreatorRunControl();
        run.open(true);
        assertEquals("inspect",run.next(false));
        assertTrue(run.settled("inspect",false));
        assertEquals("advance",run.next(false));
        run.cancel();
        assertTrue(run.settled("advance",false));
        assertNull(run.next(true));
        assertFalse(run.outstanding());
        assertFalse(run.driving);
    }

    public void testClosingPreventsQueuedPreviewAndContinuation(){
        PackageView.CreatorRunControl run=new PackageView.CreatorRunControl();
        run.open(true);
        assertEquals("inspect",run.next(false));
        run.preview=true;
        run.dismiss();
        assertTrue(run.settled("inspect",false));
        assertNull(run.next(false));
        run.open(false);
        assertEquals("inspect",run.next(false));
        assertTrue(run.settled("inspect",false));
        assertNull(run.next(false));
    }
}
