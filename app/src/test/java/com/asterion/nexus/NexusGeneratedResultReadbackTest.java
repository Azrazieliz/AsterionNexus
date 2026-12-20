package com.asterion.nexus;

import java.util.concurrent.CancellationException;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import static org.junit.Assert.*;

public class NexusGeneratedResultReadbackTest {
    private static final Runnable ACTIVE=()->{};
    private record Stamp(long inode,long size,long changedNs) {}

    @Test public void seekReusesOnlyTheSamePreviouslyCheckedReceiptAndDescriptor(){
        var readback=new NexusGeneratedResultReadback<Stamp>();
        var reads=new AtomicInteger();
        var original=new Stamp(1,128,100);
        var replacement=new Stamp(2,128,100);
        var changed=new Stamp(1,128,200);
        readback.verify("output-a:sha-1",original,true,()->original,reads::incrementAndGet,ACTIVE);
        readback.verify("output-a:sha-1",original,true,()->original,reads::incrementAndGet,ACTIVE);
        assertEquals(1,reads.get());
        readback.verify("output-a:sha-1",replacement,true,()->replacement,reads::incrementAndGet,ACTIVE);
        readback.verify("output-a:sha-1",changed,true,()->changed,reads::incrementAndGet,ACTIVE);
        readback.verify("output-a:sha-2",changed,true,()->changed,reads::incrementAndGet,ACTIVE);
        assertEquals(4,reads.get());
    }

    @Test public void changedDuringReadOrCancelledNeverSeedsProof(){
        var readback=new NexusGeneratedResultReadback<Stamp>();
        var reads=new AtomicInteger();
        var original=new Stamp(1,128,100);
        var changed=new Stamp(1,128,200);
        var opened=new AtomicReference<>(original);
        assertThrows(IllegalStateException.class,()->readback.verify("one",original,true,opened::get,()->{
            reads.incrementAndGet();opened.set(changed);
        },ACTIVE));
        opened.set(original);
        assertThrows(CancellationException.class,()->readback.verify("one",original,true,opened::get,()->{
            reads.incrementAndGet();throw new CancellationException();
        },ACTIVE));
        readback.verify("one",original,true,opened::get,reads::incrementAndGet,ACTIVE);
        assertEquals(3,reads.get());
    }

    @Test public void coarseOrRecentlyWrittenDescriptorAlwaysReadsBackAndMemoIsBounded(){
        var readback=new NexusGeneratedResultReadback<Stamp>();
        var reads=new AtomicInteger();
        var original=new Stamp(1,128,100);
        readback.verify("unstable",original,false,()->original,reads::incrementAndGet,ACTIVE);
        readback.verify("unstable",original,false,()->original,reads::incrementAndGet,ACTIVE);
        readback.verify("unstable",original,true,()->original,reads::incrementAndGet,ACTIVE);
        assertEquals(3,reads.get());
        for(int i=0;i<16;i++)
            readback.verify("other-"+i,original,true,()->original,reads::incrementAndGet,ACTIVE);
        readback.verify("unstable",original,true,()->original,reads::incrementAndGet,ACTIVE);
        assertEquals(20,reads.get());
    }
}
