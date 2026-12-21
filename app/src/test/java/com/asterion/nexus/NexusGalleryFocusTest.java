package com.asterion.nexus;

import org.junit.Test;
import static org.junit.Assert.*;

public class NexusGalleryFocusTest {
    private static final String ORIGINAL = "1".repeat(64);
    private static final String CHANGED = "2".repeat(64);
    private static final NexusGalleryFocus.Frame PORTRAIT = new NexusGalleryFocus.Frame(300, 450, 300, 550, 0, 0);
    private static final NexusGalleryFocus.Frame LANDSCAPE = new NexusGalleryFocus.Frame(600, 400, 500, 300, -20, 0);

    @Test public void normalizedOriginalFocalPointSurvivesBothAxes() {
        var anchor = NexusGalleryFocus.capture(ORIGINAL, PORTRAIT, 3f, -90, 135);
        assertEquals(.1f, anchor.x(), .0001f);
        assertEquals(-.1f, anchor.y(), .0001f);
        var landscape = NexusGalleryFocus.restore(anchor, ORIGINAL, LANDSCAPE, 8);
        assertEquals(3f, landscape.zoom(), .0001f);
        assertEquals(-200f, landscape.x(), .001f);
        assertEquals(120f, landscape.y(), .001f);
        var back = NexusGalleryFocus.restore(
            NexusGalleryFocus.capture(ORIGINAL, LANDSCAPE, landscape.zoom(), landscape.x(), landscape.y()),
            ORIGINAL, PORTRAIT, 8);
        assertEquals(-90f, back.x(), .001f);
        assertEquals(135f, back.y(), .001f);
    }

    @Test public void clippedVisibleBandUsesItsOwnPhysicalCenterAndClamp() {
        var anchor = new NexusGalleryFocus.Anchor(ORIGINAL, 9f, .48f, -.4f);
        var slice = new NexusGalleryFocus.Frame(200, 300, 350, 220, 30, -40);
        var placed = NexusGalleryFocus.restore(anchor, ORIGINAL, slice, 2f);
        assertEquals(2f, placed.zoom(), .001f);
        assertEquals(5f, placed.x(), .001f);
        assertEquals(150f, placed.y(), .001f);
        var rtl = new NexusGalleryFocus.Frame(200, 300, 350, 220, -30, -40);
        assertEquals(-55f, NexusGalleryFocus.restore(anchor, ORIGINAL, rtl, 2f).x(), .001f);
    }

    @Test public void exactRevisionFitResetAndInvalidGeometryAreFailClosed() {
        var anchor = NexusGalleryFocus.capture(ORIGINAL, PORTRAIT, 3f, 20, 20);
        assertNull(NexusGalleryFocus.restore(anchor, CHANGED, LANDSCAPE, 8));
        assertNull(NexusGalleryFocus.restore(anchor, ORIGINAL, LANDSCAPE, 1));
        assertNull(NexusGalleryFocus.restore(anchor, ORIGINAL, LANDSCAPE, Float.NaN));
        assertNull(NexusGalleryFocus.capture(ORIGINAL, PORTRAIT, 1f, 20, 20));
        assertNull(NexusGalleryFocus.capture("invalid", PORTRAIT, 3f, 1, 1));
        assertNull(NexusGalleryFocus.capture(ORIGINAL, PORTRAIT, 3f, Float.POSITIVE_INFINITY, 1));
        assertNull(NexusGalleryFocus.restore(anchor, ORIGINAL,
            new NexusGalleryFocus.Frame(0, 400, 500, 300, 0, 0), 8));
    }
}
