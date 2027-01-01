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
    @Test fun dueDurableRevisionCanRecoverAgainWithoutEndingModuleWake(){
        data class Pending(val key:String,val updated:Long)
        val original=Pending("exact-original",101)
        val deferred=original.copy(updated=102)
        val other=Pending("unrelated-original",7)
        val turns=NexusDownloadV11Concurrency.RecoveryTurns()
        fun next(rows:List<Pending>)=turns.next(rows,revision={it.updated}){it.key}
        assertEquals(original,next(listOf(original)))
        assertEquals(null,next(listOf(original)))
        assertEquals(other,next(listOf(original,other)))
        // The persisted retry clock has now admitted a fresh journal revision
        // without waiting for the unrelated lane or module lifetime to end.
        val attempts=AtomicInteger()
        val concurrent=CountDownLatch(1)
        val both=(1..2).map{Thread{
            concurrent.await()
            if(next(listOf(deferred))==deferred)attempts.incrementAndGet()
        }.apply{start()}}
        concurrent.countDown();both.forEach{it.join(3000)}
        assertEquals(1,attempts.get())
        // A lane selected a stale list before the newer durable revision.
        assertEquals(null,next(listOf(original,deferred,other)))
        assertEquals(deferred.copy(updated=103),next(listOf(deferred.copy(updated=103))))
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

    @Test fun activeWakeAdmitsNewAndResumedModulesWithoutWaitingForStalledOriginal(){
        val admission=NexusDownloadV11Concurrency.WakeAdmission()
        val registered=java.util.concurrent.CopyOnWriteArrayList(listOf("Books","Audio","Paused"))
        val enabled=java.util.concurrent.ConcurrentHashMap.newKeySet<String>().apply{addAll(listOf("Books","Audio"))}
        val stop=java.util.concurrent.atomic.AtomicBoolean(false)
        val counts=java.util.concurrent.ConcurrentHashMap<String,AtomicInteger>()
        val simultaneous=java.util.concurrent.ConcurrentHashMap<String,AtomicInteger>()
        val booksStarted=CountDownLatch(1);val releaseBooks=CountDownLatch(1)
        val audioFirst=CountDownLatch(1);val audioAgain=CountDownLatch(1)
        val customBoth=CountDownLatch(2);val customRelease=CountDownLatch(1);val customAgain=CountDownLatch(1)
        val resumed=CountDownLatch(1)
        val failure=java.util.concurrent.atomic.AtomicReference<Throwable?>()
        val result=java.util.concurrent.atomic.AtomicBoolean(false)
        val controller=Thread{
            try{
                result.set(NexusDownloadV11Concurrency.runAdmittedModules(admission,{registered.toList()},
                    {it in enabled},{stop.get()},{stop.set(true)},{_,error->failure.compareAndSet(null,error)}){module,first->
                    val active=simultaneous.computeIfAbsent(module){AtomicInteger()}
                    check(active.incrementAndGet()==1){"Two active agents for one module"}
                    val turn=counts.computeIfAbsent(module){AtomicInteger()}.incrementAndGet()
                    try{
                        when(module){
                            "Books"->{first.attempted(module);booksStarted.countDown();check(releaseBooks.await(10,TimeUnit.SECONDS))}
                            "Audio"->{first.attempted(module);if(turn==1)audioFirst.countDown()else audioAgain.countDown()}
                            "Custom"->if(turn==1){
                                NexusDownloadV11Concurrency.runAgent(module,discover={},lane={lane->
                                    if(lane==1)first.attempted(module)else first.awaitSecondary(module){stop.get()}
                                    customBoth.countDown();check(customRelease.await(8,TimeUnit.SECONDS))
                                })
                            }else{first.attempted(module);customAgain.countDown()}
                            "Paused"->{first.attempted(module);resumed.countDown()}
                        }
                        true
                    }finally{active.decrementAndGet()}
                })
            }catch(t:Throwable){failure.set(t)}
        }
        controller.start()
        try{
            assertTrue(booksStarted.await(3,TimeUnit.SECONDS))
            assertTrue(audioFirst.await(3,TimeUnit.SECONDS))
            registered.add("Custom");enabled.add("Custom")
            assertTrue(admission.request("Custom"))
            assertTrue("Both custom lanes must enter before unrelated Books settles",customBoth.await(3,TimeUnit.SECONDS))
            assertTrue(admission.request("Audio"))
            assertTrue("An already idle ordinary module can re-enter",audioAgain.await(3,TimeUnit.SECONDS))
            assertTrue(admission.request("Paused"));assertEquals(1L,resumed.count)
            enabled.add("Paused");assertTrue(admission.request("Paused"));assertTrue(resumed.await(3,TimeUnit.SECONDS))
            assertTrue(admission.request("Custom"));assertEquals(1,simultaneous.getValue("Custom").get())
            customRelease.countDown();assertTrue(customAgain.await(3,TimeUnit.SECONDS))
            assertEquals(1L,releaseBooks.count)
            releaseBooks.countDown();controller.join(6000)
            assertTrue(!controller.isAlive&&result.get())
            assertEquals(null,failure.get())
            assertTrue(!admission.request("After closed wake"))
        }finally{stop.set(true);releaseBooks.countDown();customRelease.countDown();admission.signalCompletion();controller.join(6000)}
    }
}
