package com.asterion.nexus;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.UUID;

/** Intake-only fixtures, not provider, media or physical qualification. */
public class ComicPrivateAdoptionTest {
    @Test public void exactCandidateReopensAfterMoveBeforeRegistration()throws Exception{
        File base=Files.createTempDirectory("comic-adoption").toFile();
        File store=new File(base,"library");
        String request="comic-selection:"+UUID.randomUUID();
        File candidate=NexusOriginalStore.comicCandidate(base,request);
        String payload="neutral private archive candidate";
        byte[] bytes=payload.getBytes(StandardCharsets.UTF_8);
        Files.write(candidate.toPath(),bytes);
        String sha=NexusOriginalStore.sourceKey(payload);
        NexusOriginalStore.VerifiedFile first=NexusOriginalStore.adoptComic(store,base,request,bytes.length,sha,()->false);
        assertTrue(first.created);
        assertFalse(candidate.exists());
        assertArrayEquals(bytes,Files.readAllBytes(first.file.toPath()));
        NexusOriginalStore.VerifiedFile resumed=NexusOriginalStore.adoptComic(store,base,request,bytes.length,sha,()->false);
        assertEquals(first.file,resumed.file);
        assertFalse(resumed.created);
        Files.write(first.file.toPath(),new byte[bytes.length]);
        assertThrows(IOException.class,()->NexusOriginalStore.adoptComic(store,base,request,bytes.length,sha,()->false));
    }
    @Test public void nonOwnerPathsAndCancellationLeaveSourceAlone()throws Exception{
        File base=Files.createTempDirectory("comic-admission").toFile();
        File store=new File(base,"library");
        String request="comic-selection:"+UUID.randomUUID();
        File candidate=NexusOriginalStore.comicCandidate(base,request);
        Files.write(candidate.toPath(),new byte[]{1,2,3});
        assertThrows(IOException.class,()->NexusOriginalStore.comicCandidate(base,"../../unrelated.cbz"));
        assertThrows(IOException.class,()->NexusOriginalStore.adoptComic(store,base,request,3,"a".repeat(64),()->true));
        assertThrows(IOException.class,()->NexusOriginalStore.adoptComic(store,base,request,3,"a".repeat(64),()->false));
        assertArrayEquals(new byte[]{1,2,3},Files.readAllBytes(candidate.toPath()));
    }
}
