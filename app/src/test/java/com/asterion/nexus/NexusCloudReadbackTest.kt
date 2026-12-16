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

    @Test fun restartedMasterCannotResumeAnOldReadOrReleaseVerifiedPrivateBytes(){
        val power=com.azrael.pixivdumpsync.PowerChanges{it.run()}
        val first=power.ticket()
        val remote=object:ByteArrayInputStream(source){
            override fun read(b:ByteArray,off:Int,len:Int):Int=super.read(b,off,len).also{
                if(it>0){power.replace();power.replace()}
            }
        }
        assertThrows(InterruptedIOException::class.java){
            read(remote,{!power.active(first)})
        }

        val root=java.nio.file.Files.createTempDirectory("nexus-power-receipt").toFile()
        try{
            val local=NexusOriginalStore.ingest(ByteArrayInputStream(source),root,source.size.toLong(),null)
            val confirmed=power.ticket()
            assertEquals(local.sha256,read(ByteArrayInputStream(source),{!power.active(confirmed)}))
            // The owner pauses and resumes while reading the release sheet.
            power.replace();power.replace()
            assertThrows(InterruptedIOException::class.java){
                NexusOriginalStore.evictVerified(root,local.length,local.sha256){power.active(confirmed)}
            }
            assertTrue(NexusOriginalStore.matches(local.file,local.length,local.sha256))
        }finally{root.deleteRecursively()}
    }
}
