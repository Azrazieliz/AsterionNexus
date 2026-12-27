package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import kotlin.math.*
import java.nio.ByteBuffer
import java.nio.ByteOrder

class NexusTemporalMotionTest{
    private fun drivers()=JSONObject().apply{
        for(r in 1..2)for(c in 0..3){
            put("h$r/$c",JSONObject().put("basis","harmonic").put("effect","displacement")
                .put("frame","normalised-screen-xy-down").put("units","frame-fraction").put("target","screen/$r/$c"))
        }
        put("finite",JSONObject().put("basis","finite-linear").put("effect","displacement")
            .put("frame","normalised-screen-xy-down").put("units","frame-fraction").put("target","screen/0/0"))
    }
    private fun native(d:JSONObject,q:JSONObject,tamper:Boolean=false):JSONObject{
        val times=q.getJSONArray("times")
        if(times.length()>2)error("E_RESOURCE: actual source result allowance")
        val rows=JSONArray()
        for(id in d.keys()){
            val source=d.getJSONObject(id);val samples=JSONArray()
            for(i in 0 until times.length()){
                val t=times.getDouble(i);val row=JSONObject().put("time",if(tamper)t+1 else t)
                if(id=="finite"&&(t<0.25||t>0.75))row.put("state","out-of-observation-support").put("value",JSONObject.NULL)
                else{
                    val dy=when{ id=="finite"->t*0.1;id.endsWith("0")->sin(2*PI*t)*0.1;id.endsWith("3")->-sin(2*PI*t)*0.1;else->0.0}
                    row.put("state",if(id=="finite")"supported-finite-motion" else "cyclic-motion").put("value",JSONArray(listOf(0.0,dy)))
                }
                samples.put(row)
            }
            rows.put(JSONObject().put("id",id).put("target",source.getString("target")).put("frame",source.getString("frame")).put("units",source.getString("units")).put("samples",samples))
        }
        return JSONObject().put("scope","task-state").put("receiverModified",false).put("drivers",rows)
    }
    @Test fun actualAuthoredTemporalFieldDirectlyEnactsTheE03RigWithoutVisualGuide(){
        val bytes=ByteBuffer.allocate(3*38).order(ByteOrder.LITTLE_ENDIAN)
        fun node(parent:Int,x:Double){
            bytes.putShort((parent+1).toShort());bytes.putDouble(x);bytes.putDouble(0.0);bytes.putDouble(0.0)
            bytes.putFloat(-x.toFloat());bytes.putFloat(0f);bytes.putFloat(0f)
        }
        node(-1,0.0);node(0,1.0);node(0,-1.0)
        val tree=E04PivotTree.read(bytes.array(),3);val d=drivers().apply{remove("finite")}
        val field=NexusResponsiveMotion.sampleTemporal(d,9,8,true){q->native(d,q)}
        val base=E04Rig(3,"a".repeat(64))
        val solved=NexusAnimationRigMotion.solveMotion(tree,base,emptyList(),9,8,true,listOf(field))
        assertTrue(abs(solved.rig.at(0,2)[2])>1.0)
        assertEquals(0.0,solved.rig.at(0,0)[2],1e-10);assertEquals(0.0,solved.rig.at(0,8)[2],1e-10)
        assertEquals(base.palette,solved.rig.palette)
    }
    @Test fun authoredFiniteAndCyclicDisplacementsUseEveryActualFrameWithoutInventingGaps(){
        val d=drivers();var calls=0
        val field=NexusResponsiveMotion.sampleTemporal(d,9,8,false){q->calls++;native(d,q)}
        assertTrue(calls>4);assertEquals(9,field.positions.size)
        assertNull(field.positions.first()[0]);assertNull(field.positions.last()[0])
        assertEquals(0.05,field.positions[4][0]!![1],1e-10)
        assertEquals(0.1,field.positions[2][4]!![1],1e-10)
        assertEquals(-0.1,field.positions[6][4]!![1],1e-10)
        assertTrue(runCatching{NexusResponsiveMotion.sampleTemporal(d,9,8,true){q->native(d,q)}}.isFailure)
        d.remove("finite")
        assertEquals(9,NexusResponsiveMotion.sampleTemporal(d,9,8,true){q->native(d,q)}.positions.size)
        assertTrue(runCatching{NexusResponsiveMotion.sampleTemporal(d,9,8,false){q->native(d,q,true)}}.isFailure)
    }
}
