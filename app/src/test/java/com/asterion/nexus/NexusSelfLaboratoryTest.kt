package com.asterion.nexus

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.json.JSONArray
import org.junit.Assert.*
import org.junit.Test

class NexusSelfLaboratoryTest {
    @Test fun allAuthoredMeshesCrossRealIndependentGlbAdmission() {
        val models=NexusGeometryLabModels.families.map { family ->
            val model=NexusGeometryLabModels.build(family)
            val read=NexusGeometryTrialObservation.inspect(ByteBuffer.wrap(model.bytes),{})
            assertEquals(model.expectedVertices.toLong(),read.getLong("vertices"))
            assertEquals(model.expectedTriangles.toLong(),read.getLong("triangles"))
            assertEquals(read.getLong("triangles"),read.getLong("measuredTriangles"))
            assertEquals(0L,read.getLong("zeroAreaTriangles"))
            assertTrue(read.getDouble("localSurfaceArea")>0)
            assertEquals(1,read.getInt("embeddedImages"))
            assertEquals(1,read.getInt("riggedPrimitives"))
            assertEquals(1,read.getInt("uvPrimitives"))
            assertFalse(read.getBoolean("artisticAcceptance"))
            assertArrayEquals(model.bytes,NexusGeometryLabModels.build(family).bytes)
            model.bytes.contentHashCode()
        }
        assertEquals(models.size,models.distinct().size)
    }
    @Test fun acousticExercisesHaveSeparateFamiliesActualPcmAndNoClipping() {
        val learning=NexusVoiceLabSignals.constructionFamilies
        val testing=NexusVoiceLabSignals.sealedFamilies
        assertTrue(learning.toSet().intersect(testing.toSet()).isEmpty())
        val digests=(learning+testing).map { family ->
            val raw=NexusVoiceLabSignals.waveform(family,"round-1")
            val b=ByteBuffer.wrap(raw).order(ByteOrder.LITTLE_ENDIAN)
            assertEquals("RIFF",String(raw.copyOfRange(0,4)))
            assertEquals(48000,b.getInt(24))
            assertEquals(96000,b.getInt(40))
            var peak=0;var nonzero=0
            for(i in 44 until raw.size step 2){
                val v=kotlin.math.abs(b.getShort(i).toInt())
                peak=maxOf(peak,v);if(v>0)nonzero++
            }
            assertTrue("nonzero $family",nonzero>40000)
            assertTrue(peak in 1..32766)
            assertArrayEquals(raw,NexusVoiceLabSignals.waveform(family,"round-1"))
            assertFalse(raw.contentEquals(NexusVoiceLabSignals.waveform(family,"round-2")))
            raw.contentHashCode()
        }
        assertEquals(digests.size,digests.distinct().size)
    }
    @Test fun heldoutResultsRequireActualImprovementWithoutHiddenRegression() {
        fun a(vararg n:Double)=JSONArray(n.toList())
        assertTrue(NexusLabTestDecision.beneficial(a(1.0,2.0),a(.9,1.9)))
        assertFalse(NexusLabTestDecision.beneficial(a(1.0,2.0),a(.2,2.1)))
        assertFalse(NexusLabTestDecision.beneficial(a(1.0,2.0),a(1.0,2.0)))
        assertFalse(NexusLabTestDecision.beneficial(a(1.0),a(-.1)))
        assertFalse(NexusLabTestDecision.beneficial(a(1.0),a(.2,.3)))
    }
}
