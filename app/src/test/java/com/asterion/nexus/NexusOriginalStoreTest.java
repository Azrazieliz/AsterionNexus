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
    @Test public void galleryIntakeRecoversLinkedBytesWithoutAliasingAnyWritablePart() throws Exception {
        File root=Files.createTempDirectory("nexus-gallery-verified").toFile();
        try{
            File noBackup=new File(root,"no_backup"), library=new File(root,"nexus-library");
            String selection="8".repeat(64),sha=NexusOriginalStore.sourceKey("Verified album");
            byte[] data="Verified album".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            Path checkpoint=new File(noBackup,"nexus-gallery-transfer-v1/"+selection).toPath();
            Files.createDirectories(checkpoint);
            Path ready=checkpoint.resolve("verified-original");
            Files.write(ready,data);
            try{
                NexusOriginalStore.linkGallery(library,noBackup,selection,data.length,sha,()->true);
                fail("Paused handoff installed a file");
            }catch(java.util.concurrent.CancellationException expected){}
            assertFalse(new File(new File(library,"originals"),sha).exists());
            assertThrows(IOException.class,()->NexusOriginalStore.linkGallery(library,noBackup,selection,
                data.length,"a".repeat(64),()->false));
            NexusOriginalStore.VerifiedFile first=NexusOriginalStore.linkGallery(library,noBackup,selection,data.length,sha,()->false);
            assertNotNull(first);assertTrue(first.created);assertTrue(Files.isSameFile(first.file.toPath(),ready));
            NexusOriginalStore.VerifiedFile recovered=NexusOriginalStore.linkGallery(library,noBackup,selection,data.length,sha,()->false);
            assertNotNull(recovered);assertFalse(recovered.created);assertEquals(first.file,recovered.file);
            // A stale receipt is retired by unlinking the name, never
            // opening the final inode for a subsequent network write.
            Files.delete(ready);
            Files.write(checkpoint.resolve("original.part"),new byte[]{9,8,7});
            assertArrayEquals(data,Files.readAllBytes(first.file.toPath()));
            assertThrows(IOException.class,()->NexusOriginalStore.linkGallery(library,noBackup,selection,data.length,sha,()->false));
            assertThrows(IOException.class,()->NexusOriginalStore.galleryCandidate(noBackup,"../other"));
        }finally{
            try(java.util.stream.Stream<Path> files=Files.walk(root.toPath())){
                for(Path path:files.sorted(java.util.Comparator.reverseOrder()).toList())Files.deleteIfExists(path);
            }
        }
    }

    @Test public void galleryProofCannotBeReusedAcrossDestinationOrCategory(){
        String origin="a".repeat(64),account="12345678-9abc-def0-1234-56789abcdef0";
        String proof=NexusOriginalStore.galleryIntakeBinding(origin,"kyora",account,"/Art/Cosplay");
        assertNotEquals(proof,NexusOriginalStore.galleryIntakeBinding(origin,"images",account,"/Art/Cosplay"));
        assertNotEquals(proof,NexusOriginalStore.galleryIntakeBinding(origin,"kyora",account,"/Art/Other"));
        assertNotEquals(proof,NexusOriginalStore.galleryIntakeBinding("b".repeat(64),"kyora",account,"/Art/Cosplay"));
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

    @Test public void independentSourcesPrepareConcurrentlyBeforeAnyPublication() throws Exception {
        File root=Files.createTempDirectory("nexus-parallel-stage").toFile();
        java.util.concurrent.ExecutorService pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        java.util.concurrent.CountDownLatch both=new java.util.concurrent.CountDownLatch(2);
        java.util.concurrent.CountDownLatch admission=new java.util.concurrent.CountDownLatch(1);
        try{
            java.util.List<java.util.concurrent.Future<NexusOriginalStore.PreparedOriginal>> jobs=new java.util.ArrayList<>();
            for(byte seed:new byte[]{1,2})jobs.add(pool.submit(()->{
                InputStream source=new ByteArrayInputStream(new byte[]{seed,3,4}){
                    boolean waited;
                    @Override public synchronized int read(byte[] b,int off,int len){
                        if(!waited){
                            waited=true;both.countDown();
                            try{if(!admission.await(5,java.util.concurrent.TimeUnit.SECONDS))throw new AssertionError("Another original was serialized");}
                            catch(InterruptedException stopped){Thread.currentThread().interrupt();throw new AssertionError(stopped);}
                        }
                        return super.read(b,off,len);
                    }
                };
                return NexusOriginalStore.prepare(source,root,3,null,null);
            }));
            assertTrue(both.await(5,java.util.concurrent.TimeUnit.SECONDS));
            admission.countDown();
            try(NexusOriginalStore.PreparedOriginal a=jobs.get(0).get(5,java.util.concurrent.TimeUnit.SECONDS);
                NexusOriginalStore.PreparedOriginal b=jobs.get(1).get(5,java.util.concurrent.TimeUnit.SECONDS)){
                assertEquals(0,new File(root,"originals").list().length);
                NexusOriginalStore.VerifiedFile first=a.publish(),second=b.publish();
                assertNotEquals(first.sha256,second.sha256);
                assertTrue(NexusOriginalStore.matches(first.file,first.length,first.sha256));
                assertTrue(NexusOriginalStore.matches(second.file,second.length,second.sha256));
            }
        }finally{
            admission.countDown();pool.shutdownNow();
            try(java.util.stream.Stream<Path> files=Files.walk(root.toPath())){
                for(Path path:files.sorted(java.util.Comparator.reverseOrder()).toList())Files.deleteIfExists(path);
            }
        }
    }

    @Test public void concurrentSameContentAdoptionKeepsOneVerifiedOriginal() throws Exception {
        File root=Files.createTempDirectory("nexus-parallel-same-content").toFile();
        java.util.concurrent.ExecutorService pool=java.util.concurrent.Executors.newFixedThreadPool(2);
        try{
            byte[] source="independent repeated original".getBytes(java.nio.charset.StandardCharsets.UTF_8);
            java.util.concurrent.Callable<NexusOriginalStore.VerifiedFile> ingest=()->
                NexusOriginalStore.ingest(new ByteArrayInputStream(source),root,source.length,null);
            var one=pool.submit(ingest);var two=pool.submit(ingest);
            var first=one.get(5,java.util.concurrent.TimeUnit.SECONDS);
            var second=two.get(5,java.util.concurrent.TimeUnit.SECONDS);
            assertEquals(first.file,second.file);
            assertNotEquals(first.created,second.created);
            assertTrue(NexusOriginalStore.matches(first.file,first.length,first.sha256));
            assertEquals(1,new File(root,"originals").list().length);
        }finally{
            pool.shutdownNow();
            try(java.util.stream.Stream<Path> files=Files.walk(root.toPath())){
                for(Path path:files.sorted(java.util.Comparator.reverseOrder()).toList())Files.deleteIfExists(path);
            }
        }
    }
}
