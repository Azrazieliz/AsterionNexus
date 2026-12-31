package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Actual independent GLB byte observations, not a trained-model fixture. */
class NexusGeometryTrialObservationTest {
    private fun model(degenerate:Boolean=false):ByteBuffer {
        val json="""{"asset":{"version":"2.0"},"buffers":[{"byteLength":48}],"bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":36},{"buffer":0,"byteOffset":36,"byteLength":12}],"accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3"},{"bufferView":1,"componentType":5125,"count":3,"type":"SCALAR"}],"meshes":[{"primitives":[{"attributes":{"POSITION":0},"indices":1}]}],"nodes":[{"mesh":0}],"scenes":[{"nodes":[0]}],"scene":0}""".toByteArray()
        val n=(json.size+3) and -4;val b=ByteBuffer.allocate(12+8+n+8+48).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0x46546c67).putInt(2).putInt(b.capacity()).putInt(n).putInt(0x4e4f534a).put(json)
        repeat(n-json.size){b.put(32.toByte())};b.putInt(48).putInt(0x004e4942)
        for(v in floatArrayOf(0f,0f,0f,2f,0f,0f,0f,3f,0f))b.putFloat(v)
        b.putInt(0).putInt(1).putInt(if(degenerate)1 else 2);b.flip();return b
    }
    @Test fun actualCoordinatesAndFacesAreObserved(){
        val value=NexusGeometryTrialObservation.inspect(model(),{})
        assertEquals(3L,value.getLong("vertices"));assertEquals(1L,value.getLong("triangles"));assertEquals(3.0,value.getDouble("localSurfaceArea"),1e-8)
        assertEquals(0L,value.getLong("zeroAreaTriangles"));assertTrue(value.getBoolean("independentStructuralReadback"));assertFalse(value.getBoolean("artisticAcceptance"))
    }
    @Test fun actualLocalPrimitiveDefectSelectsOnlyItsNativeMechanismAndMatchedCorrection(){
        val old=NexusGeometryTrialObservation.inspect(model(true),{})
        val repaired=NexusGeometryTrialObservation.inspect(model(),{})
        val defect=checkNotNull(NexusGeometryLabDiagnosis.select(old))
        assertEquals(0,defect.getInt("node"));assertEquals(0,defect.getInt("mesh"));assertEquals(0,defect.getInt("primitive"))
        assertEquals("zero-area-face",defect.getString("defect"));assertEquals("surface-construction",defect.getString("family"))
        assertEquals(1L,defect.getLong("count"));assertEquals(1L,defect.getLong("opportunities"))
        assertNull(NexusGeometryLabDiagnosis.select(repaired))
        fun row(value:org.json.JSONObject)=org.json.JSONObject().put("sourceSha256","a".repeat(64)).put("seed","b".repeat(64))
            .put("sourceObservationDigest","c".repeat(64)).put("observation",value)
        val tested=NexusGeometryLabDiagnosis.compare(row(old),row(repaired),org.json.JSONObject().put("localDefect",defect))
        assertTrue(tested.getBoolean("noObservedRegression"));assertTrue(tested.getBoolean("focusedImprovement"));assertFalse(tested.getBoolean("qualityVerified"))
        val repeated=NexusGeometryLabDiagnosis.compare(row(old),row(old),org.json.JSONObject().put("localDefect",defect))
        assertFalse(repeated.getBoolean("focusedImprovement"))
    }
    @Test fun aStructurallyReadableDegenerateIsNotFakeQuality(){
        val value=NexusGeometryTrialObservation.inspect(model(true),{})
        assertEquals(1L,value.getLong("zeroAreaTriangles"));assertEquals(0.0,value.getDouble("localSurfaceArea"),0.0);assertFalse(value.getBoolean("artisticAcceptance"))
    }
    @Test fun ordinaryEditableReadbackAdmitsRealGeometryButRejectsCollapsedMesh(){
        val bytes=model().let{buffer->ByteArray(buffer.remaining()).also{buffer.get(it)}}
        val dir=java.nio.file.Files.createTempDirectory("nexus-editable-readback").toFile()
        try{
            val file=java.io.File(dir,"model.glb").canonicalFile
            file.writeBytes(bytes)
            val sha=NexusCorpusProtocol.hex(java.security.MessageDigest.getInstance("SHA-256").digest(bytes))
            val observed=NexusGeometryRetained.observeEditable(file,file.length(),sha,{})
            assertEquals(sha,observed.getString("artifactSha256"))
            assertEquals(1L,observed.getJSONObject("observation").getJSONObject("assemblyReadback").getLong("observedTriangles"))
            val broken=model(true).let{buffer->ByteArray(buffer.remaining()).also{buffer.get(it)}}
            file.writeBytes(broken)
            val brokenSha=NexusCorpusProtocol.hex(java.security.MessageDigest.getInstance("SHA-256").digest(broken))
            assertTrue(runCatching{NexusGeometryRetained.observeEditable(file,file.length(),brokenSha,{})}.isFailure)
        }finally{dir.deleteRecursively()}
    }
}
