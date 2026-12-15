package com.asterion.nexus;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.*;
import java.nio.file.*;
import java.util.Random;

public class NexusOriginalStoreTest {
    @Test public void verifiedCopySurvivesRepeatAndRejectsTruncatedOrWrongBytes() throws Exception {
        File root=Files.createTempDirectory("nexus-original-test").toFile();
        byte[] source=new byte[131101];new Random(12).nextBytes(source);
        NexusOriginalStore.VerifiedFile one=NexusOriginalStore.ingest(
            new ByteArrayInputStream(source),root,source.length,null);
        assertTrue(NexusOriginalStore.matches(one.file,one.length,one.sha256));
        NexusOriginalStore.VerifiedFile two=NexusOriginalStore.ingest(
            new ByteArrayInputStream(source),root,source.length,one.sha256);
        assertEquals(one.file,two.file);
        try{
            NexusOriginalStore.ingest(new ByteArrayInputStream(source),root,source.length+1,null);
            fail("Truncated original was accepted");
        }catch(IOException expected){}
        try{
            NexusOriginalStore.ingest(new ByteArrayInputStream(source),root,source.length,"a".repeat(64));
            fail("Wrong selected original accepted");
        }catch(IOException expected){}
        assertEquals(0,new File(root,"staging").list().length);
    }
    @Test public void lateCleanupRevocationPreservesVerifiedOriginal() throws Exception {
        File root=Files.createTempDirectory("nexus-retain-test").toFile();
        byte[] bytes=new byte[]{9,2,3,7};
        NexusOriginalStore.VerifiedFile original=NexusOriginalStore.ingest(
            new ByteArrayInputStream(bytes),root,bytes.length,null);
        try{
            NexusOriginalStore.evictVerified(root,original.length,original.sha256,()->false);
            fail("Revoked cleanup removed an original");
        }catch(InterruptedIOException held){
            assertTrue(NexusOriginalStore.matches(original.file,original.length,original.sha256));
        }
    }
    @Test public void distinctContentNeverSharesIdentity() throws Exception {
        File root=Files.createTempDirectory("nexus-identity-test").toFile();
        NexusOriginalStore.VerifiedFile first=NexusOriginalStore.ingest(
            new ByteArrayInputStream(new byte[]{1,2,3}),root,3,null);
        NexusOriginalStore.VerifiedFile second=NexusOriginalStore.ingest(
            new ByteArrayInputStream(new byte[]{1,2,4}),root,3,null);
        assertNotEquals(first.sha256,second.sha256);
    }
    @Test public void cancelledIntakeLeavesNoOriginalOrPartialFile() throws Exception {
        File root=Files.createTempDirectory("nexus-cancelled-intake").toFile();
        try {
            Thread.currentThread().interrupt();
            NexusOriginalStore.ingest(new ByteArrayInputStream(new byte[]{1,2,3}),root,3,null);
            fail("Cancelled intake published an original");
        } catch(InterruptedIOException expected) {
            assertEquals(0,new File(root,"staging").list().length);
            assertEquals(0,new File(root,"originals").list().length);
        } finally {
            Thread.interrupted();
        }
    }
    @Test public void privateDraftRetryAfterMoveRejoinsTheExistingDigest() throws Exception {
        File root=Files.createTempDirectory("nexus-transfer").toFile().getCanonicalFile();
        File staged=new File(root,"edition.txt");
        byte[] bytes="review draft".getBytes(java.nio.charset.StandardCharsets.UTF_8);
        Files.write(staged.toPath(),bytes);
        String sha=NexusOriginalStore.sourceKey("review draft");
        NexusOriginalStore.VerifiedFile first=NexusOriginalStore.adoptDraft(root,staged,bytes.length,sha,()->false);
        assertTrue(first.created);
        assertFalse(staged.exists());
        // Simulate a restart before the Registry location was recorded.
        NexusOriginalStore.VerifiedFile second=NexusOriginalStore.adoptDraft(root,staged,bytes.length,sha,()->false);
        assertFalse(second.created);
        assertEquals(first.file,second.file);
        assertArrayEquals(bytes,Files.readAllBytes(second.file.toPath()));
        assertEquals(1,new File(root,"originals").list().length);
        // Never overwrite a present but changed digest, even if an intact
        // staged file becomes available again.
        Files.write(staged.toPath(),bytes);
        Files.write(second.file.toPath(),new byte[bytes.length]);
        try{
            NexusOriginalStore.adoptDraft(root,staged,bytes.length,sha,()->false);
            fail("Modified managed copy was replaced");
        }catch(IOException expected){}
        assertArrayEquals(new byte[bytes.length],Files.readAllBytes(second.file.toPath()));
        assertArrayEquals(bytes,Files.readAllBytes(staged.toPath()));
    }
    @Test public void pausedOrChangedDraftIsNotAdopted() throws Exception {
        File root=Files.createTempDirectory("nexus-pause-transfer").toFile().getCanonicalFile();
        File staged=new File(root,"edition.cbz");
        Files.write(staged.toPath(),new byte[]{1,2,3});
        String sha=NexusOriginalStore.sourceKey("abc");
        try{
            NexusOriginalStore.adoptDraft(root,staged,3,sha,()->true);
            fail("Paused handoff was accepted");
        }catch(InterruptedIOException expected){}
        try{
            NexusOriginalStore.adoptDraft(root,staged,3,sha,()->false);
            fail("Same-size mutation was accepted");
        }catch(IOException expected){}
        assertTrue(staged.isFile());
        assertFalse(new File(new File(root,"originals"),sha).exists());
    }
}
