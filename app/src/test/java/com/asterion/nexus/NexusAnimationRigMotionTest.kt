package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

class NexusAnimationRigMotionTest {
    @Test fun differentialObservedMotionDerivesParentLocalRotationWithoutManualKeys(){
        // Verified palette format: root at rest, two separated children.
        val b=ByteBuffer.allocate(3*38).order(ByteOrder.LITTLE_ENDIAN)
        fun node(parent:Int,x:Double,y:Double){
            b.putShort((parent+1).toShort());b.putDouble(x);b.putDouble(y);b.putDouble(0.0)
            b.putFloat(-x.toFloat());b.putFloat(-y.toFloat());b.putFloat(0f)
        }
        node(-1,0.0,0.0);node(0,1.0,0.0);node(0,-1.0,0.0)
        val tree=E04PivotTree.read(b.array(),3)
        val frames=JSONArray()
        repeat(4){val row=JSONArray();repeat(16){k->
            val dx=0.0;val dy=when(k%4){0->0.06;3->-0.06;else->0.0}
            row.put(JSONArray(listOf(dx,dy)))
        };frames.put(row)}
        val rule=JSONObject().put("strength",1.0).put("model",JSONObject().put("kind","Motion").put("fps",12).put("tracks",frames))
        val rig=E04Rig(3,"a".repeat(64))
        val solved=NexusAnimationRigMotion.solve(tree,rig,listOf(rule),12,12,false)
        assertTrue(solved.keys.any{it.joint==0&&abs(it.angles[2])>1.0})
        assertTrue(solved.keys.all{it.angles[0]==0.0&&it.angles[1]==0.0})
        assertEquals(0.0,solved.at(0,0)[2],1e-8)
        assertTrue(abs(solved.at(0,11)[2])>abs(solved.at(0,1)[2]))
        assertEquals(rig.palette,solved.palette)
    }
    @Test fun nonPlanarRestLengthsResolveObservedForeshorteningIntoSpatialRotation(){
        val b=ByteBuffer.allocate(2*38).order(ByteOrder.LITTLE_ENDIAN)
        fun node(parent:Int,x:Double,y:Double,z:Double){b.putShort((parent+1).toShort());b.putDouble(x);b.putDouble(y);b.putDouble(z);b.putFloat(-x.toFloat());b.putFloat(-y.toFloat());b.putFloat(-z.toFloat())}
        node(-1,0.0,0.0,0.0);node(0,1.0,0.0,1.0)
        val tree=E04PivotTree.read(b.array(),2);val observations=JSONArray()
        repeat(4){val row=JSONArray();repeat(16){k->row.put(JSONArray(listOf(if(k%4>=2)-0.045 else 0.045,0.0)))};observations.put(row)}
        val law=JSONObject().put("strength",1.0).put("model",JSONObject().put("kind","Motion").put("fps",12).put("tracks",observations))
        val solved=NexusAnimationRigMotion.solve(tree,E04Rig(2,"b".repeat(64)),listOf(law),12,12,false)
        assertTrue(solved.keys.any{it.joint==0&&abs(it.angles[1])>1.0})
        assertEquals(0.0,solved.at(0,0)[1],1e-8)
    }
}
