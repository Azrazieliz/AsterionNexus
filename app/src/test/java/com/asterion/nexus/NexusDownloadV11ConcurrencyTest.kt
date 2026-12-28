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
                if(number==1)first.attempted(module)else first.awaitSecondary{false}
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
                    if(number==1)first.attempted(module)else first.awaitSecondary{false}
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
