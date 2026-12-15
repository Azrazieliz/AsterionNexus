package com.openlocal.office.core;

import org.junit.Test;
import static org.junit.Assert.*;

public class FgAudioPortraitTest {
    @Test public void preservesActualMetadataAndRejectsControlDirections(){
        assertEquals("",FgAudioPortrait.clean(null));
        assertEquals("Duo 🎵",FgAudioPortrait.clean("   Duo 🎵  "));
        assertEquals("Part 2",FgAudioPortrait.clean("Part\n\u202e2"));
        assertEquals("x".repeat(511),FgAudioPortrait.clean("x".repeat(511)+"🎵 tail"));
    }
}
