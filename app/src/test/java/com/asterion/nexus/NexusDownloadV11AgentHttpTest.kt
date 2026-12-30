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
        val executor=Executors.newCachedThreadPool()
        val server=HttpServer.create(InetSocketAddress(InetAddress.getLoopbackAddress(),0),0)
        val dir=Files.createTempDirectory("nexus-live-originals").toFile()
        val tag="\"fixture-original-1\""
        server.executor=executor
        server.createContext("/inventory"){exchange->
            discoveryRequests.incrementAndGet()
            val body=if(published.get())"old,new" else "old"
            val bytes=body.toByteArray()
            exchange.sendResponseHeaders(200,bytes.size.toLong())
            exchange.responseBody.use{it.write(bytes)}
        }
        server.createContext("/old"){exchange->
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
        }
        server.createContext("/new"){exchange->
            exchange.sendResponseHeaders(200,fresh.size.toLong())
            exchange.responseBody.use{it.write(fresh)}
            transferred.addAndGet(fresh.size)
        }
        server.start()
        val base="http://127.0.0.1:${server.address.port}"
        fun connection(path:String)=(URL(base+path).openConnection() as HttpURLConnection).apply{
            connectTimeout=5000;readTimeout=10000;instanceFollowRedirects=false
        }
        val state=NexusDownloadV11Concurrency.AgentActivity()
        try{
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
                    }else{
                        assertTrue(oldReceived.await(5,TimeUnit.SECONDS))
                        while(!discovered.get()){
                            val revision=state.workRevision()
                            if(!state.idle(2,revision))continue
                            assertTrue(state.awaitWork(20L,revision){false})
                            assertTrue(state.busy(2))
                        }
                        val conn=connection("/new")
                        try{assertArrayEquals(fresh,conn.inputStream.use{it.readBytes()})}
                        finally{conn.disconnect()}
                        newDelivered.countDown()
                    }
                }finally{state.finish(number)}
            })
            assertTrue(state.settled())
            assertTrue(discoveryRequests.get()>=2)
            assertEquals(1,firstAttempts.get())
            assertEquals(old.size+fresh.size,transferred.get())
        }finally{
            newDelivered.countDown();server.stop(0);executor.shutdownNow();dir.deleteRecursively()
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
