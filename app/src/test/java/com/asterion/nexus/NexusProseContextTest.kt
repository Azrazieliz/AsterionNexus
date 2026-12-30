package com.asterion.nexus

import com.asterion.nexus.NexusProseContext.Candidate
import java.nio.FloatBuffer
import org.junit.Assert.*
import org.junit.Test

class NexusProseContextTest {
    private val beam=listOf(Candidate("The star",listOf(1L),-0.4),Candidate("Hoshi",listOf(2L),-0.5))

    @Test fun scoresCurrentTokensAndEndNotTheSuppliedPrefix() {
        val rows=FloatBuffer.wrap(floatArrayOf(
            Float.NaN,Float.NaN,Float.NaN,
            0f,2f,0f,
            0f,0f,2f))
        fun score(next:List<Long>)=NexusProseContext.score(rows,3,2,next,stop={false})
        assertTrue(score(listOf(1L,2L))!! > score(listOf(1L,0L))!!)
        assertNull(score(listOf(1L)))
        assertNull(score(listOf(3L,0L)))
        assertNull(score(listOf(1L,2L,0L)))
        assertTrue(runCatching {
            NexusProseContext.score(rows,3,2,listOf(1L,2L),stop={true})
        }.exceptionOrNull() is InterruptedException)
    }

    @Test fun contextCanReorderButNotSubstituteOrFabricateCandidates() {
        val preferred=NexusProseContext.select("星",emptyMap(),beam){listOf(-1.0,-0.2)}
        assertEquals("Hoshi",preferred.english)
        assertEquals(2,preferred.compared)
        val fallback=NexusProseContext.select("星",emptyMap(),beam){listOf(-1.0)}
        assertEquals("The star",fallback.english)
        assertEquals(0,fallback.compared)
        assertEquals(fallback,NexusProseContext.select("星",emptyMap(),beam){listOf(Double.NaN,-0.2)})
    }

    @Test fun ownerTerminologyDisqualifiesAnOtherwiseBetterCandidateFirst() {
        val pick=NexusProseContext.select("星",mapOf("星" to "Hoshi"),beam){error("Only one valid choice")}
        assertEquals(NexusProseContext.Pick("Hoshi"),pick)
        assertTrue(runCatching {
            NexusProseContext.select("星",mapOf("星" to "Starfall"),beam){error("No valid choice")}
        }.isFailure)
        val a=NexusProseContext.Prior("key","星","Hoshi")
        assertNotEquals(a.fingerprint,a.copy(english="Star").fingerprint)
        assertNotEquals(a.fingerprint,a.copy(key="different").fingerprint)
    }
}
