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
}
