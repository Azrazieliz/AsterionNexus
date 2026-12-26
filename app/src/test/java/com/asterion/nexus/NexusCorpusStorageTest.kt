package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusCorpusStorageTest {
    @Test fun ordinaryDatabaseUsesActualExistingBytesAndFreeStorage(){
        val gib=1L shl 30
        assertEquals(12*gib,NexusCorpusStorage.capacity(3*gib,gib,8*gib))
        assertEquals(500_000L,NexusCorpusStorage.capacity(100_000,20_000,380_000))
        assertEquals(0L,NexusCorpusStorage.capacity(0,0,0))
    }
    @Test fun impossibleExtentDoesNotWrapIntoASmallGrant(){
        assertThrows(ArithmeticException::class.java){NexusCorpusStorage.capacity(Long.MAX_VALUE,1,0)}
        assertThrows(IllegalArgumentException::class.java){NexusCorpusStorage.capacity(1,0,-1)}
    }
}
