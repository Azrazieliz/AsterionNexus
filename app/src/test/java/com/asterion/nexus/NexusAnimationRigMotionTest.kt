package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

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
    @Test fun nonPlanarBranchedActionReconcilesObservedDescendantPositionsWithoutChangingBoneLengths(){
        val b=ByteBuffer.allocate(5*38).order(ByteOrder.LITTLE_ENDIAN)
        val rest=listOf(doubleArrayOf(0.0,0.0,0.0),doubleArrayOf(1.0,0.0,0.5),doubleArrayOf(-1.0,0.0,0.5),
            doubleArrayOf(2.0,0.0,1.0),doubleArrayOf(-2.0,0.0,1.0))
        val parents=intArrayOf(-1,0,0,1,2)
        for(i in rest.indices){val parent=parents[i];b.putShort((parent+1).toShort())
            for(d in 0..2)b.putDouble(rest[i][d]-(if(parent<0)0.0 else rest[parent][d]))
            for(d in 0..2)b.putFloat(-rest[i][d].toFloat())}
        val tree=E04PivotTree.read(b.array(),5)
        val fields=listOf(doubleArrayOf(-0.02,0.07),doubleArrayOf(0.02,-0.05),doubleArrayOf(-0.015,0.035),doubleArrayOf(0.03,0.06))
        val rows=JSONArray()
        repeat(3){val row=JSONArray();repeat(16){k->row.put(JSONArray(fields[k%4].toList()))};rows.put(row)}
        val law=JSONObject().put("strength",1.0).put("model",JSONObject().put("kind","Motion").put("fps",12).put("tracks",rows))
        val solved=NexusAnimationRigMotion.solveMotion(tree,E04Rig(5,"a".repeat(64)),listOf(law),4,12,false)
        val target=rest.map{doubleArrayOf(0.5+it[0]/4*0.8,0.5-it[1]/4*0.8)}
        repeat(3){for(p in target){
            val x=(p[0]*4-0.5).coerceIn(0.0,3.0);val i=floor(x).toInt();val q=x-i
            for(d in 0..1)p[d]+=fields[i][d]*(1-q)+fields[(i+1).coerceAtMost(3)][d]*q
        }}
        fun mul(a:Array<DoubleArray>,z:Array<DoubleArray>)=Array(3){i->DoubleArray(3){j->(0..2).sumOf{k->a[i][k]*z[k][j]}}}
        fun transform(a:Array<DoubleArray>,v:DoubleArray)=DoubleArray(3){i->(0..2).sumOf{k->a[i][k]*v[k]}}
        fun rotation(angles:List<Double>):Array<DoubleArray>{
            val(x,y,z)=angles.map{it*PI/180}
            return mul(mul(arrayOf(doubleArrayOf(cos(z),-sin(z),0.0),doubleArrayOf(sin(z),cos(z),0.0),doubleArrayOf(0.0,0.0,1.0)),
                arrayOf(doubleArrayOf(cos(y),0.0,sin(y)),doubleArrayOf(0.0,1.0,0.0),doubleArrayOf(-sin(y),0.0,cos(y)))),
                arrayOf(doubleArrayOf(1.0,0.0,0.0),doubleArrayOf(0.0,cos(x),-sin(x)),doubleArrayOf(0.0,sin(x),cos(x))))
        }
        val world=ArrayList<Array<DoubleArray>>();val actual=ArrayList<DoubleArray>()
        for(i in rest.indices){val p=parents[i];val q=rotation(solved.rig.at(i,3))
            if(p<0){world.add(q);actual.add(doubleArrayOf(0.0,0.0,0.0))}
            else{world.add(mul(world[p],q));val d=transform(world[p],DoubleArray(3){k->rest[i][k]-rest[p][k]});actual.add(DoubleArray(3){k->actual[p][k]+d[k]})}
        }
        val error=actual.indices.sumOf{i->(actual[i][0]-(target[i][0]-target[0][0])*5).pow(2)+(actual[i][1]+(target[i][1]-target[0][1])*5).pow(2)}
        // The old isolated child-ray solve on these exact data had 0.908347
        // squared projected error. Verify actual forward poses, not proposed
        // angle deltas or the optimizer's own reported residual.
        assertTrue(error<0.7)
        for(i in 1 until rest.size){
            val parent=parents[i]
            fun distance(a:DoubleArray,z:DoubleArray)=sqrt(a.indices.sumOf{d->(a[d]-z[d]).pow(2)})
            assertEquals(distance(rest[i],rest[parent]),distance(actual[i],actual[parent]),1e-8)
        }
    }
}
