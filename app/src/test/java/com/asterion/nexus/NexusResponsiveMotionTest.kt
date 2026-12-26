package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.*

class NexusResponsiveMotionTest {
    private fun tree():E04PivotTree{
        val b=ByteBuffer.allocate(3*38).order(ByteOrder.LITTLE_ENDIAN)
        fun node(parent:Int,x:Double){b.putShort((parent+1).toShort());b.putDouble(x);b.putDouble(0.0);b.putDouble(0.0)
            b.putFloat(-x.toFloat());b.putFloat(0f);b.putFloat(0f)}
        node(-1,0.0);node(0,1.0);node(0,-1.0)
        return E04PivotTree.read(b.array(),3)
    }
    private fun drivers()=JSONObject().apply{
        for(r in 1..2)for(c in 0..3){
            val id="r$r/$c"
            put(id,JSONObject().put("basis","responsive-state").put("effect","displacement")
                .put("frame","normalised-screen-xy-down").put("units","frame-fraction").put("target","screen/$r/$c")
                .put("response",JSONObject().put("initial",JSONArray(listOf(0.0,0.0)))))
        }
        put("coupled",JSONObject().put("basis","responsive-state").put("response",JSONObject().put("initial",JSONArray(listOf(0.0)))))
    }
    /** Independent analytic progression substituted only at the JNI boundary.
     * The actual Kotlin receiver must preserve every sample and carry the
     * complete state, even an unmapped coupled channel, across retries. */
    private fun run(tree:E04PivotTree,wind:Double,loop:Boolean=false,tamper:Boolean=false):Pair<NexusResponsiveMotion.Field,Int>{
        val d=drivers();val ctx=NexusResponsiveMotion.context(tree,9,8,JSONObject().put("context",JSONObject().put("wind",wind)))
        var calls=0
        val field=NexusResponsiveMotion.sample(d,ctx,9,8,loop){q->
            calls++
            val part=q.getJSONArray("segments").getJSONObject(0);val n=part.getInt("steps");val duration=part.getDouble("duration")
            if(n>2)error("E_RESOURCE: native work grant")
            val t=q.getDouble("start")
            val state=q.optJSONObject("initialState")?:JSONObject().apply{for(id in d.keys())put(id,d.getJSONObject(id).getJSONObject("response").getJSONArray("initial"))}
            val context=part.getJSONObject("context")
            val actualWind=context.getDouble("wind");assertEquals(wind,actualWind,0.0)
            assertEquals(3,context.getJSONObject("rig").getJSONArray("positions").length())
            val f=JSONArray()
            for(i in 0..n){val at=t+duration*i/n
                val x=NexusCorpusProtocol.copy(state)
                for(id in d.keys()){
                    val before=state.getJSONArray(id)
                    val value=if(id=="coupled")JSONArray(listOf(before.getDouble(0)+actualWind*duration*i/n))
                        else JSONArray(listOf(0.0,before.getDouble(1)+actualWind*duration*i/n*(when{ id.endsWith("0")->1; id.endsWith("3")->-1; else->0 })))
                    x.put(id,value)
                }
                if(tamper&&t>0&&i==0)x.put("coupled",JSONArray(listOf(99.0)))
                f.put(JSONObject().put("time",at).put("state",x))
            }
            JSONObject().put("scope","task-state").put("receiverModified",false).put("frames",f)
                .put("final",f.getJSONObject(n).getJSONObject("state"))
        }
        return field to calls
    }
    @Test fun exactClockAndCompleteStateDriveActualRigUnderDifferentSourceContext(){
        val t=tree();val (a,calls)=run(t,0.1);val (b,_)=run(t,0.2)
        assertTrue(calls>4)
        assertEquals(9,a.positions.size)
        assertNull(a.at(0,0.5,0.01))
        assertEquals(0.1,a.at(8,0.1,0.5)!![1],1e-10)
        val rig=E04Rig(3,"a".repeat(64))
        val x=NexusAnimationRigMotion.solveMotion(t,rig,emptyList(),9,8,false,listOf(a))
        val z=NexusAnimationRigMotion.solveMotion(t,rig,emptyList(),9,8,false,listOf(b))
        assertTrue(abs(x.rig.at(0,8)[2])>1.0)
        assertTrue(abs(z.rig.at(0,8)[2])>abs(x.rig.at(0,8)[2]))
        assertEquals(0.0,x.rig.at(0,0)[2],1e-10)
    }
    @Test fun anUnclosedResponseOrChangedStateCannotBecomeAnInventedCycle(){
        val t=tree()
        assertTrue(runCatching{run(t,0.1,loop=true)}.isFailure)
        assertTrue(runCatching{run(t,0.1,tamper=true)}.isFailure)
    }
}
