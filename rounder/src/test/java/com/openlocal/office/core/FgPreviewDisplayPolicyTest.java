package com.openlocal.office.core;

import org.junit.Test;
import static org.junit.Assert.*;

public class FgPreviewDisplayPolicyTest {
    @Test public void actualGridPixelsUseBoundedSampleWhileFullPreviewIsUnchanged(){
        assertEquals(384,FgPreviewDisplayPolicy.edge(300,1920));
        assertEquals(4,FgPreviewDisplayPolicy.sample(1080,1920,384));
        assertEquals(4,FgPreviewDisplayPolicy.sample(1920,1080,384));
        assertEquals(2,FgPreviewDisplayPolicy.sample(1920,1080,768));
        assertEquals(1,FgPreviewDisplayPolicy.sample(1920,1080,0));
    }
    @Test public void noUpscalingAndNoExtraSampleForNaturalSmallImage(){
        assertEquals(1,FgPreviewDisplayPolicy.sample(240,320,640));
        assertEquals(1,FgPreviewDisplayPolicy.sample(1920,1080,1080));
        assertEquals(0,FgPreviewDisplayPolicy.edge(1919,1920));
        assertEquals(0,FgPreviewDisplayPolicy.edge(0,1920));
    }
}
