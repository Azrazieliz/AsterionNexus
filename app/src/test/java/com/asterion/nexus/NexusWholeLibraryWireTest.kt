package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusWholeLibraryWireTest {
    private val w = NexusWholeLibraryWire
    private val id = "95422edc-2706-4bfc-a4da-616a79b01725"
    private val stamp = "a".repeat(64)

    private fun row(ordinal:Long): NexusWholeLibraryWire.Source {
        val hash=ordinal.toString(16).padStart(64,'a')
        val location=ordinal*2
        val pin=NexusLibraryLearningApproval.Pin(location,hash,1000L,"image/jpeg",
            "registered:2:"+location+":"+hash)
        return NexusWholeLibraryWire.Source(ordinal,pin,"Neutral image "+ordinal)
    }

    private fun header(count:Long,root:String)=NexusWholeLibraryWire.Manifest(id,"E01",stamp,count*2,1760000000000L,
        count,count*1000,NexusWholeLibraryWire.Omissions(0,0,0,0,0),128L shl 20,root)

    @Test fun noSixteenOrJsonRosterSizeCapInCanonicalApproval() {
        val count=300_001L
        val manifest=header(count,"b".repeat(64))
        assertEquals(4688L,manifest.pages)
        assertTrue(manifest.bytes().size<512)
        val signed=NexusWholeLibraryWire.Authority(manifest,"c".repeat(64),manifest.capturedAtUtcMs,
            manifest.capturedAtUtcMs+w.APPROVAL_WINDOW)
        val reopened=NexusWholeLibraryWire.Authority.read(signed.bytes())
        assertEquals(signed,reopened)
        assertEquals(count,reopened.manifest.eligibleCount)
        assertFalse(reopened.current(signed.expiresAt))
        assertThrows(IllegalArgumentException::class.java) {
            NexusWholeLibraryWire.Authority.read(signed.bytes()+byteArrayOf(0))
        }
    }

    @Test fun eachPageVerifiesAgainstOneOddLengthMerkleRoot() {
        val pages=(1L..130L).map(::row).chunked(w.PAGE_SIZE)
        val leaves=pages.mapIndexed { i,rows -> w.leaf(id,i.toLong(),rows) }
        val middle=listOf(w.parent(leaves[0],leaves[1]),w.parent(leaves[2],leaves[2]))
        val roster=header(130,w.parent(middle[0],middle[1]))
        val lookup=listOf(leaves,middle)
        for(i in pages.indices)
            assertTrue(w.verify(roster,i.toLong(),pages[i]) { level,position -> lookup[level][position.toInt()] })
        assertFalse(w.verify(roster,2,pages[2].map {
            it.copy(displayName=it.displayName+" changed")
        }) { level,position -> lookup[level][position.toInt()] })
        assertFalse(w.verify(roster,0,pages[0]) { level,position ->
            if(level==1)"d".repeat(64)else lookup[level][position.toInt()]
        })
        assertThrows(IllegalArgumentException::class.java) {
            w.verify(roster,0,pages[1]) { level,position -> lookup[level][position.toInt()] }
        }
        assertThrows(IllegalArgumentException::class.java) {
            w.verify(roster,2,pages[2].take(1)) { level,position -> lookup[level][position.toInt()] }
        }
    }

    @Test fun typedOmissionsAndExactSourceEditionAreBound() {
        val a=row(1)
        val b=a.copy(pin=a.pin.copy(length=a.pin.length+1))
        assertNotEquals(w.leaf(id,0,listOf(a)),w.leaf(id,0,listOf(b)))
        val base=header(1,w.leaf(id,0,listOf(a)))
        val omission=base.copy(omissions=NexusWholeLibraryWire.Omissions(0,1,0,0,0))
        assertFalse(base.bytes().contentEquals(omission.bytes()))
        assertThrows(IllegalArgumentException::class.java) {
            base.copy(omissions=NexusWholeLibraryWire.Omissions(0,2,0,0,0))
        }
    }
}
