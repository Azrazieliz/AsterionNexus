package com.asterion.nexus;
import org.junit.Test;
import static org.junit.Assert.*;
public class NexusAsterionRouteTest {
    @Test public void allProfilesShareNativeRouting(){
        for(String name:new String[]{"x.asterion","book.ASTK","asset.asta","state.astmodel"}){
            assertTrue(NexusFileOpen.supportsAsterion("application/octet-stream",name));
            assertEquals(NexusFileOpen.ASTERION_MIME,NexusRegistry.canonicalComicMime(name,"application/octet-stream"));
        }
        assertFalse(NexusFileOpen.supportsAsterion("application/pdf","ordinary.pdf"));
        assertFalse(NexusFileOpen.supportsAsterion("application/octet-stream","x.aststate"));
        assertTrue(NexusFileOpen.supportsAsterion(NexusFileOpen.ASTERION_MIME,null));
    }
}
