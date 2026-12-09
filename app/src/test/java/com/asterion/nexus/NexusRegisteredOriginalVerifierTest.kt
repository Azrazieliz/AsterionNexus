package com.asterion.nexus

import java.io.ByteArrayInputStream
import java.io.InterruptedIOException
import java.security.MessageDigest
import org.junit.Assert.*
import org.junit.Test

class NexusRegisteredOriginalVerifierTest {
    private val data="actual selected original".toByteArray(Charsets.UTF_8)
    private fun hash(algorithm:String,bytes:ByteArray)=NexusCorpusProtocol.hex(MessageDigest.getInstance(algorithm).digest(bytes))
    private fun verify(bytes:ByteArray=data,extent:Long=data.size.toLong(),sha:String=hash("SHA-256",data),
                       md5:String?=hash("MD5",data),stop:()->Boolean={false},boundary:()->Unit={}){
        NexusRegisteredOriginalVerifier.verify(extent,sha,md5,stop,{ByteArrayInputStream(bytes)},{},boundary)
    }
    @Test fun exactStreamAndBothSourceBoundaries(){
        var checks=0
        verify(boundary={checks++})
        assertEquals(2,checks)
        verify(md5=null)
    }
    @Test fun sameLengthChangedBytesCannotReuseRegisteredDigest(){
        val changed=data.copyOf().apply{this[0]=(this[0].toInt() xor 1).toByte()}
        assertEquals("INTEGRITY",(runCatching{verify(bytes=changed,md5=hash("MD5",changed))}.exceptionOrNull() as NexusCorpusProtocol.Denied).code)
    }
    @Test fun shortExtraAndWrongProviderChecksumFail(){
        for(block in listOf<()->Unit>({verify(bytes=data.copyOf(data.size-1))},
            {verify(bytes=data+1.toByte())},{verify(md5="0".repeat(32))})){
            assertEquals("INTEGRITY",(runCatching{block()}.exceptionOrNull() as NexusCorpusProtocol.Denied).code)
        }
    }
    @Test fun revisionChangeAfterReadingAndCancellationAreNotSuccess(){
        var checks=0
        assertTrue(runCatching{verify(boundary={if(++checks==2)throw NexusCorpusProtocol.Denied("STALE","changed")})}.isFailure)
        var polls=0
        assertTrue(runCatching{verify(stop={++polls>2})}.exceptionOrNull() is InterruptedIOException)
    }
}
