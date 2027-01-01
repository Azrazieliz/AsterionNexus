package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.HttpURLConnection
import java.net.InetAddress
import java.net.ServerSocket
import java.net.URI
import java.security.MessageDigest
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import kotlin.concurrent.thread

class TorrentWebSeedTransferTest {
    @Test fun realLocalHttpRecoversExactPiecesAcrossPartialAndNonresumableResponses(){
        val data=ByteArray(47){(it*17+2).toByte()}
        val expected=data.toList().chunked(16).map{MessageDigest.getInstance("SHA-1").digest(it.toByteArray())}.reduce{a,b->a+b}
        val file=File.createTempFile("web-seed-transfer-",".part").canonicalFile
        file.writeBytes(data.copyOfRange(0,20)) // 16 verified + interrupted 4-byte tail.
        try{ServerSocket(0,4,InetAddress.getByName("127.0.0.1")).use{server->
            server.soTimeout=5000
            val task=FutureTask<List<String>>{
                val ranges=mutableListOf<String>()
                repeat(2){index->server.accept().use{socket->
                    socket.soTimeout=3000
                    val input=socket.getInputStream().bufferedReader(Charsets.US_ASCII)
                    val request=generateSequence(input::readLine).takeWhile{it.isNotEmpty()}.toList()
                    ranges+=request.single{it.startsWith("Range:",true)}
                    val payload=if(index==0)data.copyOfRange(16,24)else data
                    val headers=if(index==0)"HTTP/1.1 206 Partial Content\r\nContent-Range: bytes 16-23/47\r\n" else "HTTP/1.1 200 OK\r\n"
                    socket.getOutputStream().write((headers+"Content-Length: ${payload.size}\r\nConnection: close\r\n\r\n").toByteArray(Charsets.US_ASCII))
                    socket.getOutputStream().write(payload);socket.getOutputStream().flush()
                }};ranges
            }
            thread(isDaemon=true){task.run()}
            // Disposable loopback is bound only in this test adapter. Actual
            // public production routes are built by TorrentHttpsWebSeed.
            val locator="https://publisher.example/selected.bin"
            val authority=BencodedTorrentManifest.WebSeedAuthority(BencodedTorrentManifest.Entry("selected.bin",47),listOf(locator),16,expected,false,false)
            val result=TorrentWebSeedTransfer.retrieve(authority,file,{false},{Long.MAX_VALUE},{false}){
                object:TorrentWebSeedTransfer.Route{
                    override fun checkCurrent()=Unit
                    override fun open(address:String,offset:Long):TorrentWebSeedTransfer.Response{
                        assertEquals(locator,address)
                        val connection=URI("http://127.0.0.1:${server.localPort}/selected.bin").toURL().openConnection() as HttpURLConnection
                        connection.connectTimeout=2000;connection.readTimeout=3000;connection.setRequestProperty("Range","bytes=$offset-")
                        return object:TorrentWebSeedTransfer.Response{
                            override val code=connection.responseCode
                            override fun header(name:String)=connection.getHeaderField(name)
                            override fun length()=connection.contentLengthLong
                            override fun stream()=connection.inputStream
                            override fun close()=connection.disconnect()
                        }
                    }
                }
            }
            assertArrayEquals(data,result.readBytes());assertTrue(authority.complete(result){})
            assertEquals(listOf("Range: bytes=16-","Range: bytes=24-"),task.get(5,TimeUnit.SECONDS))
        }}finally{file.delete()}
    }
}
