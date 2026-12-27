package com.asterion.nexus

import java.nio.ByteBuffer
import java.nio.ByteOrder
import org.junit.Assert.*
import org.junit.Test

class NexusArticulatedLabModelsTest {
    @Test fun eachIndependentFamilyHasTwoClosedWeightedPagesWithDistinctActualBranches(){
        val all=NexusGeometryLabModels.families.map{family->
            val model=NexusArticulatedLabModels.build(family)
            val proof=NexusGeometryTrialObservation.inspect(ByteBuffer.wrap(model.bytes),{})
            assertEquals(12,proof.getInt("vertices"))
            assertEquals(16,proof.getInt("measuredTriangles"))
            assertEquals(0,proof.getInt("zeroAreaTriangles"))
            assertEquals(2,proof.getInt("riggedPrimitives"))
            assertEquals(2,proof.getInt("materials"))
            val opened=NexusGltfAdmission.inspectForQualification(ByteBuffer.wrap(model.bytes),model.bytes.size.toLong(),model.bytes.size.toLong())
            val doc=opened.json()
            val bin=ByteBuffer.wrap(model.bytes,opened.offset(),opened.length()).slice().order(ByteOrder.LITTLE_ENDIAN)
            val parts=doc.getJSONArray("meshes").getJSONObject(0).getJSONArray("primitives")
            val skin=doc.getJSONArray("skins").getJSONObject(0)
            assertEquals(3,skin.getJSONArray("joints").length())
            val accessors=doc.getJSONArray("accessors")
            val views=doc.getJSONArray("bufferViews")
            fun offset(i:Int):Int{val a=accessors.getJSONObject(i);return views.getJSONObject(a.getInt("bufferView")).getInt("byteOffset")+a.optInt("byteOffset",0)}
            val palette0=offset(parts.getJSONObject(0).getJSONObject("attributes").getInt("JOINTS_0"))
            val palette1=offset(parts.getJSONObject(1).getJSONObject("attributes").getInt("JOINTS_0"))
            assertEquals(1,bin.get(palette0).toInt());assertEquals(2,bin.get(palette1).toInt())
            assertEquals(0,bin.get(palette0+1).toInt());assertEquals(0,bin.get(palette1+1).toInt())
            val inverse=offset(skin.getInt("inverseBindMatrices"))
            val nodes=doc.getJSONArray("nodes")
            assertEquals(-nodes.getJSONObject(2).getJSONArray("translation").getDouble(0),bin.getFloat(inverse+64+48).toDouble(),0.0)
            assertEquals(-nodes.getJSONObject(3).getJSONArray("translation").getDouble(0),bin.getFloat(inverse+128+48).toDouble(),0.0)
            java.security.MessageDigest.getInstance("SHA-256").digest(model.bytes).toList()
        }
        assertEquals(all.size,all.toSet().size)
    }
}
