package com.asterion.nexus

import java.io.ByteArrayOutputStream
import org.junit.Assert.*
import org.junit.Test

class NexusSelectionCacheTest {
    @Test fun clearingBeforeTheCachedSelectionIsReadInvalidatesThatRestore(){
        val observed=NexusSelectionRecord(slot="same folder",revision="pending read",pending=130)
        assertTrue(observed.keys.isEmpty())
        val cleared=observed.replaceKeys(emptyList())
        assertNotSame(observed,cleared) // A late worker's identity comparison must fail.
        assertNotEquals(observed.revision,cleared.revision)
        assertEquals(observed.slot,cleared.slot)
        assertEquals(0,cleared.pending)
        assertTrue(cleared.keys.isEmpty())
        assertSame(cleared,cleared.replaceKeys(emptyList()))
        val next=observed.replaceKeys(listOf("later choice"))
        assertEquals(listOf("later choice"),next.keys)
        assertEquals(0,next.pending)
        assertNotEquals(observed.revision,next.revision)
    }

    @Test fun exactOrderedRevisionsSurviveWithoutEnteringBinder(){
        val keys=(5000 downTo 1).map{"account/folder/本📚:$it"}+"x".repeat(70000)
        val contents=ByteArrayOutputStream().also{NexusSelectionCache.encode(it,"v1","current",keys)}.toByteArray()
        fun read(payload:ByteArray=contents,rev:String="v1",scope:String="current",n:Int=keys.size,budget:Long=32L shl 20)=
            NexusSelectionCache.decode(payload.inputStream(),rev,scope,n,payload.size.toLong(),budget)
        assertFalse(NexusFolderSelectionPolicy.fitsParcel(keys))
        assertEquals(keys,read())
        assertTrue(runCatching{read(rev="v2")}.isFailure)
        assertTrue(runCatching{read(scope="another")}.isFailure)
        assertTrue(runCatching{read(n=keys.size-1)}.isFailure)
        assertTrue(runCatching{read(contents.copyOf(contents.size-1))}.isFailure)
        assertTrue(runCatching{read(contents+byteArrayOf(0))}.isFailure)
        assertTrue(runCatching{read(budget=100L)}.isFailure)
        val changed=contents.clone()
        changed[changed.size-33]=(changed[changed.size-33].toInt() xor 1).toByte()
        assertTrue(runCatching{read(changed)}.isFailure)
    }
}
