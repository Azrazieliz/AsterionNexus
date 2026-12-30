package com.asterion.nexus

import com.asterion.videoflow.DirectRangeJournal
import com.sun.net.httpserver.HttpServer
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.URL
import java.nio.file.Files
import java.util.concurrent.CountDownLatch
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicLong
import org.junit.Assert.*
import org.junit.Test

class NexusDownloadV11AgentHttpTest {
    @Test fun liveDiscoveryAndSecondOriginalContinueWhileFirstBodyStallsAndRecovers(){
        val old=ByteArray(131072){i->(17*i+31).toByte()}
        val fresh=ByteArray(65536){i->(19*i+7).toByte()}
        val prefix=old.size/2
        val oldReceived=CountDownLatch(1)
        val newDelivered=CountDownLatch(1)
        val published=AtomicBoolean(false)
        val discovered=AtomicBoolean(false)
        val firstAttempts=AtomicInteger()
        val discoveryRequests=AtomicInteger()
        val transferred=AtomicInteger()
        val activeOriginals=AtomicInteger()
        val peakOriginals=AtomicInteger()
        val finishedRequests=CountDownLatch(3)
        val publishedOriginals=AtomicInteger()
        val stagingPeak=AtomicLong()
        fun original(action:()->Unit){
            val live=activeOriginals.incrementAndGet()
            peakOriginals.accumulateAndGet(live,::maxOf)
            try{action()}finally{activeOriginals.decrementAndGet();finishedRequests.countDown()}
        }
        val executor=Executors.newCachedThreadPool()
        val server=HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(),0),0)
        val dir=Files.createTempDirectory("nexus-live-originals").toFile()
        // A separate loopback fixture sink, NOT Nexus/TeraBox publication.
        val sink=Files.createTempDirectory("nexus-fixture-publication").toFile()
        fun measureStage(){
            val bytes=dir.walkTopDown().filter(File::isFile).sumOf(File::length)
            stagingPeak.accumulateAndGet(bytes,::maxOf)
        }
        fun publishLocally(stage:File,name:String,bytes:ByteArray){
            measureStage()
            val delivered=File(sink,name)
            stage.copyTo(delivered)
            assertArrayEquals(bytes,delivered.readBytes())
            assertTrue(stage.delete())
            val journal=File(stage.parentFile,stage.name+".ranges")
            if(journal.exists())assertTrue(journal.delete())
            publishedOriginals.incrementAndGet()
        }
        val tag="\"fixture-original-1\""
        server.executor=executor
        server.createContext("/inventory"){exchange->
            discoveryRequests.incrementAndGet()
            val body=if(published.get())"old,new" else "old"
            val bytes=body.toByteArray()
            exchange.sendResponseHeaders(200,bytes.size.toLong())
            exchange.responseBody.use{it.write(bytes)}
        }
        server.createContext("/old"){exchange->original{
            exchange.responseHeaders.add("ETag",tag)
            val requested=exchange.requestHeaders.getFirst("Range")
            if(requested==null){
                firstAttempts.incrementAndGet()
                exchange.sendResponseHeaders(200,old.size.toLong())
                exchange.responseBody.write(old,0,prefix)
                exchange.responseBody.flush()
                transferred.addAndGet(prefix)
                oldReceived.countDown();published.set(true)
                // No timeout-driven global pause. New discovery and its full
                // independent delivery must run before the first source closes.
                check(newDelivered.await(8,TimeUnit.SECONDS))
                runCatching{exchange.responseBody.close()}
                exchange.close()
            }else{
                check(requested=="bytes=$prefix-"&&exchange.requestHeaders.getFirst("If-Range")==tag)
                exchange.responseHeaders.add("Content-Range","bytes $prefix-${old.lastIndex}/${old.size}")
                exchange.sendResponseHeaders(206,(old.size-prefix).toLong())
                exchange.responseBody.use{it.write(old,prefix,old.size-prefix)}
                transferred.addAndGet(old.size-prefix)
            }
        }}
        server.createContext("/new"){exchange->original{
            exchange.sendResponseHeaders(200,fresh.size.toLong())
            exchange.responseBody.use{it.write(fresh)}
            transferred.addAndGet(fresh.size)
        }}
        server.start()
        val base="http://127.0.0.1:${server.address.port}"
        fun connection(path:String)=(URL(base+path).openConnection() as HttpURLConnection).apply{
            connectTimeout=5000;readTimeout=10000;instanceFollowRedirects=false
        }
        val state=NexusDownloadV11Concurrency.AgentActivity()
        try{
            val started=System.nanoTime()
            NexusDownloadV11Concurrency.runAgent("fixture",discover={
                try{
                    while(state.busy(0)){
                        val conn=connection("/inventory")
                        try{
                            val inventory=conn.inputStream.bufferedReader().use{it.readText()}
                            if("new" in inventory&&discovered.compareAndSet(false,true))state.signalWork()
                        }finally{conn.disconnect()}
                        state.idle(0)
                        if(!state.awaitDelay(20L){false})break
                    }
                }finally{state.finish(0)}
            },lane={number->
                try{
                    if(number==1){
                        assertTrue(state.busy(1))
                        val output=File(dir,"old.part")
                        val first=connection("/old")
                        val journal=DirectRangeJournal(output,"fixture-old")
                        try{
                            assertEquals(200,first.responseCode)
                            journal.begin(base+"/old",first.getHeaderField("ETag"),first.contentLengthLong)
                            // Read only actual response bytes; server deliberately
                            // will not send the remaining extent in this attempt.
                            journal.output(false).use{sink->
                                first.inputStream.use{input->
                                    val body=input.readNBytes(prefix)
                                    assertEquals(prefix,body.size);sink.write(body)
                                    assertTrue(newDelivered.await(8,TimeUnit.SECONDS))
                                }
                            }
                        }finally{first.disconnect()}
                        // Recover exact committed bytes after simulated process
                        // restart and a torn, uncommitted local tail.
                        output.appendBytes(byteArrayOf(91,92,93))
                        measureStage()
                        val restored=DirectRangeJournal(output,"fixture-old")
                        restored.recover{false}
                        assertEquals(prefix.toLong(),output.length())
                        assertFalse(restored.completed)
                        val tail=connection("/old")
                        try{
                            tail.setRequestProperty("Range","bytes=${output.length()}-")
                            tail.setRequestProperty("If-Range",restored.revision!!.tag)
                            assertEquals(206,tail.responseCode)
                            assertTrue(restored.revision!!.admits(base+"/old",tail.getHeaderField("ETag"),old.size.toLong()))
                            restored.output(true).use{sink->tail.inputStream.use{it.copyTo(sink)}}
                            restored.markComplete{}
                        }finally{tail.disconnect()}
                        assertArrayEquals(old,output.readBytes())
                        val verified=DirectRangeJournal(output,"fixture-old");verified.recover{false}
                        assertTrue(verified.completed)
                        publishLocally(output,"old.original",old)
                    }else{
                        assertTrue(oldReceived.await(5,TimeUnit.SECONDS))
                        while(!discovered.get()){
                            val revision=state.workRevision()
                            if(!state.idle(2,revision))continue
                            assertTrue(state.awaitWork(20L,revision){false})
                            assertTrue(state.busy(2))
                        }
                        val conn=connection("/new")
                        val stage=File(dir,"new.part")
                        try{
                            assertEquals(200,conn.responseCode)
                            stage.outputStream().use{output->conn.inputStream.use{it.copyTo(output)}}
                        }finally{conn.disconnect()}
                        publishLocally(stage,"new.original",fresh)
                        newDelivered.countDown()
                    }
                }finally{state.finish(number)}
            })
            val elapsedMs=(System.nanoTime()-started)/1_000_000.0
            assertTrue(finishedRequests.await(3,TimeUnit.SECONDS))
            assertTrue(state.settled())
            assertTrue(discoveryRequests.get()>=2)
            assertEquals(1,firstAttempts.get())
            assertEquals(2,peakOriginals.get())
            assertEquals(2,publishedOriginals.get())
            assertEquals(old.size+fresh.size,transferred.get())
            assertArrayEquals(old,File(sink,"old.original").readBytes())
            assertArrayEquals(fresh,File(sink,"new.original").readBytes())
            assertTrue(dir.listFiles()?.isEmpty()==true)
            println("Nexus loopback fixture: delivered=${publishedOriginals.get()} bytes=${transferred.get()}" +
                " elapsedMs=${"%.2f".format(java.util.Locale.ROOT,elapsedMs)}" +
                " bytesPerSecond=${(transferred.get()*1000/elapsedMs).toLong()}" +
                " concurrentOriginals=${peakOriginals.get()} retainedPrefix=$prefix resumed=${old.size-prefix}" +
                " tornTailDiscarded=3 sampledPeakStageBytes=${stagingPeak.get()} finalStageBytes=0")
        }finally{
            newDelivered.countDown();server.stop(0);executor.shutdownNow();dir.deleteRecursively();sink.deleteRecursively()
        }
    }

    @Test fun committedDiscoveryCannotBeLostByAnAlreadyEmptyClaim(){
        val state=NexusDownloadV11Concurrency.AgentActivity()
        val before=state.workRevision()
        state.idle(1,before)
        state.signalWork()
        assertFalse(state.idle(2,before))
        state.idle(0)
        assertFalse(state.settled())
        assertTrue(state.awaitWork(5_000,before){false})
        state.finish(1);state.finish(2)
        assertTrue(state.settled())
    }

    @Test fun interruptedModuleCannotReleaseAdmissionBeforeChildSettles(){
        val childEntered=CountDownLatch(1)
        val childCancelled=CountDownLatch(1)
        val childRelease=CountDownLatch(1)
        val parentReturned=CountDownLatch(1)
        val interruptPreserved=AtomicBoolean(false)
        val parent=Thread{
            try{
                NexusDownloadV11Concurrency.runAgent("fixture",discover={
                    childEntered.countDown()
                    try{childRelease.await()}catch(_:InterruptedException){
                        childCancelled.countDown();check(childRelease.await(5,TimeUnit.SECONDS))
                    }
                },lane={})
            }catch(_:InterruptedException){interruptPreserved.set(Thread.currentThread().isInterrupted)}
            finally{parentReturned.countDown()}
        }
        parent.start()
        try{
            assertTrue(childEntered.await(3,TimeUnit.SECONDS))
            parent.interrupt()
            assertTrue(childCancelled.await(3,TimeUnit.SECONDS))
            assertFalse(parentReturned.await(150,TimeUnit.MILLISECONDS))
            childRelease.countDown()
            assertTrue(parentReturned.await(3,TimeUnit.SECONDS))
            assertTrue(interruptPreserved.get())
        }finally{childRelease.countDown();parent.join(6000)}
    }

    @Test fun stoppedDiscoveryCannotReleaseAStillSettlingCatalogue(){
        val entered=CountDownLatch(1)
        val cancelled=CountDownLatch(1)
        val release=CountDownLatch(1)
        val returned=CountDownLatch(1)
        val stop=AtomicBoolean(false)
        val parent=Thread{
            try{
                NexusDownloadV11Discovery.run(stop={stop.get()},tasks={
                    listOf(NexusDownloadV11Discovery.Task("selected","publisher"){
                        entered.countDown()
                        try{release.await()}catch(_:InterruptedException){
                            cancelled.countDown()
                            // Future.cancel and shutdown may both interrupt
                            // the same operation. Settle the fixture even so.
                            while(release.count>0L)try{release.await()}catch(_:InterruptedException){}
                        }
                        false
                    })
                },onProgress={})
            }finally{returned.countDown()}
        }
        parent.start()
        try{
            assertTrue(entered.await(3,TimeUnit.SECONDS))
            stop.set(true)
            assertTrue(cancelled.await(3,TimeUnit.SECONDS))
            assertFalse(returned.await(150,TimeUnit.MILLISECONDS))
            release.countDown()
            assertTrue(returned.await(3,TimeUnit.SECONDS))
        }finally{release.countDown();parent.join(6000)}
    }

    @Test fun onlyAllThreeIdlePathsCanSettleAnAgent(){
        val state=NexusDownloadV11Concurrency.AgentActivity()
        state.idle(0);state.idle(2)
        assertFalse(state.settled())
        assertTrue(state.busy(0))
        state.idle(1)
        assertFalse(state.settled())
        state.idle(0)
        assertTrue(state.settled())
        assertFalse(state.busy(2))
        assertFalse(state.awaitDelay(100L){false})
    }
}
