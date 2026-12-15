package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusAnimationMovieBudgetTest {
    @Test fun movieAdmissionCountsOnlyActualPendingWritesWithLongExtents(){
        assertEquals(1024L,NexusAnimationMovie.nextWriteBytes(0L,1024L))
        assertEquals((5L shl 30)+12288L,NexusAnimationMovie.nextWriteBytes(4096L,5L shl 30,8192L))
        assertThrows(ArithmeticException::class.java){
            NexusAnimationMovie.nextWriteBytes(Long.MAX_VALUE,1L,0L)
        }
    }
}
