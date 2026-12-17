package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.security.MessageDigest

class NexusWholeLibraryOriginalIntakeTest {
    @Test fun anEncodedReceiptBeyondTheOldSizeCapUsesBoundedStreamReads() {
        // Tests receipt framing/complete hashing only, not Android JPEG
        // decoding or acceptance as an original-pixel learning example.
        val header=byteArrayOf(0xff.toByte(),0xd8.toByte(),0xff.toByte())
        val size=41L shl 20
        var position=0L
        var largestRead=0
        var eof=0
        val verified=NexusVisualStill.fingerprint(size,NexusVisualStill.Purpose.PICTURE,{}) { at,output,offset,length ->
            assertEquals(position,at)
            if(at==size) {
                eof++
                0
            } else {
                largestRead=maxOf(largestRead,length)
                output.fill(0,offset,offset+length)
                for(i in 0 until length) {
                    val index=at+i
                    if(index>=header.size)break
                    output[offset+i]=header[index.toInt()]
                }
                position+=length
                length
            }
        }
        val onlyZeros=ByteArray(8192)
        val digest=MessageDigest.getInstance("SHA-256")
        digest.update(header)
        var remaining=size-header.size
        while(remaining>0) {
            val n=minOf(remaining,onlyZeros.size.toLong()).toInt()
            digest.update(onlyZeros,0,n)
            remaining-=n
        }
        assertEquals(NexusCorpusProtocol.hex(digest.digest()),verified)
        assertEquals(size,position)
        assertTrue(eof>0)
        assertTrue(largestRead in 1..131_072)
    }

    @Test fun recheckCanRestoreTheExactUnavailableRowWithoutErasingExposures() {
        val db=NexusWholeLibraryRoster
        val missing=NexusWholeLibraryRoster.Exclusion.LOCAL_ORIGINAL_CHANGED_OR_UNAVAILABLE.name
        val unsupported=NexusWholeLibraryRoster.Exclusion.UNSUPPORTED_IMAGE.name
        val held=NexusWholeLibraryRoster.Exclusion.PROTECTED_COMPARISON.name
        assertEquals(NexusWholeLibraryRoster.DispositionTransition.SAME,db.transition(missing,missing))
        assertEquals(NexusWholeLibraryRoster.DispositionTransition.RECORD_RECHECK,db.transition(missing,"EXPOSED"))
        assertEquals(NexusWholeLibraryRoster.DispositionTransition.RECORD_RECHECK,db.transition(missing,held))
        assertEquals(NexusWholeLibraryRoster.DispositionTransition.RETAIN_EXPOSURE,db.transition("EXPOSED",missing))
        assertEquals(NexusWholeLibraryRoster.DispositionTransition.REFUSE,db.transition(held,"EXPOSED"))
        assertEquals(NexusWholeLibraryRoster.DispositionTransition.REFUSE,db.transition(unsupported,"EXPOSED"))
    }
}
