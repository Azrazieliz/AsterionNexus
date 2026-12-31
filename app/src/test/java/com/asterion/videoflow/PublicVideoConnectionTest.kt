package com.asterion.videoflow

import okhttp3.Authenticator as OkAuthenticator
import okhttp3.CookieJar
import org.junit.Assert.*
import org.junit.Test
import java.net.Authenticator
import java.net.CookieHandler
import java.net.PasswordAuthentication
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.net.URI
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import kotlin.concurrent.thread

class PublicVideoConnectionTest{
    @Test fun noAmbientCookiesOrAuthenticatorAndNoAutoRedirect(){
        val cookies=CookieHandler.getDefault()
        // This local JVM fixture runs under JDK 17; Android's compile-time
        // Authenticator API omits the host getter. Save and restore the actual
        // host authenticator rather than leaving ambient global state changed.
        val authentication=Authenticator::class.java.getMethod("getDefault").invoke(null) as Authenticator?
        val cookieReads=AtomicInteger(0)
        val authReads=AtomicInteger(0)
        try{
            CookieHandler.setDefault(object:CookieHandler(){
                override fun get(uri:URI,headers:MutableMap<String,MutableList<String>>):MutableMap<String,MutableList<String>>{
                    cookieReads.incrementAndGet()
                    return linkedMapOf("Cookie" to mutableListOf("synthetic-owner-secret=never-send"))
                }
                override fun put(uri:URI,headers:MutableMap<String,MutableList<String>>)=Unit
            })
            Authenticator.setDefault(object:Authenticator(){
                override fun getPasswordAuthentication():PasswordAuthentication{
                    authReads.incrementAndGet()
                    return PasswordAuthentication("synthetic-owner","never-send".toCharArray())
                }
            })
            val client=PublicVideoConnection.builder().build()
            assertSame(CookieJar.NO_COOKIES,client.cookieJar)
            assertSame(OkAuthenticator.NONE,client.authenticator)
            assertSame(OkAuthenticator.NONE,client.proxyAuthenticator)
            assertFalse(client.followRedirects)
            assertFalse(client.followSslRedirects)
            val redirected=oneResponse(client,302,"Location: /should-not-be-requested")
            val challenged=oneResponse(client,401,"WWW-Authenticate: Basic realm=\"synthetic\"")
            assertEquals(0,cookieReads.get())
            assertEquals(0,authReads.get())
            assertFalse((redirected+challenged).any{line->line.startsWith("Cookie:",true)||
                line.startsWith("Authorization:",true)||line.startsWith("Proxy-Authorization:",true)||
                line.startsWith("Referer:",true)})
        }finally{
            CookieHandler.setDefault(cookies)
            Authenticator.setDefault(authentication)
        }
    }

    private fun oneResponse(client:okhttp3.OkHttpClient,status:Int,responseHeader:String):List<String>{
        ServerSocket(0,8,java.net.InetAddress.getByName("127.0.0.1")).use{server->
            server.soTimeout=2_000
            val result=java.util.concurrent.FutureTask<List<String>>{
                val lines=server.accept().use{socket->
                    socket.soTimeout=2_000
                    val input=socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                    val request=generateSequence(input::readLine).takeWhile(String::isNotEmpty).toList()
                    socket.getOutputStream().write(
                        "HTTP/1.1 $status Synthetic\r\n$responseHeader\r\nContent-Length: 0\r\nConnection: close\r\n\r\n"
                            .toByteArray(Charsets.US_ASCII))
                    request
                }
                server.soTimeout=250
                try{server.accept().close();fail("Unexpected second network request")}
                catch(_:SocketTimeoutException){}
                lines
            }
            thread(name="offline-http-fixture",isDaemon=true){result.run()}
            val connection=PublicVideoConnection(client, URI("http://127.0.0.1:"+server.localPort+"/original.mp4").toURL())
            try{
                assertFalse(runCatching{connection.setRequestProperty("Cookie","secret")}.isSuccess)
                assertFalse(runCatching{connection.setRequestProperty("Authorization","secret")}.isSuccess)
                assertEquals(status,connection.responseCode)
            }finally{connection.disconnect()}
            return result.get(3,TimeUnit.SECONDS)
        }
    }

