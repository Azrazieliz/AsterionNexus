package com.asterion.nexus

import java.io.ByteArrayInputStream
import java.io.File
import java.io.IOException
import java.security.MessageDigest
import kotlin.random.Random
import org.junit.Assert.*
import org.junit.Test

class NexusV11ReadbackTest {
    private fun hash(name:String,data:ByteArray)=MessageDigest.getInstance(name).digest(data)
    private fun hex(b:ByteArray)=b.joinToString(""){"%02x".format(it.toInt() and 255)}
    private fun identity(data:ByteArray)=NexusV11Readback.Identity("owner","/original",12,1700000000000L,data.size.toLong(),
        hex(hash("SHA-256",data)),hex(hash("MD5",data)))
    @Test fun restoredCompressionMatchesIndependentJcaAtPaddingAndBlockBoundaries(){
        val rng=Random(42)
        for(length in listOf(0,1,55,56,57,63,64,65,119,120,127,128,129,1024,1048587)){
            val data=rng.nextBytes(length)
            var digest=NexusReadbackDigest()
            var offset=0
            while(offset+64<=data.size){
                val chunk=minOf((data.size-offset)/64,rng.nextInt(1,31))*64
                digest.blocks(data,offset,chunk);offset+=chunk
                digest=NexusReadbackDigest(digest.state())
                assertEquals(offset.toLong(),digest.offset())
            }
            val actual=digest.finish(data.copyOfRange(offset,data.size),data.size-offset)
            assertArrayEquals(hash("SHA-256",data)+hash("MD5",data),actual)
        }
    }

    @Test fun interruptedAcrossTwoWakesAndExactReceiptDoesNotReadAgain(){
        val data=Random(23).nextBytes(1024*1024+71)
        val id=identity(data);val root=java.nio.file.Files.createTempDirectory("proof").toFile()
        val file=NexusV11Readback.file(root,id.key)
        val offsets=mutableListOf<Long>()
        try{
            repeat(2){
                var reads=0
                val journal=NexusV11Readback.Journal(file,id)
                val result=runCatching{journal.verify({reads>=2},{}){offset->
                    offsets+=offset
                    object:ByteArrayInputStream(data,offset.toInt(),data.size-offset.toInt()){
                        override fun read(b:ByteArray,off:Int,len:Int):Int{
                            reads++
                            return super.read(b,off,minOf(len,128*1024))
                        }
                    }
                }}
                assertTrue(result.exceptionOrNull() is NexusCloudReadback.Stopped)
                assertTrue(file.isFile);assertTrue(file.length()<256)
            }
            val proof=NexusV11Readback.Journal(file,id).verify({false},{}){offset->
                offsets+=offset;ByteArrayInputStream(data,offset.toInt(),data.size-offset.toInt())
            }
            assertTrue(proof>0);assertEquals(listOf(0L,131072L,262144L),offsets)
            var confirmed=0
            assertEquals(proof,NexusV11Readback.Journal(file,id).verify({false},{confirmed++}){error("Complete witness must not reread")})
            assertEquals(1,confirmed)
            var opened=-1L
            val changed=id.copy(modified=id.modified+1000)
            NexusV11Readback.Journal(file,changed).verify({false},{}){offset->
                opened=offset;ByteArrayInputStream(data)
            }
            assertEquals(0L,opened)
        }finally{root.deleteRecursively()}
    }

    @Test fun corruptTailAndForgedCheckpointNeverCertify(){
        val data=Random(3).nextBytes(65599)
        val id=identity(data);val root=java.nio.file.Files.createTempDirectory("proof").toFile()
        val file=NexusV11Readback.file(root,id.key)
        try{
            val corrupted=data.copyOf().also{it[it.lastIndex]=(it.last().toInt() xor 1).toByte()}
            assertTrue(runCatching{NexusV11Readback.Journal(file,id).verify({false},{}){ByteArrayInputStream(corrupted)}}.exceptionOrNull()
                is NexusCloudReadback.ChecksumMismatch)
            assertFalse(file.exists())
            NexusV11Readback.Journal(file,id).verify({false},{}){ByteArrayInputStream(data)}
            val raw=file.readBytes();raw[20]=(raw[20].toInt() xor 1).toByte();file.writeBytes(raw)
            var read=false
            NexusV11Readback.Journal(file,id).verify({false},{}){offset->assertEquals(0L,offset);read=true;ByteArrayInputStream(data)}
            assertTrue(read)
            assertTrue(runCatching{NexusV11Readback.Journal(file,id).verify({false},{throw IOException("changed")}){error("unreachable")}}.isFailure)
        }finally{root.deleteRecursively()}
    }
}
