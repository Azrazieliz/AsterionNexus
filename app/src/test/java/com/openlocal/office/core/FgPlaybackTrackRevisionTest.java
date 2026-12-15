package com.openlocal.office.core;

import org.junit.Test;
import static org.junit.Assert.*;

public class FgPlaybackTrackRevisionTest {
    @Test public void choicesSurviveExactReopenButNeverSelectForADifferentCloudOriginal() {
        String scope = "aaaaaaaa-aaaa-aaaa-aaaa-aaaaaaaaaaaa";
        String other = "bbbbbbbb-bbbb-bbbb-bbbb-bbbbbbbbbbbb";
        String path = "/Shows/episode.mkv";
        long clock = 1760000000000L;
        var selected = new FgCloudRevision.Selection(path, 42L, 4096L, clock);
        var unchanged = new FgCloudRevision.Selection(path, 42L, 4096L, clock);
        String key = FgPlaybackTracks.cloudSourceKey(scope, path, 4096L, selected);
        assertNotNull(key);
        assertFalse(key.contains(path));
        assertEquals(key, FgPlaybackTracks.cloudSourceKey(scope, path, 4096L, unchanged));
        assertNotEquals(key, FgPlaybackTracks.cloudSourceKey(other, path, 4096L, selected));
        assertNotEquals(key, FgPlaybackTracks.cloudSourceKey(scope, path, 4096L,
            new FgCloudRevision.Selection(path, 42L, 4096L, clock + 1000L)));
        assertNotEquals(key, FgPlaybackTracks.cloudSourceKey(scope, path, 4096L,
            new FgCloudRevision.Selection(path, 42L, 4096L, clock, "a".repeat(32))));
        assertNull(FgPlaybackTracks.cloudSourceKey(scope, path, 4096L, null));
        assertNull(FgPlaybackTracks.cloudSourceKey(scope, "/Different/episode.mkv", 4096L, selected));
        assertNull(FgPlaybackTracks.cloudSourceKey(scope, path, 4095L, selected));
    }
}
