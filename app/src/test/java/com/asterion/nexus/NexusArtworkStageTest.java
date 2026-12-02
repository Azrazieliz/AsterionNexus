package com.asterion.nexus;

import org.junit.Test;
import static org.junit.Assert.*;
import java.io.*;
import java.nio.file.Files;
import java.util.*;
import java.util.concurrent.*;

public class NexusArtworkStageTest {
    private static InputStream chunks(byte[] bytes,int size,int failAfter){
        return new ByteArrayInputStream(bytes){
            @Override public synchronized int read(byte[] out,int off,int len){
                if(failAfter>=0&&pos>=failAfter)throw new java.io.UncheckedIOException(new IOException("interrupted provider"));
                return super.read(out,off,Math.min(len,Math.min(size,failAfter<0?len:failAfter-pos)));
            }
        };
    }
    @Test public void interruptedUnknownStreamRetainsExactBytesAndResumes()throws Exception{
        File root=Files.createTempDirectory("artwork-retry").toFile();
        String key=NexusOriginalStore.sourceKey("source/account");
        byte[] source={1,2,3,4,5,6,7,8};
        try{NexusOriginalStore.ingestRecoverable(chunks(source,2,4),root,-1,null,key,8);fail();}
        catch(UncheckedIOException expected){}
        assertEquals(4,NexusOriginalStore.retainedIntakeBytes(root,key));
        assertArrayEquals(new long[]{1,4},NexusOriginalStore.additionalStagingUsage(root,Set.of()));
        NexusOriginalStore.VerifiedFile complete=NexusOriginalStore.ingestRecoverable(
                new ByteArrayInputStream(source),root,8,null,key,4);
        assertTrue(NexusOriginalStore.matches(complete.file,8,complete.sha256));
        assertArrayEquals(new long[]{1,8},NexusOriginalStore.additionalStagingUsage(root,Set.of()));
        NexusOriginalStore.completeRecoverable(root,key);
        assertFalse(NexusOriginalStore.hasRecoverable(root,key));
        assertArrayEquals(new long[]{0,0},NexusOriginalStore.additionalStagingUsage(root,Set.of(complete.sha256)));
    }
    @Test public void unknownLengthExhaustionCannotWritePastBudget()throws Exception{
        File root=Files.createTempDirectory("artwork-full").toFile();
        String key=NexusOriginalStore.sourceKey("too-large");
        try{NexusOriginalStore.ingestRecoverable(chunks(new byte[]{1,2,3,4,5,6},2,-1),root,-1,null,key,4);fail();}
        catch(IOException expected){assertTrue(expected.getMessage().contains("capacity"));}
        assertEquals(4,NexusOriginalStore.retainedIntakeBytes(root,key));
        assertEquals(0,new File(root,"originals").list().length);
    }
    @Test public void crashAfterPublicationRecoversWithoutFetchingSourceAgain()throws Exception{
        File root=Files.createTempDirectory("artwork-ready").toFile();
        String key=NexusOriginalStore.sourceKey("ready");
        NexusOriginalStore.VerifiedFile first=NexusOriginalStore.ingestRecoverable(
                new ByteArrayInputStream(new byte[]{3,4,5}),root,3,null,key,3);
        InputStream unavailable=new InputStream(){public int read()throws IOException{throw new IOException("offline");}};
        NexusOriginalStore.VerifiedFile second=NexusOriginalStore.ingestRecoverable(unavailable,root,3,first.sha256,key,0);
        assertEquals(first.sha256,second.sha256);assertTrue(second.created);
        assertTrue(NexusOriginalStore.matches(second.file,3,second.sha256));
    }
    @Test public void changedRetryCannotReplacePreservedPartial()throws Exception{
        File root=Files.createTempDirectory("artwork-changed").toFile();
        String key=NexusOriginalStore.sourceKey("immutable");
        try{NexusOriginalStore.ingestRecoverable(chunks(new byte[]{1,2,3,4},2,2),root,4,null,key,4);fail();}
        catch(UncheckedIOException expected){}
        try{NexusOriginalStore.ingestRecoverable(new ByteArrayInputStream(new byte[]{9,9,3,4}),root,4,null,key,2);fail();}
        catch(IOException expected){assertTrue(expected.getMessage().contains("changed"));}
        assertArrayEquals(new byte[]{1,2},Files.readAllBytes(new File(root,"artwork-staging/"+key+".part").toPath()));
    }
    @Test public void simultaneousStreamsRespectItemAndByteLimits()throws Exception{
        File root=Files.createTempDirectory("artwork-concurrent").toFile();
        ExecutorService workers=Executors.newFixedThreadPool(3);
        CountDownLatch start=new CountDownLatch(1);
        try{
            List<Future<Boolean>> results=new ArrayList<>();
            for(int i=1;i<=3;i++){
                final int seed=i;
                results.add(workers.submit(()->{
                    start.await();
                    return NexusPublicationLock.withLock(root,()->{
                        long[] usage=NexusOriginalStore.additionalStagingUsage(root,Set.of());
                        if(usage[0]>=2||usage[1]>=8)return false;
                        NexusPublicationLock.withLock(root,()->NexusOriginalStore.ingestRecoverable(
                                new ByteArrayInputStream(new byte[]{(byte)seed,2,3,4}),root,4,null,
                                NexusOriginalStore.sourceKey("source-"+seed),8-usage[1]));
                        return true;
                    });
                }));
            }
            start.countDown();int admitted=0;
            for(Future<Boolean> result:results)if(result.get(5,TimeUnit.SECONDS))admitted++;
            assertEquals(2,admitted);
            assertArrayEquals(new long[]{2,8},NexusOriginalStore.additionalStagingUsage(root,Set.of()));
        }finally{workers.shutdownNow();}
    }
    @Test public void unknownLegacyPartialIsCountedAndNeverRemoved()throws Exception{
        File root=Files.createTempDirectory("artwork-legacy").toFile();
        File staging=new File(root,"staging");assertTrue(staging.mkdir());
        File unknown=new File(staging,"owner-unknown.part");Files.write(unknown.toPath(),new byte[]{7,8,9});
        assertArrayEquals(new long[]{1,3},NexusOriginalStore.additionalStagingUsage(root,Set.of()));
        assertArrayEquals(new byte[]{7,8,9},Files.readAllBytes(unknown.toPath()));
    }
}
