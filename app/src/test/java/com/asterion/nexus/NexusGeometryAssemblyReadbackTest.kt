package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder

/** Actual GLB bytes through the production admission/readback, not native
 * E03 quality assertions. Mutations independently expose known defects. */
class NexusGeometryAssemblyReadbackTest {
    private fun change(original:ByteArray,edit:(JSONObject,ByteArray)->ByteArray):ByteBuffer{
        val b=ByteBuffer.wrap(original).order(ByteOrder.LITTLE_ENDIAN)
        b.position(12);val size=b.int;b.int
        val metadata=ByteArray(size);b.get(metadata);val doc=JSONObject(String(metadata,Charsets.UTF_8));val extent=b.int;b.int
        val bin=ByteArray(extent);b.get(bin)
        val data=edit(doc,bin);doc.getJSONArray("buffers").getJSONObject(0).put("byteLength",data.size)
        val text=doc.toString().toByteArray();val padded=(text.size+3) and -4
        require(data.size%4==0)
        return ByteBuffer.allocate(28+padded+data.size).order(ByteOrder.LITTLE_ENDIAN).apply{
            putInt(0x46546c67);putInt(2);putInt(capacity());putInt(padded);putInt(0x4e4f534a);put(text)
            repeat(padded-text.size){put(32.toByte())};putInt(data.size);putInt(0x004e4942);put(data);flip()
        }
    }
    private fun read(buffer:ByteBuffer)=NexusGeometryTrialObservation.inspect(buffer,{},maximumBytes=buffer.remaining().toLong(),
        metadataBytes=buffer.remaining().toLong(),assemblyReadback=true)
    private fun defects(value:JSONObject,kind:String):Long{
        val rows=value.getJSONArray("localDefects")
        return (0 until rows.length()).map(rows::getJSONObject).filter{it.getString("defect")==kind}.sumOf{it.getLong("count")}
    }
    @Test fun nondegenerateLocalFacesCanCollapseInActualSceneHierarchy(){
        val raw=NexusGeometryLabModels.buildStatic("ellipsoid",16).bytes
        val old=read(change(raw){doc,bytes->
            val nodes=doc.getJSONArray("nodes")
            nodes.put(JSONObject().put("scale",JSONArray(listOf(0,0,0))).put("children",JSONArray(listOf(0))))
            doc.getJSONArray("scenes").getJSONObject(0).put("nodes",JSONArray(listOf(1)));bytes})
        assertEquals(0L,old.getLong("zeroAreaTriangles"))
        assertTrue(defects(old,"world-transform-collapsed-face")>0)
        assertEquals(0.0,old.getJSONObject("assemblyReadback").getDouble("worldSurfaceArea"),0.0)
        val repaired=read(ByteBuffer.wrap(raw))
        assertEquals(0L,defects(repaired,"world-transform-collapsed-face"))
        assertTrue(repaired.getJSONObject("assemblyReadback").getDouble("worldSurfaceArea")>0)
        assertTrue(NexusGeometryOriginalPreservation.compare(old,repaired).getBoolean("preserved"))
    }
    @Test fun actualDefaultSkinCanCollapseOtherwiseSoundSurface(){
        val raw=NexusGeometryLabModels.build("capsule",16).bytes
        val old=read(change(raw){doc,bytes->
            doc.getJSONArray("nodes").getJSONObject(1).put("scale",JSONArray(listOf(0,0,0)));bytes})
        assertEquals(0L,old.getLong("zeroAreaTriangles"))
        assertTrue(defects(old,"default-skin-collapsed-face")>0)
        assertEquals(1L,old.getJSONObject("assemblyReadback").getLong("completeSkinPrimitives"))
        val good=read(ByteBuffer.wrap(raw))
        assertEquals(0L,defects(good,"default-skin-collapsed-face"))
        assertTrue(good.getJSONObject("assemblyReadback").getDouble("worldSurfaceArea")>0)
    }
    @Test fun multipleActualWeightSetsAndTextureBindingsRemainEditable(){
        val raw=NexusGeometryLabModels.build("capsule",16).bytes
        val value=read(change(raw){doc,bytes->
            val attrs=doc.getJSONArray("meshes").getJSONObject(0).getJSONArray("primitives").getJSONObject(0).getJSONObject("attributes")
            val access=doc.getJSONArray("accessors");val views=doc.getJSONArray("bufferViews")
            val original=access.getJSONObject(attrs.getInt("WEIGHTS_0"))
            attrs.put("JOINTS_1",attrs.getInt("JOINTS_0")).put("WEIGHTS_1",attrs.getInt("WEIGHTS_0"))
            val count=original.getInt("count");val empty=ByteArray(count*16)
            val index=views.length();views.put(JSONObject().put("buffer",0).put("byteOffset",bytes.size).put("byteLength",empty.size))
            val weight=JSONObject(original.toString()).put("bufferView",index);attrs.put("WEIGHTS_0",access.length());access.put(weight)
            bytes+empty})
        assertEquals(0L,defects(value,"unweighted-skinned-vertex"))
        assertEquals(1L,value.getJSONObject("assemblyReadback").getLong("completeWeightPrimitives"))
        val missing=read(change(raw){doc,bytes->
            doc.getJSONArray("meshes").getJSONObject(0).getJSONArray("primitives").getJSONObject(0).getJSONObject("attributes").remove("TEXCOORD_0");bytes})
        assertTrue(defects(missing,"unbound-texture-coordinate")>0)
        assertFalse(NexusGeometryOriginalPreservation.compare(value,missing).getBoolean("preserved"))
        val partial=JSONObject(value.toString()).put("riggedPrimitives",0)
        assertFalse(NexusGeometryOriginalPreservation.compare(value,partial).getBoolean("preserved"))
    }
    @Test fun improvedWorstPrimitiveCannotHideNewlyDamagedPrimitive(){
        fun observed(a:Int,b:Int)=JSONObject().put("localMeasuredOpportunities",JSONArray().put(JSONObject()
            .put("defect","world-transform-collapsed-face").put("count",a).put("opportunities",10)).put(JSONObject()
            .put("defect","world-transform-collapsed-face").put("count",b).put("opportunities",10)))
        val prior=observed(8,0)
        assertFalse(NexusGeometryOriginalPreservation.compare(prior,observed(4,3)).getBoolean("preserved"))
        assertTrue(NexusGeometryOriginalPreservation.compare(prior,observed(4,0)).getBoolean("preserved"))
    }
    @Test fun oldObservationContractRemainsUnchangedAndUnmeasuredIsNotImprovement(){
        val raw=NexusGeometryLabModels.buildStatic("ellipsoid",16).bytes
        val before=read(ByteBuffer.wrap(raw))
        val legacy=NexusGeometryTrialObservation.inspect(ByteBuffer.wrap(raw),{})
        assertFalse(legacy.has("assemblyReadback"))
        assertFalse(NexusGeometryOriginalPreservation.compare(before,legacy).getBoolean("preserved"))
        val changed=JSONObject(before.toString()).apply{getJSONObject("assemblyReadback").put("completePrimitives",0)}
        assertFalse(NexusGeometryOriginalPreservation.compare(before,changed).getBoolean("preserved"))
    }
}
