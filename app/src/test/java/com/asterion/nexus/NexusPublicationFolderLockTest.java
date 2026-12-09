package com.asterion.nexus;

import org.junit.Test;
import org.junit.Rule;
import org.junit.rules.TemporaryFolder;
import static org.junit.Assert.*;
import java.util.concurrent.*;
import java.io.InterruptedIOException;
import java.util.concurrent.atomic.AtomicBoolean;

public class NexusPublicationFolderLockTest {
    @Rule public TemporaryFolder temp=new TemporaryFolder();
    @Test public void concurrentWriterCannotEnterSameFolderAndCancellationReleasesWait() throws Exception {
        ExecutorService pool=Executors.newFixedThreadPool(2);
        CountDownLatch entered=new CountDownLatch(1),release=new CountDownLatch(1);
        AtomicBoolean cancelled=new AtomicBoolean(false),secondEntered=new AtomicBoolean(false);
        try{
            Future<Integer> first=pool.submit(()->NexusPublicationLock.withFolderLock(temp.getRoot(),"account","/folder",()->false,()->{
                entered.countDown();
                try{if(!release.await(10,TimeUnit.SECONDS))throw new java.io.IOException("Test release timed out");}
                catch(InterruptedException e){Thread.currentThread().interrupt();throw new InterruptedIOException();}
                return 1;
            }));
            assertTrue(entered.await(5,TimeUnit.SECONDS));
            Future<Boolean> second=pool.submit(()->{
                try{NexusPublicationLock.withFolderLock(temp.getRoot(),"account","/folder/",cancelled::get,()->{secondEntered.set(true);return 2;});return false;}
                catch(InterruptedIOException expected){return true;}
            });
            cancelled.set(true);
            assertTrue(second.get(5,TimeUnit.SECONDS));
            assertFalse(secondEntered.get());
            release.countDown();
            assertEquals(Integer.valueOf(1),first.get(5,TimeUnit.SECONDS));
            assertEquals(Integer.valueOf(3),NexusPublicationLock.withFolderLock(temp.getRoot(),"account","/folder",()->false,()->3));
        }finally{release.countDown();pool.shutdownNow();}
    }
    @Test public void inverseFolderOrderDoesNotDeadlock() throws Exception {
        ExecutorService pool=Executors.newFixedThreadPool(2);
        CountDownLatch start=new CountDownLatch(1);
        try{
            Callable<Integer> one=()->{start.await();return NexusPublicationLock.withFolderLocks(temp.getRoot(),"account",java.util.Arrays.asList("/one","/two"),()->false,()->1);};
            Callable<Integer> two=()->{start.await();return NexusPublicationLock.withFolderLocks(temp.getRoot(),"account",java.util.Arrays.asList("/two","/one"),()->false,()->2);};
            Future<Integer> a=pool.submit(one),b=pool.submit(two);start.countDown();
            assertEquals(Integer.valueOf(1),a.get(5,TimeUnit.SECONDS));
            assertEquals(Integer.valueOf(2),b.get(5,TimeUnit.SECONDS));
        }finally{pool.shutdownNow();}
    }

}
