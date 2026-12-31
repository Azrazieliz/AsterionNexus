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

    /** Actual dense and sparse POSITION targets in a valid embedded GLB. The
     * per-node weights override the mesh weights, before the rigid or skin
     * transform. A malformed sparse index cannot certify an editable model. */
    private fun modelWithMorphs(skinned:Boolean=false,badSparse:Boolean=false):ByteBuffer{
        val doc=org.json.JSONObject("""{"asset":{"version":"2.0"},"buffers":[{"byteLength":100}],"bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":36},{"buffer":0,"byteOffset":36,"byteLength":12},{"buffer":0,"byteOffset":48,"byteLength":36},{"buffer":0,"byteOffset":84,"byteLength":1},{"buffer":0,"byteOffset":88,"byteLength":12}],"accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3"},{"bufferView":1,"componentType":5125,"count":3,"type":"SCALAR"},{"bufferView":2,"componentType":5126,"count":3,"type":"VEC3"},{"componentType":5126,"count":3,"type":"VEC3","sparse":{"count":1,"indices":{"bufferView":3,"componentType":5121},"values":{"bufferView":4}}}],"meshes":[{"weights":[0.25,0.25],"primitives":[{"attributes":{"POSITION":0},"indices":1,"targets":[{"POSITION":2},{"POSITION":3}]}]}],"nodes":[{"mesh":0,"weights":[1.0,0.5],"scale":[2.0,3.0,1.0]}],"scenes":[{"nodes":[0]}],"scene":0}""")
        val binaryBytes=if(skinned)160 else 100
        if(skinned){
            doc.getJSONArray("buffers").getJSONObject(0).put("byteLength",binaryBytes)
            doc.getJSONArray("bufferViews").put(org.json.JSONObject("""{"buffer":0,"byteOffset":100,"byteLength":12}"""))
                .put(org.json.JSONObject("""{"buffer":0,"byteOffset":112,"byteLength":48}"""))
            doc.getJSONArray("accessors").put(org.json.JSONObject("""{"bufferView":5,"componentType":5121,"count":3,"type":"VEC4"}"""))
                .put(org.json.JSONObject("""{"bufferView":6,"componentType":5126,"count":3,"type":"VEC4"}"""))
            doc.getJSONArray("meshes").getJSONObject(0).getJSONArray("primitives").getJSONObject(0).getJSONObject("attributes")
                .put("JOINTS_0",4).put("WEIGHTS_0",5)
            doc.getJSONArray("nodes").getJSONObject(0).apply{remove("scale");put("skin",0)}
            doc.getJSONArray("nodes").put(org.json.JSONObject("""{"scale":[2.0,3.0,1.0]}"""))
            doc.getJSONArray("scenes").getJSONObject(0).getJSONArray("nodes").put(1)
            doc.put("skins",org.json.JSONArray().put(org.json.JSONObject("""{"joints":[1]}""")))
        }
        val json=doc.toString().toByteArray();val n=(json.size+3) and -4
        val b=ByteBuffer.allocate(12+8+n+8+binaryBytes).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0x46546c67).putInt(2).putInt(b.capacity()).putInt(n).putInt(0x4e4f534a).put(json)
        repeat(n-json.size){b.put(32.toByte())};b.putInt(binaryBytes).putInt(0x004e4942)
        for(v in floatArrayOf(0f,0f,0f,1f,0f,0f,0f,1f,0f))b.putFloat(v)
        b.putInt(0).putInt(1).putInt(2)
        for(v in floatArrayOf(0f,0f,0f,1f,0f,0f,0f,0f,0f))b.putFloat(v)
        b.put((if(badSparse)3 else 2).toByte());repeat(3){b.put(0.toByte())}
        b.putFloat(0f).putFloat(2f).putFloat(0f)
        if(skinned){repeat(12){b.put(0.toByte())};repeat(3){b.putFloat(1f).putFloat(0f).putFloat(0f).putFloat(0f)}}
        b.flip();return b
    }
    @Test fun activeMorphTargetPositionsAreAppliedBeforeRigidPlacementAndSkinning(){
        for(skinned in listOf(false,true)){
            val observed=NexusGeometryTrialObservation.inspect(modelWithMorphs(skinned),{},metadataBytes=1L shl 20,assemblyReadback=true)
            val actual=observed.getJSONObject("assemblyReadback")
            // Base local area is 1/2. Node weights produce vertices (2,0)
            // and (0,2); world or joint scale gives area (4*6)/2 = 12.
            assertEquals(0.5,observed.getDouble("localSurfaceArea"),1e-8)
            assertEquals(12.0,actual.getDouble("worldSurfaceArea"),1e-8)
            assertEquals(1L,actual.getLong("activeMorphPrimitives"))
            assertEquals(1L,actual.getLong("completeMorphPrimitives"))
            assertEquals(0L,actual.getLong("unmeasuredTriangles"))
            NexusGeometryRetained.checkEditableObservation(observed)
        }
    }
    @Test fun aSparseMorphOutsideItsVertexCountCannotBeAccepted(){
        assertTrue(runCatching{NexusGeometryTrialObservation.inspect(modelWithMorphs(badSparse=true),{},metadataBytes=1L shl 20,assemblyReadback=true)}.isFailure)
    }

    /** Actual sparse base positions, sparse indices and sparse skin weights;
     * a core accessor with no buffer view starts with implicit zero values. */
    private fun sparseBaseModel(vertexCount:Int=3):ByteBuffer{
        val doc=org.json.JSONObject("""{"asset":{"version":"2.0"},"buffers":[{"byteLength":84}],"bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":2},{"buffer":0,"byteOffset":4,"byteLength":24},{"buffer":0,"byteOffset":28,"byteLength":2},{"buffer":0,"byteOffset":30,"byteLength":2},{"buffer":0,"byteOffset":32,"byteLength":3},{"buffer":0,"byteOffset":36,"byteLength":48}],"accessors":[{"componentType":5126,"count":3,"type":"VEC3","sparse":{"count":2,"indices":{"bufferView":0,"componentType":5121},"values":{"bufferView":1}}},{"componentType":5121,"count":3,"type":"SCALAR","sparse":{"count":2,"indices":{"bufferView":2,"componentType":5121},"values":{"bufferView":3}}},{"componentType":5121,"count":3,"type":"VEC4"},{"componentType":5126,"count":3,"type":"VEC4","sparse":{"count":3,"indices":{"bufferView":4,"componentType":5121},"values":{"bufferView":5}}}],"meshes":[{"primitives":[{"attributes":{"POSITION":0,"JOINTS_0":2,"WEIGHTS_0":3},"indices":1}]}],"nodes":[{"mesh":0,"skin":0},{}],"skins":[{"joints":[1]}],"scenes":[{"nodes":[0,1]}],"scene":0}""")
        for(i in listOf(0,2,3))doc.getJSONArray("accessors").getJSONObject(i).put("count",vertexCount)
        val json=doc.toString().toByteArray();val n=(json.size+3) and -4
        val b=ByteBuffer.allocate(12+8+n+8+84).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0x46546c67).putInt(2).putInt(b.capacity()).putInt(n).putInt(0x4e4f534a).put(json)
        repeat(n-json.size){b.put(32.toByte())};b.putInt(84).putInt(0x004e4942)
        b.put(byteArrayOf(1,2,0,0))
        for(v in floatArrayOf(2f,0f,0f,0f,3f,0f))b.putFloat(v)
        b.put(byteArrayOf(1,2,1,2)).put(byteArrayOf(0,1,2,0))
        repeat(3){b.putFloat(1f).putFloat(0f).putFloat(0f).putFloat(0f)}
        b.flip();return b
    }
    @Test fun ordinaryQualificationReopensSparseBaseAndSkinRatherThanDroppingGeometry(){
        val observed=NexusGeometryTrialObservation.inspect(sparseBaseModel(),{},metadataBytes=1L shl 20,assemblyReadback=true)
        val assembly=observed.getJSONObject("assemblyReadback")
        assertEquals(3.0,observed.getDouble("localSurfaceArea"),1e-8)
        assertEquals(3.0,assembly.getDouble("worldSurfaceArea"),1e-8)
        assertEquals(1L,assembly.getLong("completeSkinPrimitives"))
        assertEquals(1L,assembly.getLong("completeWeightPrimitives"))
        NexusGeometryRetained.checkEditableObservation(observed)
    }
    @Test fun sparseLogicalExtentIsNotBoundedToPhysicalPayloadWhenStreamingQualification(){
        val sparse=sparseBaseModel(500)
        val actual=NexusGltfAdmission.inspectForQualification(sparse,sparse.remaining().toLong(),1L shl 20)
        assertTrue(actual.geometryBytes()>sparse.remaining())
        // Admission alone doesn't approve the remaining unweighted vertices.
        val measured=NexusGeometryTrialObservation.inspect(sparse,{},metadataBytes=1L shl 20,assemblyReadback=true)
        assertTrue(runCatching{NexusGeometryRetained.checkEditableObservation(measured)}.isFailure)
    }
    /** Match the portable native renderer's strip/fan expansion without
     * replacing the original index stream. Both represent the same
     * square as two individually indexed triangles. */
    private fun surface(mode:Int,indexed:Boolean):ByteBuffer{
        val doc=org.json.JSONObject("""{"asset":{"version":"2.0"},"buffers":[{"byteLength":48}],"bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":48}],"accessors":[{"bufferView":0,"componentType":5126,"count":4,"type":"VEC3"}],"meshes":[{"primitives":[{"attributes":{"POSITION":0}}]}],"nodes":[{"mesh":0}],"scenes":[{"nodes":[0]}],"scene":0}""")
        val primitive=doc.getJSONArray("meshes").getJSONObject(0).getJSONArray("primitives").getJSONObject(0)
        primitive.put("mode",mode)
        if(indexed){
            doc.getJSONArray("buffers").getJSONObject(0).put("byteLength",64)
            doc.getJSONArray("bufferViews").put(org.json.JSONObject("""{"buffer":0,"byteOffset":48,"byteLength":16}"""))
            doc.getJSONArray("accessors").put(org.json.JSONObject("""{"bufferView":1,"componentType":5125,"count":4,"type":"SCALAR"}"""))
            primitive.put("indices",1)
        }
        val payload=if(indexed)64 else 48
        val json=doc.toString().toByteArray();val n=(json.size+3) and -4
        val b=ByteBuffer.allocate(12+8+n+8+payload).order(ByteOrder.LITTLE_ENDIAN)
        b.putInt(0x46546c67).putInt(2).putInt(b.capacity()).putInt(n).putInt(0x4e4f534a).put(json)
        repeat(n-json.size){b.put(32.toByte())};b.putInt(payload).putInt(0x004e4942)
        val corners=if(mode==5)floatArrayOf(0f,0f,0f,1f,0f,0f,0f,1f,0f,1f,1f,0f)
            else floatArrayOf(0f,0f,0f,1f,0f,0f,1f,1f,0f,0f,1f,0f)
        for(v in corners)b.putFloat(v)
        if(indexed)for(v in 0..3)b.putInt(v)
        b.flip();return b
    }
    @Test fun ordinaryQualificationReopensIndexedAndImplicitTriangleStripsAndFans(){
        for(mode in 5..6)for(indexed in listOf(false,true)){
            val model=surface(mode,indexed)
            val observation=NexusGeometryTrialObservation.inspect(model,{},metadataBytes=1L shl 20,assemblyReadback=true,shapeReadback=true)
            assertEquals(2L,observation.getLong("triangles"))
            assertEquals(2L,observation.getLong("measuredTriangles"))
            assertEquals(0L,observation.getLong("unmeasuredPrimitives"))
            assertEquals(1.0,observation.getDouble("localSurfaceArea"),1e-8)
            assertEquals(1.0,observation.getJSONObject("assemblyReadback").getDouble("worldSurfaceArea"),1e-8)
            assertEquals(2L,observation.getJSONObject("worldShapeEvidence").getLong("observedFaces"))
            NexusGeometryRetained.checkEditableObservation(observation)
        }
    }

}
