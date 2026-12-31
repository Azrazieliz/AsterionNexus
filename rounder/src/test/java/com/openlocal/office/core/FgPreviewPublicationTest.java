package com.openlocal.office.core;

import org.junit.Test;
import java.io.File;
import java.io.IOException;
import java.nio.file.Files;
import java.util.concurrent.*;
import java.util.concurrent.locks.ReentrantLock;
import java.util.concurrent.atomic.AtomicBoolean;
import static org.junit.Assert.*;

public class FgPreviewPublicationTest {
    @Test public void coldSameShardReadCompletesWhileProducerStages()throws Exception{
        File directory=Files.createTempDirectory("preview-stage").toFile();
        File lockFile=new File(directory,"cache.lock");
        File ready=new File(directory,"already-ready");
        Files.write(ready.toPath(),"retained".getBytes(java.nio.charset.StandardCharsets.UTF_8));
        ReentrantLock lock=new ReentrantLock(true);
        CountDownLatch staging=new CountDownLatch(1),release=new CountDownLatch(1);
        AtomicBoolean cleaned=new AtomicBoolean();
        ExecutorService threads=Executors.newFixedThreadPool(2);
        try{
            Future<String> producer=threads.submit(()->FgPreviewPublication.stageAndCommit(lock,lockFile,()->{
                staging.countDown();
                if(!release.await(10,TimeUnit.SECONDS))throw new IOException("Stage cancelled");
                return (AutoCloseable)()->cleaned.set(true);
            },stage->{
                assertTrue(lock.isHeldByCurrentThread());return "published";
            }));
            assertTrue(staging.await(5,TimeUnit.SECONDS));
            Future<String> cold=threads.submit(()->FgPreviewPublication.locked(lock,lockFile,()->new String(Files.readAllBytes(ready.toPath()),java.nio.charset.StandardCharsets.UTF_8)));
            assertEquals("retained",cold.get(5,TimeUnit.SECONDS));
            assertFalse(producer.isDone());
            release.countDown();
            assertEquals("published",producer.get(5,TimeUnit.SECONDS));
            assertTrue(cleaned.get());
        }finally{
            release.countDown();threads.shutdownNow();
            ready.delete();lockFile.delete();directory.delete();
        }
    }
    @Test public void failedCommitCleansStageAndReleasesReadLock()throws Exception{
        File directory=Files.createTempDirectory("preview-stage-failure").toFile();
        File lockFile=new File(directory,"cache.lock");
        ReentrantLock lock=new ReentrantLock(true);
        AtomicBoolean cleaned=new AtomicBoolean();
        try{
            try{
                FgPreviewPublication.stageAndCommit(lock,lockFile,
                    ()->(AutoCloseable)()->cleaned.set(true),stage->{throw new IOException("No capacity");});
                fail("Commit should fail");
            }catch(IOException expected){assertEquals("No capacity",expected.getMessage());}
            assertTrue(cleaned.get());
            assertFalse(lock.isLocked());
            assertEquals("read",FgPreviewPublication.locked(lock,lockFile,()->"read"));
        }finally{lockFile.delete();directory.delete();}
    }
}
