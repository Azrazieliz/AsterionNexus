package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs

class NexusAnimationRigMotionTest {
    @Test fun generatedGuidesFollowTheFullRequestedActionClock(){
        assertEquals(24 to 34560,NexusAnimationRigGuide.guideClock(34560,24,false))
        assertEquals(24 to 17280,NexusAnimationRigGuide.guideClock(34560,24,true))
        assertEquals(60 to 600,NexusAnimationRigGuide.guideClock(600,60,false))
        assertEquals(240 to 240,NexusAnimationRigGuide.guideClock(480,480,false))
    }
    @Test fun preparedRigTakeCannotBeDetachedFromItsOriginalRequest(){
        val request=JSONObject().put("pendingRig",JSONObject().put("model","bound"))
        val hash=NexusCorpusProtocol.digest(request);val key="a".repeat(64)
        val row=JSONObject().put("request",request).put("requestDigest",hash)
        assertNull(NexusAnimationStudioJobs.takeKey(row))
        val prepared=JSONObject().put("take",key).put("requestDigest",hash);prepared.put("receipt",NexusCorpusProtocol.digest(prepared))
        row.put("preparedTake",prepared);assertEquals(key,NexusAnimationStudioJobs.takeKey(row))
        prepared.put("take","b".repeat(64));assertTrue(runCatching{NexusAnimationStudioJobs.takeKey(row)}.isFailure)
    }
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
    @Test fun selectedMotionStrengthAndRootTravelCooperateWithTheActualRig(){
        val b=ByteBuffer.allocate(3*38).order(ByteOrder.LITTLE_ENDIAN)
        fun node(parent:Int,x:Double){b.putShort((parent+1).toShort());b.putDouble(x);b.putDouble(0.0);b.putDouble(0.0)
            b.putFloat(-x.toFloat());b.putFloat(0f);b.putFloat(0f)}
        node(-1,0.0);node(0,1.0);node(0,-1.0)
        val tree=E04PivotTree.read(b.array(),3)
        val frames=JSONArray()
        repeat(4){val row=JSONArray();repeat(16){k->row.put(JSONArray(listOf(0.02,when(k%4){0->0.06;3->-0.06;else->0.0})))};frames.put(row)}
        fun rule(strength:Double)=JSONObject().put("strength",strength).put("model",JSONObject().put("kind","Motion").put("fps",12).put("tracks",frames))
        val rig=E04Rig(3,"a".repeat(64))
        val full=NexusAnimationRigMotion.solveMotion(tree,rig,listOf(rule(1.0)),12,12,false)
        val quarter=NexusAnimationRigMotion.solveMotion(tree,rig,listOf(rule(0.25)),12,12,false)
        assertEquals(0.08,full.rootScreen.last()[0],1e-8)
        assertEquals(0.02,quarter.rootScreen.last()[0],1e-8)
        assertTrue(abs(quarter.rig.at(0,11)[2])<abs(full.rig.at(0,11)[2]))
        val surface=E04Surface("00000000-0000-0000-0000-000000000001","output-0.glb",64,"a".repeat(64),
            "00000000-0000-0000-0000-000000000002","b".repeat(64),"c".repeat(64),
            id="00000000-0000-0000-0000-000000000003")
        val solved=NexusAnimationRigMotion.placed(surface,quarter,2.0)
        assertEquals(surface.from[0]+0.02*surface.from[3]/0.8,solved.to[0],1e-8)
        assertEquals(surface.from[2],solved.to[2],0.0)
        assertEquals(quarter.rig,solved.skin)
        assertTrue(solved.keys.isEmpty())
        assertFalse(solved.ease)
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
    @Test fun anOccludedLimbResumesObservedMotionAndTranslationCanStandAlone(){
        val b=ByteBuffer.allocate(2*38).order(ByteOrder.LITTLE_ENDIAN)
        fun node(parent:Int,x:Double){b.putShort((parent+1).toShort());b.putDouble(x);b.putDouble(0.0);b.putDouble(0.0)
            b.putFloat(-x.toFloat());b.putFloat(0f);b.putFloat(0f)}
        node(-1,0.0);node(0,1.0);val tree=E04PivotTree.read(b.array(),2)
        fun rule(gap:Boolean):JSONObject{
            val rows=JSONArray()
            repeat(4){i->val row=JSONArray();repeat(16){k->
                if(gap&&i==1&&k%4==3)row.put(JSONObject.NULL)
                else row.put(JSONArray(listOf(0.01,if(gap&&k%4==3&&i>=2)-0.07 else 0.0)))
            };rows.put(row)}
            return JSONObject().put("strength",1.0).put("model",JSONObject().put("kind","Motion").put("fps",12).put("tracks",rows))
        }
        val rig=E04Rig(2,"a".repeat(64))
        val solved=NexusAnimationRigMotion.solveMotion(tree,rig,listOf(rule(true)),5,12,false)
        assertEquals(0.0,solved.rig.at(0,2)[2],1e-8)
        assertTrue(abs(solved.rig.at(0,4)[2])>5.0)
        assertEquals(0.04,solved.rootScreen.last()[0],1e-8)
        val pure=NexusAnimationRigMotion.solveMotion(tree,rig,listOf(rule(false)),5,12,false)
        assertEquals(0.04,pure.rootScreen.last()[0],1e-8)
        assertTrue(pure.rig.keys.all{key->key.angles.all{abs(it)<1e-8}})
    }
}
