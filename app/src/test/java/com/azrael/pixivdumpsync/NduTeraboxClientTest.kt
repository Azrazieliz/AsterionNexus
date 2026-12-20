package com.azrael.pixivdumpsync

import org.junit.Assert.*
import org.junit.Test

class NduTeraboxClientTest {
    @Test fun remoteOperationCodeAloneIsNotAnAccountRejection(){
        val operation=java.io.IOException("operation refused")
        var probes=0
        fun outcome(code:Int,probe:()->Unit):java.io.IOException =
            assertThrows(java.io.IOException::class.java){
                NduTeraboxClient.resolveImportRejection(code,operation){probes++;probe()}
            }
        assertSame(operation,outcome(404){fail("ordinary rejection must not probe login")})
        assertEquals(0,probes)
        for(code in listOf(-6,-9,2))assertSame(operation,outcome(code){})
        assertEquals(3,probes)
        val expired=NduTeraboxClient.SessionRejected(-6)
        assertSame(expired,outcome(-9){throw expired})
        // Don't mark an unrelated provider error as verified login expiry.
        assertSame(operation,outcome(-9){throw NduTeraboxClient.SessionRejected(99)})
        val stopped=java.io.InterruptedIOException("cancelled")
        assertSame(stopped,outcome(2){throw stopped})
        assertEquals(6,probes)
    }
    @Test fun chunkSizeScalesAtMultiGigabyteBoundaries(){
        val gib=1024L*1024*1024
        assertEquals(4*1024*1024,NduTeraboxClient.chunkSizeFor(1))
        assertEquals(4*1024*1024,NduTeraboxClient.chunkSizeFor(4*gib))
        assertEquals(8*1024*1024,NduTeraboxClient.chunkSizeFor(4*gib+1))
        assertEquals(16*1024*1024,NduTeraboxClient.chunkSizeFor(8*gib+1))
        assertEquals(128*1024*1024,NduTeraboxClient.chunkSizeFor(128*gib))
    }

    @Test fun chunkUploadHostsMustBeInTrustedDomain(){
        assertEquals("jp-data.terabox.com",
            NduTeraboxClient.checkedUploadHost("jp-data.terabox.com"))
        for(host in listOf("terabox.com.evil.example","http://terabox.com",
                         "evil.example","127.0.0.1")){
            try{
                NduTeraboxClient.checkedUploadHost(host)
                fail("Accepted untrusted upload destination: "+host)
            }catch(expected:IllegalArgumentException){ }
        }
    }
}
