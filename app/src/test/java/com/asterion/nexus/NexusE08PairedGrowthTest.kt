package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File

class NexusE08PairedGrowthTest {
    private fun seed():JSONObject {
        val root=listOf(File("src/main/assets/asterion"),File("app/src/main/assets/asterion")).first{it.isDirectory}
        return JSONObject(File(root,"recognition-library-graphs-v1.json").readText()).getJSONObject("architecture")
    }
    @Test fun physicalGrantSelectsOneActualDeepPairedResidualAndRetainsPriorRoster(){
        val arch=seed();val growth=checkNotNull(NexusE08PairedGrowth.choose(arch,1L shl 30,5L shl 30))
        assertEquals(1,growth.length());assertEquals(8L,growth.getJSONObject(0).getLong("factor"))
        assertTrue(growth.getJSONObject(0).getInt("width")>=2048)
        val ordinary=checkNotNull(NexusE08PairedGrowth.choose(arch,1L shl 30,5L shl 30,economical=true)).getJSONObject(0)
        assertEquals(2,ordinary.getInt("depth"));assertTrue(ordinary.getInt("width")<growth.getJSONObject(0).getInt("width"))
        assertNull(NexusE08PairedGrowth.choose(arch,1L shl 20,4L shl 20))
        val marker=JSONObject().put("schema","asterion.e08-paired-visual-growth/1").put("components",growth).put("empiricallyQualified",false)
        arch.getJSONObject("source").put(NexusE08PairedGrowth.FIELD,marker)
        assertNull(NexusE08PairedGrowth.choose(arch,1L shl 32,10L shl 30))
        assertTrue(NexusE08PairedGrowth.compatibleParent(null,marker))
        assertFalse(NexusE08PairedGrowth.compatibleParent(marker,marker))
        assertFalse(NexusE08PairedGrowth.compatibleParent(null,null))
        val later=JSONObject(marker.toString());later.getJSONArray("components").put(JSONObject().put("id","another"))
        assertTrue(NexusE08PairedGrowth.compatibleParent(marker,later))
    }
}
