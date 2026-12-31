package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test

class NexusResponsiveMotionPagingTest{
    @Test fun exactPagedRowsPreserveAbsentRegionsAndSignedDoubleValues(){
        val row=arrayOfNulls<DoubleArray>(16)
        row[0]=doubleArrayOf(0.0,-0.0)
        row[3]=doubleArrayOf(-0.370781269,1.7539284)
        row[15]=doubleArrayOf(Math.PI,-Math.E)
        val wire=NexusResponsiveMotionPaging.encode(row)
        assertEquals(NexusResponsiveMotionPaging.ROW_BYTES,wire.size)
        val decoded=NexusResponsiveMotionPaging.decode(wire)
        for(i in row.indices){
            if(row[i]==null)assertNull(decoded[i])else{
                assertNotNull(decoded[i])
                assertEquals(row[i]!![0].toBits(),decoded[i]!![0].toBits())
                assertEquals(row[i]!![1].toBits(),decoded[i]!![1].toBits())
            }
        }
        assertArrayEquals(wire,NexusResponsiveMotionPaging.encode(decoded))
    }
}
