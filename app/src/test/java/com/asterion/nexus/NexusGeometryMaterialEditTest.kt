package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusGeometryMaterialEditTest {
    @Test fun changingOneSurfaceKeepsSharedMaterialAndAllExistingGeometryReferences(){
        val source=JSONObject("""{"asset":{"version":"2.0"},"materials":[{"name":"shared","alphaMode":"BLEND","pbrMetallicRoughness":{"baseColorTexture":{"index":0},"metallicRoughnessTexture":{"index":1},"metallicFactor":0.2,"roughnessFactor":0.8},"normalTexture":{"index":2}}],"meshes":[{"primitives":[{"attributes":{"POSITION":0,"TEXCOORD_0":1,"JOINTS_0":2,"WEIGHTS_0":3},"material":0,"targets":[{"POSITION":4}]},{"attributes":{"POSITION":5},"material":0}]}],"skins":[{"joints":[1],"inverseBindMatrices":6}],"animations":[{"channels":[{"sampler":0,"target":{"node":1,"path":"rotation"}}]}],"textures":[{"source":0},{"source":1},{"source":2}]}""")
        val edited=NexusGeometryMaterialEdit.editedScene(source,NexusGeometryMaterialEdit.Edit(0,0,listOf(.2,.3,.4,.5),.7,.1))
        val before=source.getJSONArray("meshes").getJSONObject(0).getJSONArray("primitives")
        val after=edited.getJSONArray("meshes").getJSONObject(0).getJSONArray("primitives")
        assertEquals(0,before.getJSONObject(0).getInt("material"))
        assertEquals(1,after.getJSONObject(0).getInt("material"))
        assertTrue(NexusCorpusProtocol.same(before.getJSONObject(1),after.getJSONObject(1)))
        assertTrue(NexusCorpusProtocol.same(before.getJSONObject(0),JSONObject(after.getJSONObject(0).toString()).put("material",0)))
        val old=source.getJSONArray("materials").getJSONObject(0)
        val rows=edited.getJSONArray("materials");assertEquals(2,rows.length());assertTrue(NexusCorpusProtocol.same(old,rows.getJSONObject(0)))
        val new=rows.getJSONObject(1);val factors=new.getJSONObject("pbrMetallicRoughness")
        assertEquals("BLEND",new.getString("alphaMode"))
        assertEquals(.7,factors.getDouble("metallicFactor"),1e-8)
        assertEquals(.1,factors.getDouble("roughnessFactor"),1e-8)
        assertEquals(.5,factors.getJSONArray("baseColorFactor").getDouble(3),1e-8)
        assertEquals(0,factors.getJSONObject("baseColorTexture").getInt("index"))
        assertEquals(1,factors.getJSONObject("metallicRoughnessTexture").getInt("index"))
        assertEquals(2,new.getJSONObject("normalTexture").getInt("index"))
        for(key in listOf("skins","animations","textures"))assertEquals(source.getJSONArray(key).toString(),edited.getJSONArray(key).toString())
    }
    @Test fun aPreviouslyUnassignedPrimitiveGetsItsOwnEditableMaterial(){
        val source=JSONObject("""{"meshes":[{"primitives":[{"attributes":{"POSITION":0}},{"attributes":{"POSITION":1}}]}]}""")
        val edited=NexusGeometryMaterialEdit.editedScene(source,NexusGeometryMaterialEdit.Edit(0,1,listOf(1.0,1.0,1.0,1.0),0.0,0.5))
        val after=edited.getJSONArray("meshes").getJSONObject(0).getJSONArray("primitives")
        assertFalse(after.getJSONObject(0).has("material"));assertEquals(0,after.getJSONObject(1).getInt("material"))
        assertEquals(1,edited.getJSONArray("materials").length());assertFalse(source.has("materials"))
    }

    @Test fun interruptedCompleteRevisionIsReopenedWithoutRewritingItsGlb(){
        val source=JSONObject("""{"asset":{"version":"2.0"},"buffers":[{"byteLength":48}],"bufferViews":[{"buffer":0,"byteOffset":0,"byteLength":36},{"buffer":0,"byteOffset":36,"byteLength":12}],"accessors":[{"bufferView":0,"componentType":5126,"count":3,"type":"VEC3"},{"bufferView":1,"componentType":5125,"count":3,"type":"SCALAR"}],"materials":[{"pbrMetallicRoughness":{"metallicFactor":0.2}}],"meshes":[{"primitives":[{"attributes":{"POSITION":0},"indices":1,"material":0}]}],"nodes":[{"mesh":0}],"scenes":[{"nodes":[0]}],"scene":0}""")
        val dir=java.nio.file.Files.createTempDirectory("geometry-material-recover").toFile()
        fun write(file:java.io.File,scene:JSONObject,alterGeometry:Boolean=false){
            val raw=scene.toString().toByteArray();val n=(raw.size+3) and -4
            val b=java.nio.ByteBuffer.allocate(12+8+n+8+48).order(java.nio.ByteOrder.LITTLE_ENDIAN)
            b.putInt(0x46546c67).putInt(2).putInt(b.capacity()).putInt(n).putInt(0x4e4f534a).put(raw)
            repeat(n-raw.size){b.put(32.toByte())};b.putInt(48).putInt(0x004e4942)
            for(v in floatArrayOf(0f,0f,0f,if(alterGeometry)4f else 2f,0f,0f,0f,3f,0f))b.putFloat(v)
            b.putInt(0).putInt(1).putInt(2);file.writeBytes(b.array())
        }
        fun sha(file:java.io.File)=NexusCorpusProtocol.hex(java.security.MessageDigest.getInstance("SHA-256").digest(file.readBytes()))
        try{
            val original=java.io.File(dir,"original.glb").canonicalFile;val stage=java.io.File(dir,"material.part").canonicalFile
            write(original,source)
            val requested=NexusGeometryMaterialEdit.Edit(0,0,listOf(.2,.3,.4,1.0),.7,.1)
            val scene=NexusGeometryMaterialEdit.editedScene(source,requested)
            write(stage,scene)
            val before=stage.readBytes();val originalSha=sha(original)
            val recovered=NexusGeometryMaterialEdit.recoverExact(original,originalSha,stage,requested,{})
            assertEquals(sha(stage),recovered.sha);assertEquals(stage.length(),recovered.bytes);assertArrayEquals(before,stage.readBytes())
            assertEquals(originalSha,sha(original))
            assertTrue(runCatching{NexusGeometryMaterialEdit.recoverExact(original,originalSha,stage,requested.copy(metallic=.6),{})}.isFailure)
            write(stage,scene,true)
            assertTrue(runCatching{NexusGeometryMaterialEdit.recoverExact(original,originalSha,stage,requested,{})}.isFailure)
            stage.writeBytes(before.copyOf(before.size-4))
            assertTrue(runCatching{NexusGeometryMaterialEdit.recoverExact(original,originalSha,stage,requested,{})}.isFailure)
        }finally{dir.deleteRecursively()}
    }
    @Test fun materialCloneRetainsAnimatedAppearanceWithoutChangingSharedOriginalOrRig(){
        val source=JSONObject("""{"extensionsUsed":["KHR_animation_pointer"],"materials":[{"pbrMetallicRoughness":{"metallicFactor":0.2}},{}],"meshes":[{"primitives":[{"attributes":{"POSITION":0},"material":0},{"attributes":{"POSITION":1},"material":0}]}],"animations":[{"samplers":[{"input":0,"output":1,"interpolation":"LINEAR"},{"input":0,"output":2,"interpolation":"STEP"},{"input":0,"output":3}],"channels":[{"sampler":0,"target":{"path":"pointer","extensions":{"KHR_animation_pointer":{"pointer":"/materials/0/pbrMetallicRoughness/metallicFactor"}}}},{"sampler":1,"target":{"path":"pointer","extensions":{"KHR_animation_pointer":{"pointer":"/materials/1/emissiveFactor"}}}},{"sampler":2,"target":{"node":1,"path":"rotation"}}]}]}""")
        val edited=NexusGeometryMaterialEdit.editedScene(source,NexusGeometryMaterialEdit.Edit(0,0,listOf(.2,.3,.4,1.0),.7,.1))
        val before=source.getJSONArray("animations").getJSONObject(0)
        val after=edited.getJSONArray("animations").getJSONObject(0)
        val channels=after.getJSONArray("channels")
        assertEquals(4,channels.length())
        for(i in 0..2)assertTrue(NexusCorpusProtocol.same(before.getJSONArray("channels").getJSONObject(i),channels.getJSONObject(i)))
        assertEquals(before.getJSONArray("samplers").toString(),after.getJSONArray("samplers").toString())
        val clone=channels.getJSONObject(3)
        assertEquals(0,clone.getInt("sampler"))
        assertEquals("/materials/2/pbrMetallicRoughness/metallicFactor",clone.getJSONObject("target").getJSONObject("extensions").getJSONObject("KHR_animation_pointer").getString("pointer"))
        val editedPrimitives=edited.getJSONArray("meshes").getJSONObject(0).getJSONArray("primitives")
        assertEquals(2,editedPrimitives.getJSONObject(0).getInt("material"))
        assertEquals(0,editedPrimitives.getJSONObject(1).getInt("material"))
        assertEquals(3,before.getJSONArray("channels").length())
    }

}
