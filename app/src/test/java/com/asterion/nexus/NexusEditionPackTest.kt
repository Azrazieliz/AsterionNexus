package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.RandomAccessFile
import java.io.ByteArrayOutputStream

class NexusEditionPackTest {
    @get:Rule val temporary = TemporaryFolder()
    private val first = ByteArray(67){ (3 + 17 * it).toByte() }
    private val zero = ByteArray(64)
    private val tail = "end".toByteArray()
    private val raw = first + first + zero + tail
    private fun path() = File(temporary.root,"chunks.pending").canonicalFile
    private fun pack(room:Long=170L) = NexusEditionPack.write(path(), raw.size.toLong(), room, 32L shl 20, {}){
        it.write(first);it.write(first);it.write(zero);it.write(tail)
        byteArrayOf(1)
    }
    @Test fun literalAndZeroRunsRemainReadableAcrossBufferBoundaries(){
        val p=pack()
        assertEquals(raw.size.toLong(),p.logical)
        assertEquals(70L,p.payload);assertEquals(118L,p.stored)
        assertEquals("nexus-verified-pack-runs/1",p.locator.getString("format"))
        assertFalse(File(path().path+".runs").exists())
        NexusEditionPack.Reader(path(),p).use { stream ->
            val buf=ByteArray(11)
            val output=ByteArrayOutputStream()
            while(true){
                val n=stream.read(buf,2,7)
                if(n<0)break
                assertTrue(n>0)
                output.write(buf,2,n)
            }
            assertArrayEquals(raw,output.toByteArray())
            assertEquals(-1,stream.read())
        }
    }
    @Test fun noReferenceCanReadItsOwnOrFuturePayload(){
        val p=pack()
        RandomAccessFile(path(),"rw").use{it.seek(p.payload+16);it.writeLong(p.payload)}
        assertTrue(runCatching{NexusEditionPack.Reader(path(),p).use{it.readBytes()}}.isFailure)
    }
    @Test fun evenStructurallyValidChangedIndexFailsReadback(){
        val p=pack()
        RandomAccessFile(path(),"rw").use{it.seek(p.payload+16);it.writeLong(-1L)}
        assertTrue(runCatching{NexusEditionPack.Reader(path(),p).use{it.readBytes()}}.isFailure)
    }
    @Test fun uniqueSourceRetainsLegacyDescriptor(){
        val p=NexusEditionPack.write(path(),67L,67L,32L shl 20,{}){it.write(first);byteArrayOf(1)}
        assertEquals(2,p.locator.length())
        assertEquals(67L,p.locator.getLong("bytes"))
        assertArrayEquals(first,path().readBytes())
    }
    @Test fun temporaryIndexAndCandidateRemainInsidePhysicalAdmission(){
        assertTrue(runCatching{pack(165)}.isFailure)
        assertFalse(File(path().path+".runs").exists())
        val budget=NexusPhoneBudget.Edition(8L shl 20,16L shl 20)
        assertEquals(3L shl 20,budget.physicalRoom(19L shl 20))
        assertTrue(runCatching{budget.physicalRoom(16L shl 20)}.isFailure)
        assertEquals(8L shl 20,budget.physicalRoom(30L shl 20))
    }
}
