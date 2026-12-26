package com.asterion.nexus;
import org.junit.Test;
import static org.junit.Assert.*;
public class NexusDerivativePolicyTest {
    @Test public void fitsLandscapeWithoutCropping(){
        NexusDerivativePolicy.Size s=NexusDerivativePolicy.fit(6000,4000,2048);
        assertEquals(2048,s.width);assertEquals(1365,s.height);
    }
    @Test public void preservesSmallOriginalDimensions(){
        NexusDerivativePolicy.Size s=NexusDerivativePolicy.fit(640,480,4096);
        assertEquals(640,s.width);assertEquals(480,s.height);
    }
    @Test public void boundsSquareAndExtremeAspect(){
        NexusDerivativePolicy.Size s=NexusDerivativePolicy.fit(40000,40000,8192);
        assertEquals(8192,s.width);assertEquals(8192,s.height);
        s=NexusDerivativePolicy.fit(1,100000,2048);
        assertEquals(1,s.width);assertEquals(2048,s.height);
    }
    @Test public void identitySeparatesOutputs(){
        String sha="a".repeat(64);
        assertNotEquals(NexusDerivativePolicy.identity(sha,"poster",2048,"png",100,0),
            NexusDerivativePolicy.identity(sha,"poster",2048,"png",100,1000000));
        assertNotEquals(NexusDerivativePolicy.identity(sha,"resize",2048,"png",100,0),
            NexusDerivativePolicy.identity(sha,"resize",1024,"png",100,0));
    }
    @Test(expected=IllegalArgumentException.class) public void rejectsInvalidOutput(){
        NexusDerivativePolicy.identity("a".repeat(64),"resize",0,"png",100,0);
    }
    @Test public void fullResolutionIsNotSilentlyReducedToLegacyCap(){
        NexusDerivativePolicy.Size s=NexusDerivativePolicy.fit(14000,9000,Integer.MAX_VALUE);
        assertEquals(14000,s.width);assertEquals(9000,s.height);
        NexusDerivativePolicy.admitWorkingMemory(8192,8192,2L<<30,128L<<20);
        try{NexusDerivativePolicy.admitWorkingMemory(8192,8192,256L<<20,128L<<20);fail("Expected actual memory pressure");}
        catch(IllegalArgumentException expected){assertTrue(expected.getMessage().contains("No smaller image"));}
    }
    @Test public void namesDoNotCarryPaths(){
        assertFalse(NexusDerivativePolicy.name("folder/a.jpg","resize","png").contains("/"));
        assertTrue(NexusDerivativePolicy.name("photo.jpg","resize","png").endsWith(".png"));
    }
}
