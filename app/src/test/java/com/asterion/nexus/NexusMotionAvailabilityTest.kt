package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusMotionAvailabilityTest {
    private fun driver(frame:String="normalised-screen-xy-down")=JSONObject()
        .put("basis","finite-linear").put("effect","displacement").put("target","screen/0/1")
        .put("frame",frame).put("units","frame-fraction")
    private fun row(observed:JSONObject)=NexusMotionAvailability.apply(JSONObject().put("profile","K06")
        .put("manifestChunk","a".repeat(64)).put("qualityAccepted",false).put("independentCreatorAdmitted",false),observed)
    @Test fun ordinaryAuthoredMotionIsSelectableAndExecutesOnActualE04Clock(){
        val d=JSONObject().put("track",driver())
        val exports=JSONObject().put("motion.sample-timeline",JSONObject())
        val selected=row(NexusMotionAvailability.classify(exports,d,null,null,null))
        assertTrue(NexusMotionAvailability.current(selected))
        assertTrue(NexusMotionPhaseCooperation.hasTrajectory(selected))
        assertTrue(NexusResponsiveMotion.accepts(selected))
        assertFalse(selected.getBoolean("qualityAccepted"))
        assertFalse(selected.getBoolean("independentCreatorAdmitted"))
        val field=NexusResponsiveMotion.sampleTemporal(d,3,2,false){request->
            val times=request.getJSONArray("times")
            val samples=JSONArray()
            for(i in 0 until times.length()){
                val t=times.getDouble(i)
                samples.put(JSONObject().put("time",t).put("state","supported-finite-motion").put("value",JSONArray(listOf(t,0.0))))
            }
            JSONObject().put("scope","task-state").put("receiverModified",false).put("drivers",JSONArray().put(
                JSONObject().put("id","track").put("target","screen/0/1").put("frame","normalised-screen-xy-down")
                    .put("units","frame-fraction").put("samples",samples)))
        }
        assertEquals(0.5,field.positions[1][1]!![0],1e-10)
    }
    @Test fun exportNamesOrPhaseLabelsAloneDoNotInventTrajectory(){
        val exports=JSONObject().put("motion.respond",JSONObject()).put("motion.sample-timeline",JSONObject())
        val wrong=JSONObject().put("track",driver("unrelated-receiver-frame"))
        val no=row(NexusMotionAvailability.classify(exports,wrong,null,null,null))
        assertFalse(NexusMotionPhaseCooperation.hasTrajectory(no))
        assertFalse(NexusResponsiveMotion.accepts(no))
        val legacy=JSONObject().put("profile","K06").put("motionDriverCount",12)
        assertFalse(NexusMotionPhaseCooperation.hasTrajectory(legacy))
    }
    @Test fun signedComposedTemporalRosterDoesNotRequireVisualStudy(){
        val exports=JSONObject().put("motion.sample-authored-timeline",JSONObject())
        val observed=NexusMotionAvailability.classify(exports,JSONObject(),JSONObject().put("track",driver()),null,null)
        assertTrue(NexusResponsiveMotion.accepts(row(observed)))
        assertFalse(observed.getBoolean("visual"))
    }
}