    @Test fun revokedRouteCancelsBlockedRequestBeforeReadTimeout(){
        ServerSocket(0,8,java.net.InetAddress.getByName("127.0.0.1")).use{server->
            val arrived=java.util.concurrent.CountDownLatch(1)
            val revoked=java.util.concurrent.atomic.AtomicBoolean(false)
            val release=java.util.concurrent.CountDownLatch(1)
            thread(isDaemon=true){
                server.accept().use{socket->
                    val input=socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                    while(!input.readLine().isNullOrEmpty()){}
                    arrived.countDown()
                    release.await(10,TimeUnit.SECONDS)
                }
            }
            val connection=PublicVideoConnection(PublicVideoConnection.builder()
                .readTimeout(20,TimeUnit.SECONDS).build(),
                URI("http://127.0.0.1:"+server.localPort+"/original.mp4").toURL()){
                if(revoked.get())throw java.io.IOException("route revoked")
            }
            val read=java.util.concurrent.FutureTask<Throwable?>{
                runCatching{connection.responseCode}.exceptionOrNull()
            }
            thread(isDaemon=true){read.run()}
            try{
                assertTrue(arrived.await(3,TimeUnit.SECONDS))
                revoked.set(true)
                assertEquals("route revoked",read.get(5,TimeUnit.SECONDS)?.message)
            }finally{connection.disconnect();release.countDown()}
        }
    }

    @Test fun renderedResourceRevocationInterruptsStalledBody(){
        ServerSocket(0,8,java.net.InetAddress.getByName("127.0.0.1")).use{server->
            val revoked=java.util.concurrent.atomic.AtomicBoolean(false)
            val release=java.util.concurrent.CountDownLatch(1)
            thread(isDaemon=true){
                server.accept().use{socket->
                    val input=socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                    while(!input.readLine().isNullOrEmpty()){}
                    socket.getOutputStream().write("HTTP/1.1 200 OK\r\nContent-Length: 20\r\nConnection: close\r\n\r\na".toByteArray())
                    socket.getOutputStream().flush()
                    release.await(10,TimeUnit.SECONDS)
                }
            }
            val client=PublicVideoConnection.builder().readTimeout(20,TimeUnit.SECONDS).build()
            val call=client.newCall(okhttp3.Request.Builder().url("http://127.0.0.1:"+server.localPort+"/resource").build())
            try{
                PublicVideoConnection.guardedResource(call){
                    if(revoked.get())throw java.io.IOException("route revoked")
                }.use{response->
                    val source=checkNotNull(response.body).source()
                    assertEquals('a'.code.toByte(),source.readByte())
                    val started=java.util.concurrent.CountDownLatch(1)
                    val read=java.util.concurrent.FutureTask<Throwable?>{
                        started.countDown();runCatching{source.readByte()}.exceptionOrNull()
                    }
                    thread(isDaemon=true){read.run()}
                    assertTrue(started.await(2,TimeUnit.SECONDS))
                    revoked.set(true)
                    assertEquals("route revoked",read.get(5,TimeUnit.SECONDS)?.message)
                }
            }finally{call.cancel();release.countDown()}
        }
    }

    @Test fun originMustStayOnTheExactSelectedPublicHttpsOrigin(){
        val original="https://media.example.org/approved.mp4?v=one"
        assertTrue(PublicVideoConnection.samePublicOrigin(original,"https://media.example.org/renewed.mp4?v=two"))
        assertFalse(PublicVideoConnection.samePublicOrigin(original,"https://pixiv.net/original.mp4"))
        assertFalse(PublicVideoConnection.samePublicOrigin(original,"http://media.example.org/original.mp4"))
        assertFalse(PublicVideoConnection.samePublicOrigin(original,"https://media.example.org:444/original.mp4"))
        assertFalse(PublicVideoConnection.samePublicOrigin(original,"https://owner@media.example.org/original.mp4"))
        assertFalse(PublicVideoConnection.samePublicOrigin(original,"https://media.example.org/previous/../original.mp4"))
        assertFalse(PublicVideoConnection.samePublicOrigin(original,"https://media.example.org:443/original.mp4"))
    }
}
