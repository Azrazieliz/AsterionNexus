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
    @Test fun actualChangingAuthoredEnvironmentSplitsBetweenVideoFramesAndCarriesCoupledState(){
        val t=tree();val d=drivers();val context=NexusResponsiveMotion.context(t,9,8,JSONObject().put("context",JSONObject().put("wind",0.2).put("constant",7)))
        val timeline=JSONObject().put("schema","asterion.motion-context-timeline/1").put("events",JSONArray()
            .put(JSONObject().put("time",0.3).put("context",JSONObject().put("wind",-0.1)))
            .put(JSONObject().put("time",0.625).put("context",JSONObject().put("wind",0.4))))
        val boundaries=mutableListOf<Pair<Double,Double>>()
        val field=NexusResponsiveMotion.sample(d,context,9,8,false,timeline=timeline){q->
            val part=q.getJSONArray("segments").getJSONObject(0);val n=part.getInt("steps")
            if(n>2)error("E_RESOURCE: native context work grant")
            val start=q.getDouble("start");val duration=part.getDouble("duration");val end=start+duration
            val actual=part.getJSONObject("context");val wind=actual.getDouble("wind")
            assertEquals(7,actual.getInt("constant"));assertEquals(3,actual.getJSONObject("rig").getJSONArray("positions").length())
            assertTrue(!(start<0.3&&end>0.3+1e-13));assertTrue(!(start<0.625&&end>0.625+1e-13))
            boundaries.add(start to end)
            val prior=q.optJSONObject("initialState")?:JSONObject().apply{for(id in d.keys())put(id,d.getJSONObject(id).getJSONObject("response").getJSONArray("initial"))}
            val f=JSONArray()
            for(i in 0..n){
                val dt=duration*i/n;val state=NexusCorpusProtocol.copy(prior)
                for(id in d.keys()){
                    val x=prior.getJSONArray(id)
                    state.put(id,if(id=="coupled")JSONArray(listOf(x.getDouble(0)+wind*dt))else
                        JSONArray(listOf(0.0,x.getDouble(1)+wind*dt*(when{ id.endsWith("0")->1; id.endsWith("3")->-1;else->0 }))))
                }
                f.put(JSONObject().put("time",start+dt).put("state",state))
            }
            JSONObject().put("scope","task-state").put("receiverModified",false).put("frames",f).put("final",f.getJSONObject(n).getJSONObject("state"))
        }
        assertEquals(9,field.positions.size);assertTrue(boundaries.any{abs(it.second-0.3)<1e-13});assertTrue(boundaries.any{abs(it.first-0.3)<1e-13})
        assertEquals(0.0525,field.at(3,0.1,0.5)!![1],1e-10)
        assertEquals(0.1775,field.at(8,0.1,0.5)!![1],1e-10)
        val solved=NexusAnimationRigMotion.solveMotion(t,E04Rig(3,"a".repeat(64)),emptyList(),9,8,false,listOf(field))
        assertTrue(abs(solved.rig.at(0,8)[2])>abs(solved.rig.at(0,3)[2]))
        timeline.getJSONArray("events").getJSONObject(0).getJSONObject("context").put("rig",JSONObject())
        assertTrue(runCatching{NexusResponsiveMotion.sample(d,context,9,8,false,timeline=timeline){error("must not invoke")}}.isFailure)
    }
    @Test fun anUnclosedResponseOrChangedStateCannotBecomeAnInventedCycle(){
        val t=tree()
        assertTrue(runCatching{run(t,0.1,loop=true)}.isFailure)
        assertTrue(runCatching{run(t,0.1,tamper=true)}.isFailure)
    }
}
