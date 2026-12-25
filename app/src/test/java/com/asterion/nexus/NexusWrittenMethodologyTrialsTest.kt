package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusWrittenMethodologyTrialsTest {
    @Test fun exactBoundariesAndMissingUnitAreDistinct(){
        val policy=JSONObject("""{"rules":[{"id":"size","condition":{"from":"case","path":"/object/width","op":"ge","value":12,"unit":"mm"}}]}""")
        val plan=NexusWrittenMethodologyTrials.plan(policy)
        assertTrue(plan.unsupported.isEmpty())
        assertEquals(5,plan.trials.size)
        assertEquals(listOf("satisfied","not-satisfied","satisfied","insufficient-observation","insufficient-observation"),
            plan.trials.map{it.expected})
        val observed=NexusWrittenMethodologyTrials.evaluate(plan,{input->
            val width=input.getJSONObject("context").optJSONObject("object")?.optJSONObject("width")
            val state=if(width==null||width.getString("unit")!="mm")"insufficient-observation"
                else if(width.getLong("value")>=12)"satisfied" else "not-satisfied"
            JSONObject().put("schema","asterion.written-method-evaluation/1").put("trace",JSONArray().put(JSONObject().put("rule","size").put("status",state)))
        })
        assertEquals(5,observed.getInt("matched"))
        assertFalse(observed.getBoolean("claimsSemanticTruth"))
    }
    @Test fun exactProcedureAndUncoveredExceptions(){
        val policy=JSONObject("""{"rules":[{"id":"order","condition":{"procedure":{"trace":{"from":"native","path":"/steps"},"before":"measure","after":"construct"}}},{"id":"conditional","condition":{"from":"case","path":"/x","op":"eq","value":false},"exceptions":[{"from":"case","path":"/y","op":"eq","value":true}]}]}""")
        val plan=NexusWrittenMethodologyTrials.plan(policy)
        assertEquals(listOf("conditional"),plan.unsupported)
        assertEquals(listOf("satisfied","not-satisfied","insufficient-observation","insufficient-observation"),plan.trials.map{it.expected})
        assertEquals(3,plan.trials.last().input.getJSONObject("native").getJSONArray("steps").length())
    }
    @Test fun extremesDoNotOverflow(){
        val policy=JSONObject("""{"rules":[{"id":"lower","condition":{"from":"native","path":"/x","op":"ge","value":-9223372036854775808}}]}""")
        val plan=NexusWrittenMethodologyTrials.plan(policy)
        assertEquals(3,plan.trials.size)
        assertEquals(listOf("satisfied","satisfied","insufficient-observation"),plan.trials.map{it.expected})
    }
}
