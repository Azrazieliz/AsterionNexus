package com.asterion.nexus

import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class NexusDownloadV11ConcurrencyTest {
    @Test fun allNineAgentsOverlapBothOriginalLanesAndDelivery(){
        val modules=NexusDownloadV11Contract.modules
        val discovery=CountDownLatch(modules.size)
        val retrieving=CountDownLatch(modules.size*2)
        val verifying=CountDownLatch(modules.size*2)
        val published=AtomicInteger()
        val result=NexusDownloadV11Concurrency.runModules(modules){module,first->
            NexusDownloadV11Concurrency.runAgent(module,discover={
                discovery.countDown();assertTrue(retrieving.await(15,TimeUnit.SECONDS))
            },lane={number->
                if(number==1)first.attempted(module)else first.awaitSecondary(module){false}
                retrieving.countDown();assertTrue(retrieving.await(15,TimeUnit.SECONDS))
                assertTrue(discovery.await(15,TimeUnit.SECONDS))
                verifying.countDown();assertTrue(verifying.await(15,TimeUnit.SECONDS))
                published.incrementAndGet()
            })
        }
        assertTrue(result.all{it.isSuccess});assertEquals(18,published.get())
    }
    /** Real bytes through two independent loopback phases, not simulated
     * queue counts. These are synthetic originals, not provider/TeraBox
     * qualification. Every lane must deliver its exact content. */
    @Test fun allEighteenLanesMoveAndReturnVerifiedIndependentBytes(){
        val modules=NexusDownloadV11Contract.modules
        val lanes=modules.size*2
        val extent=32*1024
        val admitted=CountDownLatch(lanes)
        val returned=CountDownLatch(lanes)
        val bytes=java.util.concurrent.atomic.AtomicLong()
        val server=java.net.ServerSocket(0,lanes,java.net.InetAddress.getLoopbackAddress())
        val workers=java.util.concurrent.Executors.newFixedThreadPool(lanes)
        val acceptor=Thread{
            try{
                repeat(lanes){
                    val socket=server.accept()
                    workers.submit{
                        socket.use{s->
                            s.soTimeout=15000
                            val input=java.io.DataInputStream(s.getInputStream())
                            val output=java.io.DataOutputStream(s.getOutputStream())
                            val payload=ByteArray(extent);input.readFully(payload)
                            bytes.addAndGet(payload.size.toLong());admitted.countDown()
                            check(admitted.await(15,TimeUnit.SECONDS))
                            output.write(payload);output.flush()
                            val digest=ByteArray(32);input.readFully(digest)
                            check(digest.contentEquals(java.security.MessageDigest.getInstance("SHA-256").digest(payload)))
                            returned.countDown()
                            output.writeBoolean(true);output.flush()
                        }
                    }
                }
            }catch(_:java.net.SocketException){}
        }
        acceptor.start()
        try{
            val results=NexusDownloadV11Concurrency.runModules(modules){module,first->
                NexusDownloadV11Concurrency.runAgent(module,discover={},lane={number->
                    if(number==1)first.attempted(module)else first.awaitSecondary(module){false}
                    java.net.Socket(java.net.InetAddress.getLoopbackAddress(),server.localPort).use{socket->
                        socket.soTimeout=15000
                        val payload=ByteArray(extent){i->(i+modules.indexOf(module)*17+number).toByte()}
                        val output=java.io.DataOutputStream(socket.getOutputStream())
                        val input=java.io.DataInputStream(socket.getInputStream())
                        output.write(payload);output.flush()
                        val downloaded=ByteArray(extent);input.readFully(downloaded)
                        assertTrue(downloaded.contentEquals(payload))
                        output.write(java.security.MessageDigest.getInstance("SHA-256").digest(downloaded));output.flush()
                        assertTrue(input.readBoolean())
                    }
                })
            }
            assertTrue(results.all{it.isSuccess})
            assertTrue(returned.await(5,TimeUnit.SECONDS))
            assertEquals(lanes.toLong()*extent,bytes.get())
        }finally{server.close();workers.shutdownNow();acceptor.join(3000)}
    }
    @Test fun stalledFirstClaimInAnotherModuleDoesNotBlockSecondLane(){
        val first=NexusDownloadV11Concurrency.FirstTurns(listOf("Books","Audio"))
        val released=CountDownLatch(1)
        val follower=Thread{first.awaitSecondary("Audio"){released.count==0L};released.countDown()}
        follower.start()
        try{
            first.attempted("Audio")
            assertTrue("Audio's own first turn must release its second lane",released.await(2,TimeUnit.SECONDS))
            assertTrue(!first.secondaryAllowed("Books"))
        }finally{released.countDown();follower.join(3000)}
    }
    @Test fun stalledRestartReadbackDoesNotHoldUnrelatedRecoveryOrOrdinaryWork(){
        data class Pending(val account:String,val original:String,val bytes:Long,val delivery:String)
        val a=Pending("owner","sha-a",100,"delivery-a")
        val alias=a.copy(delivery="alias-a")
        val b=Pending("owner","sha-b",200,"delivery-b")
        val recovery=NexusDownloadV11Concurrency.RecoveryTurns()
        val permits=java.util.concurrent.Semaphore(2,true)
        val stalled=CountDownLatch(1)
        val release=CountDownLatch(1)
        val bSettled=CountDownLatch(1)
        val ordinary=CountDownLatch(1)
        val attempts=java.util.concurrent.CopyOnWriteArrayList<String>()
        val failure=java.util.concurrent.atomic.AtomicReference<Throwable?>()
        fun next()=recovery.next(listOf(a,alias,b)){it.account+"\u0000"+it.original+"\u0000"+it.bytes}
        val runner=Thread{
            try{
                NexusDownloadV11Concurrency.runAgent("Videos",discover={},lane={number->
                    if(number==2)check(stalled.await(5,TimeUnit.SECONDS))
                    permits.acquire()
                    try{
                        val pending=checkNotNull(next());attempts.add(pending.delivery)
                        if(number==1){
                            assertEquals(a,pending);stalled.countDown()
                            check(release.await(10,TimeUnit.SECONDS))
                        }else{
                            assertEquals(b,pending);bSettled.countDown()
                            assertEquals(null,next())
                            // The free physical lane can deliver unrelated
                            // ordinary work while A remains unresolved.
                        }
                    }finally{permits.release()}
                    if(number==2)ordinary.countDown()
                })
            }catch(t:Throwable){failure.set(t)}
        }
        runner.start()
        try{
            assertTrue(stalled.await(3,TimeUnit.SECONDS))
            assertTrue(bSettled.await(3,TimeUnit.SECONDS))
            assertTrue(ordinary.await(3,TimeUnit.SECONDS))
            assertEquals(listOf("delivery-a","delivery-b"),attempts.toList())
            assertEquals(1,permits.availablePermits())
        }finally{release.countDown();runner.join(6000)}
        assertTrue(!runner.isAlive);assertEquals(null,failure.get())
        assertEquals(2,permits.availablePermits())
        // A later process/wake can retry an unresolved exact journal.
        assertEquals(a,NexusDownloadV11Concurrency.RecoveryTurns().next(listOf(a,alias,b)){it.original})
    }
    @Test fun oneLargeWorkBorrowsOnlyItsModulesUnusedSecondLane(){
        val permits=java.util.concurrent.Semaphore(2,true)
        permits.acquire() // ordinary owning byte lane
        val overlap=CountDownLatch(2);val active=AtomicInteger();val peak=AtomicInteger()
        try{
            val result=NexusDownloadV11Concurrency.withSpareLane(listOf(1,2),permits,true,{false}){value->
                val count=active.incrementAndGet();peak.updateAndGet{old->maxOf(old,count)}
                overlap.countDown();assertTrue(overlap.await(10,TimeUnit.SECONDS))
                active.decrementAndGet();value
            }
            assertEquals(listOf(1,2),result);assertEquals(2,peak.get());assertEquals(1,permits.availablePermits())
        }finally{permits.release()}
    }
    @Test fun failedFirstMemberDoesNotCancelIndependentSibling(){
        val permits=java.util.concurrent.Semaphore(2,true)
        permits.acquire()
        val entered=CountDownLatch(1)
        val siblingCompleted=AtomicInteger()
        try{
            val result=runCatching{
                NexusDownloadV11Concurrency.withSpareLane(listOf(1,2),permits,true,{false}){value->
                    if(value==1){assertTrue(entered.await(5,TimeUnit.SECONDS));error("first source unavailable")}
                    else{entered.countDown();Thread.sleep(150);siblingCompleted.incrementAndGet();value}
                }
            }
            assertTrue(result.isFailure)
            assertEquals(1,siblingCompleted.get())
            assertEquals(1,permits.availablePermits())
        }finally{permits.release()}
    }
    @Test fun agentFailureReportedAfterIndependentSiblingSettles(){
        val siblingCompleted=AtomicInteger()
        val result=runCatching{
            NexusDownloadV11Concurrency.runAgent("test",discover={},lane={number->
                if(number==1)error("first source unavailable")
                Thread.sleep(100);siblingCompleted.incrementAndGet()
            })
        }
        assertTrue(result.isFailure);assertEquals(1,siblingCompleted.get())
    }
}
