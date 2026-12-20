package com.asterion.nexus;

import org.junit.Test;
import static org.junit.Assert.*;

public class NexusGalleryScrollPriorityTest {
    @Test public void actualOwnerMovementWinsOverLatePageRestoration(){
        assertTrue(NexusGalleryScrollPriority.ownerMoved(true,-74f));
        assertTrue(NexusGalleryScrollPriority.ownerMoved(true,22f));
        assertFalse(NexusGalleryScrollPriority.mayRestore(true,false,false,false));
        assertFalse(NexusGalleryScrollPriority.mayRecord(true,true,true,true));
        assertTrue(NexusGalleryScrollPriority.mayRecord(true,true,false,false));
    }

    @Test public void pressAndPassiveMotionDoNotOverwriteAnUnloadedAnchor(){
        assertFalse(NexusGalleryScrollPriority.ownerMoved(true,0f));
        assertFalse(NexusGalleryScrollPriority.ownerMoved(false,-74f));
        assertFalse(NexusGalleryScrollPriority.ownerMoved(true,Float.NaN));
        assertFalse(NexusGalleryScrollPriority.mayRestore(false,true,false,false));
        assertFalse(NexusGalleryScrollPriority.mayRecord(false,true,false,false));
        assertTrue(NexusGalleryScrollPriority.mayRestore(false,false,false,false));
    }

    @Test public void measuredIdleViewportCanSaveAndPinchKeepsItsNormalReflow(){
        assertFalse(NexusGalleryScrollPriority.mayRecord(false,false,false,true));
        assertTrue(NexusGalleryScrollPriority.mayRecord(false,false,false,false));
        assertTrue(NexusGalleryScrollPriority.mayRestore(false,true,true,false));
        assertFalse(NexusGalleryScrollPriority.mayRestore(true,true,true,false));
    }
}
