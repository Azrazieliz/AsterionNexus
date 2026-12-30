package com.asterion.nexus

import java.io.File
import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusWritingWindowsTest {
    // Android JSONObject does not expose org.json's host-only similar().
    // Compare the entire tree, ignoring object key order but not array order,
    // so the test still catches any learned declaration/program changes.
    private fun sameJson(left:Any?,right:Any?):Boolean=when {
        left is JSONObject && right is JSONObject -> {
            val keys=left.keys().asSequence().toSet()
            keys==right.keys().asSequence().toSet() && keys.all{sameJson(left.get(it),right.get(it))}
        }
        left is JSONArray && right is JSONArray ->
            left.length()==right.length() && (0 until left.length()).all{sameJson(left.get(it),right.get(it))}
        left is Number && right is Number ->
            left.toString().toBigDecimal().compareTo(right.toString().toBigDecimal())==0
        left is JSONObject || right is JSONObject || left is JSONArray || right is JSONArray -> false
        else -> left==right
    }

    @Test fun customWindowPreservesEveryLearnedDeclarationAndTeachingProgram(){
        val file=File("src/main/assets/asterion/writing-graphs-v4.json").let{
            if(it.exists())it else File("app",it.path)
        }
        val original=JSONObject(file.readText()).getJSONObject("architecture")
        val edited=JSONObject(original.toString())
        val request=JSONObject().put("proposal",JSONObject().put("architecture",edited))
        NexusWritingWindows.remap(request,16384 to 4096)
        assertEquals(16384 to 4096,NexusWritingWindows.dimensions(request))
        assertTrue(sameJson(original.getJSONObject("parameters"),edited.getJSONObject("parameters")))
        val before=original.getJSONObject("programs");val after=edited.getJSONObject("programs")
        for(name in before.keys()){
            val old=before.getJSONObject(name);val next=after.getJSONObject(name)
            assertTrue(sameJson(old.getJSONObject("parameters"),next.getJSONObject("parameters")))
            if(name !in listOf("request-encoder","request-decoder"))assertTrue(sameJson(old,next))
        }
        assertEquals(16384,after.getJSONObject("request-decoder").getJSONObject("inputs")
            .getJSONObject("native_mask").getJSONArray("shape").getInt(3))
        assertTrue(edited.getJSONObject("limits").getLong("maximum_tensor_elements")>=16_777_216L)
        assertTrue(NexusWritingWindows.valid(65536 to 8192))
        assertFalse(NexusWritingWindows.valid(65535 to 8192))
    }
}
