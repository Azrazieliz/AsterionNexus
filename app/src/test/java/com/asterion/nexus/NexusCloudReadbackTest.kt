package com.asterion.nexus

import java.io.ByteArrayInputStream
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.io.InputStream
import java.io.InterruptedIOException
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class NexusCloudReadbackTest {
    private val source = "selected original 63".toByteArray()
    private fun digest(name: String) =
        MessageDigest.getInstance(name).digest(source).joinToString("") { "%02x".format(it.toInt() and 255) }

    private fun read(
        input: InputStream,
        stopped: () -> Boolean = { false },
        destination: ByteArrayOutputStream? = null,
        received: (Long) -> Unit = {}
    ) = NexusCloudReadback.read(input, source.size.toLong(), digest("MD5"), destination, stopped, received)

    @Test fun fragmentedReadsAndAnEmptyReadStillProduceTheExactProof() {
        val chunks = object : ByteArrayInputStream(source) {
            var empty = true
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                if (empty) { empty = false; return 0 }
                return super.read(b, off, minOf(3, len))
            }
        }
        var count = 0L
        val out = ByteArrayOutputStream()
        assertEquals(digest("SHA-256"), read(chunks, destination = out) { count = it })
        assertEquals(source.size.toLong(), count)
        assertArrayEquals(source, out.toByteArray())
    }

    @Test fun shortReadAndSameLengthWrongContentAreDifferentFailures() {
        val short = source.copyOf(source.size - 1)
        val changed = source.copyOf().apply { this[0] = (this[0].toInt() xor 1).toByte() }
        val truncated = assertThrows(NexusCloudReadback.Incomplete::class.java) {
            read(ByteArrayInputStream(short))
        }
        assertEquals(short.size.toLong(), truncated.received)
        assertEquals(source.size.toLong(), truncated.expected)
        assertThrows(NexusCloudReadback.ChecksumMismatch::class.java) {
            read(ByteArrayInputStream(changed))
        }
        // A separate retry starts with fresh digest state and the original selection.
        assertEquals(digest("SHA-256"), read(ByteArrayInputStream(source)))
    }

    @Test fun oneFreshWholeBodyAfterCorruptOrTruncatedRange() {
        for (wrong in listOf(source.copyOf(2),source.copyOf().also{it[0]=0})) {
            val events=mutableListOf<String>()
            val proof=NexusCloudReadback.retryFresh(true,{false},{events+="confirm"}){complete->
                events+=if(complete)"whole" else "ranged"
                read(ByteArrayInputStream(if(complete)source else wrong))
            }
            assertEquals(digest("SHA-256"),proof)
            assertEquals(listOf("ranged","confirm","whole"),events)
        }
    }

    @Test fun exactInitialPrefixNeedsIndependentWholeBodyNotAResume() {
        val n=source.size.toLong()
        val pin=com.openlocal.office.core.FgCloudRevision.Selection("/selected.jpg",44L,n,1760000000000L)
        val events=mutableListOf<String>()
        val proof=NexusCloudReadback.retryFresh(true,{false},{events+="confirm"}){complete->
            events+=if(complete)"whole" else "ranged"
            if(!complete)pin.rejectInitialPrefix(0L,0L,1L,n,2L)
            read(ByteArrayInputStream(source))
        }
        assertEquals(digest("SHA-256"),proof)
        assertEquals(listOf("ranged","confirm","whole"),events)
        // These malformed headers and non-initial requests must NOT be
        // classified as retryable prefixes by the provider's special case.
        for(total in listOf(-1L,n-1L,n+1L))pin.rejectInitialPrefix(0L,0L,1L,total,2L)
        pin.rejectInitialPrefix(4L,4L,5L,n,2L)
        pin.rejectInitialPrefix(0L,2L,3L,n,2L)
        pin.rejectInitialPrefix(0L,0L,n-1L,n,n)
        pin.rejectInitialPrefix(0L,0L,1L,n,3L)
        assertThrows(IOException::class.java){
            NexusCloudReadback.retryFresh(false,{false},{error("No retry permitted")}){complete->
                assertFalse(complete)
                pin.rejectInitialPrefix(0L,0L,1L,n,-1L)
            }
        }
        assertThrows(IOException::class.java){
            NexusCloudReadback.retryFresh(true,{false},{error("No retry on a different revision")}){complete->
                assertFalse(complete)
                throw IOException("Cloud media range does not match the selected original")
            }
        }
    }

    @Test fun aLargeOriginalCanRecoverFromAProviderPrefixWithoutATemporaryFullFile(){
        val extent=64L*1024*1024+17L
        val first=4L*1024*1024
        val pattern:Byte=0x35
        fun expected(name:String):String{
            val digest=MessageDigest.getInstance(name)
            val repeated=ByteArray(64*1024){pattern}
            var count=0L
            while(count<extent){
                val n=minOf(repeated.size.toLong(),extent-count).toInt()
                digest.update(repeated,0,n);count+=n
            }
            return digest.digest().joinToString(""){"%02x".format(it.toInt() and 255)}
        }
        val pin=com.openlocal.office.core.FgCloudRevision.Selection("/large.mov",44,extent,1_760_000_000_000L)
        val events=mutableListOf<String>()
        val md5=expected("MD5")
        var observed=0L
        val proof=NexusCloudReadback.withExactStream(true,{false},{events+="check same pin"},{complete->
            events+=if(complete)"independent body" else "initial range"
            if(!complete)pin.rejectInitialPrefix(0,0,first-1,extent,first)
            object:InputStream(){
                private var remaining=extent
                override fun read():Int=error("Expect constant-memory buffered read")
                override fun read(buffer:ByteArray,offset:Int,length:Int):Int{
                    if(remaining==0L)return -1
                    val n=minOf(remaining,length.toLong()).toInt()
                    buffer.fill(pattern,offset,offset+n)
                    remaining-=n
                    return n
                }
            }
        }){input,complete->
            assertTrue(complete)
            NexusCloudReadback.read(input,extent,md5,null,{false}){observed=it}
        }
        assertEquals(expected("SHA-256"),proof)
        assertEquals(extent,observed)
        assertEquals(listOf("initial range","check same pin","independent body"),events)
    }

    @Test fun onePassDestinationCanRecoverAnOpenFailureButCannotReplayAWrittenPrefix(){
        val n=source.size.toLong()
        val pin=com.openlocal.office.core.FgCloudRevision.Selection("/selected.jpg",44,n,1_760_000_000_000L)
        val untouched=ByteArrayOutputStream()
        var opens=0
        val proof=NexusCloudReadback.withExactStream(false,{false},{assertEquals(0,untouched.size())},{complete->
            opens++
            if(!complete)pin.rejectInitialPrefix(0L,0L,1L,n,2L)
            ByteArrayInputStream(source)
        }){input,complete->
            assertTrue(complete)
            read(input,destination=untouched)
        }
        assertArrayEquals(source,untouched.toByteArray())
        assertEquals(digest("SHA-256"),proof)
        assertEquals(2,opens)

        val prefix=source.copyOf(3)
        val partial=ByteArrayOutputStream()
        opens=0
        assertThrows(NexusCloudReadback.Incomplete::class.java){
            NexusCloudReadback.withExactStream(false,{false},{error("No retry after exposing any bytes")},{complete->
                opens++;assertFalse(complete)
                ByteArrayInputStream(prefix)
            }){input,_->read(input,destination=partial)}
        }
        assertEquals(1,opens)
        assertArrayEquals(prefix,partial.toByteArray())
    }

    @Test fun noRetryAcrossSinkSelectionOrCancellationAndNoThirdRead() {
        for (mode in listOf("sink","replaced","cancelled","badAgain")) {
            var calls=0
            assertThrows(IOException::class.java){
                NexusCloudReadback.retryFresh(mode!="sink",{mode=="cancelled"&&calls>0},{
                    if(mode=="replaced")throw IOException("Selection changed")
                }){
                    calls++
                    throw NexusCloudReadback.ChecksumMismatch()
                }
            }
            assertEquals(if(mode=="badAgain")2 else 1,calls)
        }
    }

    @Test fun cancellationDuringEofIsNotAnIntegrityErrorOrAReceipt() {
        var cancelled = false
        val input = object : ByteArrayInputStream(source) {
            override fun read(b: ByteArray, off: Int, len: Int): Int =
                super.read(b, off, len).also { if (it < 0) cancelled = true }
        }
        assertThrows(InterruptedIOException::class.java) { read(input, { cancelled }) }
    }

    @Test fun extraBytesAndStalledSourcesNeverReturnAProof() {
        val out = ByteArrayOutputStream()
        assertThrows(IOException::class.java) {
            read(ByteArrayInputStream(source + 1.toByte()), destination = out)
        }
        assertEquals(0, out.size())
        var calls = 0
        val stalled = object : InputStream() {
            override fun read(): Int = error("Expected buffered reads")
            override fun read(b: ByteArray, off: Int, len: Int): Int {
                check(++calls <= 9)
                return 0
            }
        }
        assertThrows(IOException::class.java) { read(stalled) }
        assertEquals(9, calls)
    }

    @Test fun failedBodiesAreRemovedFromPrivateStageBeforeIndependentRecovery(){
        val tmp=java.io.File.createTempFile("nexus-readback-", ".part")
        try{
            java.io.FileOutputStream(tmp).use{out->
                var calls=0
                val result=NexusCloudReadback.recoverStagedOriginal(out,{false},{}){complete,parts->
                    calls++
                    assertEquals(0L,out.channel.position())
                    assertEquals(0L,out.channel.size())
                    val data=when{
                        parts->source
                        complete->source.copyOf(2)
                        else->source.copyOf().also{it[0]=0}
                    }
                    NexusCloudReadback.read(ByteArrayInputStream(data),source.size.toLong(),digest("MD5"),out,{false}){}
                }
                assertEquals(3,calls)
                assertEquals(digest("SHA-256"),result)
            }
            assertArrayEquals(source,tmp.readBytes())
        }finally{tmp.delete()}
    }

    @Test fun actualChecksumMismatchCannotBeDowngradedToLengthOnly(){
        assertThrows(IllegalArgumentException::class.java){
            NexusCloudReadback.read(ByteArrayInputStream(source),source.size.toLong(),"",null,{false}){}
        }
        assertThrows(NexusCloudReadback.ChecksumMismatch::class.java){
            NexusCloudReadback.readSelected(ByteArrayInputStream(source),source.size.toLong(),"0".repeat(32),null,{false},true){}
        }
    }
}
