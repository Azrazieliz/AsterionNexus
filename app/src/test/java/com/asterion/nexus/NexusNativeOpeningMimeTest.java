package com.asterion.nexus;

import org.junit.Test;
import static org.junit.Assert.*;

public final class NexusNativeOpeningMimeTest {
    @Test public void metadataIsNormalizedWithoutInventingAType(){
        assertEquals("image/png",NexusFileOpen.normalizedMime(" IMAGE/PNG; charset=binary "));
        assertNull(NexusFileOpen.normalizedMime("not a mime"));
        assertEquals("*/*",NexusFileOpen.normalizedMime("*/*"));
    }
    @Test public void genericSelectionUsesActualFileExtension(){
        assertEquals("application/pdf",NexusFileOpen.resolveMime("*/*","document.pdf"));
        assertEquals("application/vnd.comicbook-rar",NexusFileOpen.resolveMime("application/octet-stream","volume.cbr"));
        assertEquals("image/png",NexusFileOpen.resolveMime("image/*","artwork.png"));
    }
    @Test public void aFamilyHintCannotBeReplacedByUnrelatedExtension(){
        assertEquals("video/*",NexusFileOpen.resolveMime("video/*","unrelated.pdf"));
        assertEquals("application/pdf",NexusFileOpen.resolveMime("application/pdf","unrelated.png"));
    }
}
