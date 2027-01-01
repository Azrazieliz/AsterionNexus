package com.asterion.videoflow

import org.junit.Assert.*
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.net.HttpURLConnection
import java.net.URL
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.concurrent.thread

class BoundHttpConnectionTest {
    /** Android provides its actual Network-bound HttpURLConnection. This
     * deterministic delegate verifies the watchdog interrupts that already
     * opened transport rather than selecting another connection. */
    @Test fun revocationDisconnectsExactBlockedAuthenticatedRequest(){
        val entered=CountDownLatch(1);val disconnected=CountDownLatch(1);val revoked=AtomicBoolean(false)
        val body=ByteArrayOutputStream()
        val delegate=object:HttpURLConnection(URL("https://publisher.example/submit")){
            override fun connect()=Unit
            override fun disconnect(){disconnected.countDown()}
            override fun usingProxy()=false
            override fun getOutputStream()=body
            override fun getResponseCode():Int{
                entered.countDown();check(disconnected.await(10,TimeUnit.SECONDS));throw IOException("closed underlying transport")
            }
        }
        val bound=BoundHttpConnection(delegate){if(revoked.get())throw IOException("authenticated route revoked")}
        try{
            bound.requestMethod="POST";bound.doOutput=true;bound.outputStream.use{it.write("exact request".toByteArray())}
            assertEquals("exact request",body.toString())
            val pending=FutureTask{runCatching{bound.responseCode}.exceptionOrNull()}
            thread(isDaemon=true){pending.run()};assertTrue(entered.await(2,TimeUnit.SECONDS))
            revoked.set(true)
            assertEquals("authenticated route revoked",pending.get(5,TimeUnit.SECONDS)?.message)
            assertEquals(0L,disconnected.count)
        }finally{bound.disconnect()}
    }
    @Test fun lossBeforeReadNeverUsesDelegateAndCannotResurrect(){
        val entered=AtomicBoolean(false);val closed=AtomicBoolean(false);val revoked=AtomicBoolean(true)
        val delegate=object:HttpURLConnection(URL("https://publisher.example/file")){
            override fun connect()=Unit
            override fun disconnect(){closed.set(true)}
            override fun usingProxy()=false
            override fun getInputStream():InputStream{entered.set(true);return byteArrayOf(1).inputStream()}
        }
        val bound=BoundHttpConnection(delegate){if(revoked.get())throw IOException("route lost")}
        try{assertThrows(IOException::class.java){bound.inputStream};assertTrue(closed.get());assertFalse(entered.get());revoked.set(false)
            assertThrows(IOException::class.java){bound.inputStream};assertFalse(entered.get())
        }finally{bound.disconnect()}
    }
}
