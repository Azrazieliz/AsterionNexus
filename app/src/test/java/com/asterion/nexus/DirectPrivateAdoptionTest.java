package com.asterion.nexus;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;

/** Synthetic byte custody only. Video track verification happens in the
 * Android worker before the fresh handoff can be sealed. */
public class DirectPrivateAdoptionTest {
    private static final String URL="https://fixture.invalid/deep/clip.MP4?ticket=never-retain";
    private static final String BODY="neutral verified bytes";
    private static final String SHA=NexusOriginalStore.sourceKey(BODY);
    private final String origin="nexus-direct-job:"+UUID.randomUUID()+"\n"+URL;
    private final String scope=UUID.randomUUID().toString();

    private File stage(File base)throws IOException{
        File area=new File(new File(base,"direct-original-v1"),NexusOriginalStore.directStageKey(origin,URL,null));
        assertTrue(area.mkdirs());
        Files.write(new File(area,"native_original.mp4.origin").toPath(),
            NexusOriginalStore.sourceKey(URL).getBytes(StandardCharsets.US_ASCII));
        Files.write(new File(area,"selected-original.mp4.receipt").toPath(),
            (BODY.length()+"|"+SHA+"\n").getBytes(StandardCharsets.US_ASCII));
        Files.write(new File(area,"selected-original.mp4").toPath(),BODY.getBytes(StandardCharsets.US_ASCII));
        return area;
    }

    @Test public void resumeAfterMoveRequiresExactPlaybackAndDestinationProof()throws Exception{
        File base=Files.createTempDirectory("direct-adoption").toFile();
        File area=stage(base),store=new File(base,"library");
        assertNull(NexusOriginalStore.directVideo(base,origin,URL,scope,0,null));
        var video=NexusOriginalStore.directVideo(base,origin,URL,scope,BODY.length(),SHA);
        assertEquals("clip.MP4",video.name);
        assertEquals("video/mp4",video.mime);
        assertEquals(64,new File(area,"intake.ready").length());
        var first=NexusOriginalStore.adoptDirect(store,video,()->false);
        assertTrue(first.created);
        assertFalse(video.staged.exists());
        var saved=NexusOriginalStore.directVideo(base,origin,URL,scope,0,null);
        var recovered=NexusOriginalStore.adoptDirect(store,saved,()->false);
        assertEquals(first.file,recovered.file);
        assertFalse(recovered.created);
        assertTrue(NexusOriginalStore.matches(first.file,BODY.length(),SHA));
        assertThrows(IOException.class,()->NexusOriginalStore.directVideo(base,origin,URL,null,0,null));
        assertThrows(IOException.class,()->NexusOriginalStore.directVideo(base,origin,URL,UUID.randomUUID().toString(),0,null));
        assertThrows(IOException.class,()->NexusOriginalStore.directVideo(base,origin,URL+"2",scope,0,null));
        Files.write(first.file.toPath(),new byte[BODY.length()]);
        assertThrows(IOException.class,()->NexusOriginalStore.adoptDirect(store,saved,()->false));
    }

    @Test public void noCandidateOverwriteOnPauseOrPreExistingContent()throws Exception{
        File base=Files.createTempDirectory("direct-dedup").toFile();
        File area=stage(base),store=new File(base,"library");
        var video=NexusOriginalStore.directVideo(base,origin,URL,null,BODY.length(),SHA);
        assertThrows(IOException.class,()->NexusOriginalStore.adoptDirect(store,video,()->true));
        assertTrue(video.staged.isFile());
        var local=NexusOriginalStore.ingest(new ByteArrayInputStream(BODY.getBytes(StandardCharsets.US_ASCII)),
            store,BODY.length(),SHA);
        var hit=NexusOriginalStore.adoptDirect(store,video,()->false);
        assertFalse(hit.created);
        assertEquals(local.file,hit.file);
        assertTrue(video.staged.isFile());
        Files.write(new File(area,"intake.ready").toPath(),new byte[64]);
        assertThrows(IOException.class,()->NexusOriginalStore.directVideo(base,origin,URL,null,0,null));
        assertTrue(NexusOriginalStore.matches(local.file,BODY.length(),SHA));
    }
}
