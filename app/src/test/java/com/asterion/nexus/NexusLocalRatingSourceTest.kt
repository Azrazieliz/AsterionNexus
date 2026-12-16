package com.asterion.nexus

import java.io.ByteArrayInputStream
import java.io.InputStream
import java.io.InterruptedIOException
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Test

class NexusLocalRatingSourceTest {
    private val opened=NexusDeviceRevision("device-revision:original",3,1000)
    private val replacement=NexusDeviceRevision("device-revision:replacement",3,2000)
    private val sha="ba7816bf8f01cfea414140de5dae2223b00361a396177a9cb410ff61f20015ad"

    @Test fun galleryListingBindsExactRevisionBeforeRating(){
        assertEquals(opened,NexusLocalRatingSource.bind(null,opened,3L,1000L))
        for(current in listOf(replacement,null)){
            assertThrows(IllegalStateException::class.java){
                NexusLocalRatingSource.bind(null,current,3L,1000L)
            }
            assertThrows(IllegalStateException::class.java){
                NexusLocalRatingSource.bind(opened,current,null,null)
            }
        }
        assertThrows(IllegalStateException::class.java){
            NexusLocalRatingSource.bind(null,replacement,null,1000L)
        }
        assertEquals(opened,NexusLocalRatingSource.bind(null,opened,null,null))
        assertEquals(null,NexusLocalRatingSource.bind(null,null,null,null))
    }

    @Test fun sameLengthReplacementBeforeRateOrRevokedGrantNeverOpensTheReplacement(){
        for(current in listOf(replacement,null)){
            var opens=0
            assertThrows(IllegalStateException::class.java){
                NexusLocalRatingSource.digest(opened,{current}){opens++;"xyz".byteInputStream()}
            }
            assertEquals(0,opens)
        }
    }

    @Test fun sameLengthReplacementDuringDigestCannotReturnARatingKey(){
        var version=opened
        val bytes=object:ByteArrayInputStream("abc".toByteArray()){
            override fun close(){super.close();version=replacement}
        }
        assertThrows(IllegalStateException::class.java){
            NexusLocalRatingSource.digest(opened,{version}){bytes}
        }
    }

    @Test fun changedExtentAndStalledSourcesFailClosed(){
        for(data in listOf("","ab","abcd")){
            assertThrows(IllegalStateException::class.java){
                NexusLocalRatingSource.digest(opened,{opened}){data.byteInputStream()}
            }
        }
        val stalled=object:InputStream(){
            override fun read():Int=error("Only buffered reads are expected")
            override fun read(b:ByteArray,off:Int,len:Int)=0
        }
        assertThrows(IllegalStateException::class.java){
            NexusLocalRatingSource.digest(opened,{opened}){stalled}
        }
    }

    @Test fun validSelectionAndOrdinaryLocalRatingUseContentNotLocationAsKey(){
        var inspections=0
        assertEquals(sha,NexusLocalRatingSource.digest(opened,{inspections++;opened}){"abc".byteInputStream()})
        assertEquals(2,inspections)
        assertEquals(sha,NexusLocalRatingSource.digest(null,{error("No persisted selection")}){"abc".byteInputStream()})
    }

    @Test fun closedRatingSheetNeverOpensQueuedInputOrContinuesHashing(){
        assertThrows(InterruptedIOException::class.java){
            NexusLocalRatingSource.digest(opened,{error("no query")},{false}){error("no open")}
        }
        var active=true
        var reads=0
        var closed=false
        val source=object:InputStream(){
            override fun read():Int=error("Only buffered reads are expected")
            override fun read(b:ByteArray,off:Int,len:Int):Int {
                reads++
                b[off]=1
                active=false
                return 1
            }
            override fun close(){closed=true}
        }
        assertThrows(InterruptedIOException::class.java){
            NexusLocalRatingSource.digest(opened,{opened},{active}){source}
        }
        assertEquals(1,reads)
        assertEquals(true,closed)
    }
}
