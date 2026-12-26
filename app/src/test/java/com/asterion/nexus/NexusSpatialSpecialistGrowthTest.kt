package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.util.zip.GZIPInputStream

class NexusSpatialSpecialistGrowthTest {
    private fun actual(name:String):JSONObject{
        val relative="vendor/asterion-format/native/src/"+name+"_training_seed.json.gz"
        val file=generateSequence(File(System.getProperty("user.dir"))){it.parentFile}
            .map{File(it,relative)}.first{it.isFile}
        val seed=GZIPInputStream(file.inputStream()).bufferedReader().use{JSONObject(it.readText())}
        val programs=seed.getJSONArray("programs")
        val architect=(0 until programs.length()).map{programs.getJSONObject(it)}
            .single{it.getString("operation")==seed.getString("architecture")}.getJSONObject("program")
        val bindings=architect.getJSONObject("body").getJSONArray("bindings")
        return (0 until bindings.length()).map{bindings.getJSONObject(it)}.single{it.getString("name")=="architecture"}
            .getJSONObject("value").getJSONArray("args").getJSONObject(0).getJSONObject("value")
    }
    @Test fun everyActualDomainSpecialistUsesTheRequestedTopologyAndOriginalGraphPorts(){
        for(name in listOf("geometry","animation")){
            val architecture=actual(name)
            val choices=NexusSpatialSpecialistGrowth.available(architecture)
            assertEquals(7,choices.size)
            val original=architecture.toString()
            for(choice in choices){
                val temporal=choice.family.mode==NexusSpatialSpecialistGrowth.Mode.TEMPORAL_AXIS
                val heads=if(temporal)8 else 0
                val plan=NexusSpatialSpecialistGrowth.plan(architecture,choice.family.key,"test."+choice.family.key,2048,8,heads)
                val c=plan.getJSONArray("components").getJSONObject(0)
                assertEquals(2048,c.getInt("width"))
                assertEquals(8,c.getInt("depth"))
                assertEquals(heads,c.getInt("attentionHeads"))
                assertFalse(c.getBoolean("causal"))
                assertTrue(c.getBoolean("optionalSpecialist"))
                assertEquals(choice.spatial,c.has("spatialKernel"))
                assertEquals(!choice.spatial,c.optBoolean("deepResidual"))
                assertEquals(choice.targets.size-1,c.optJSONArray("mirrors")?.length()?:0)
                if(temporal){
                    assertEquals(4L,choice.temporalSamples)
                    assertEquals(listOf("temporal-flow","native-conditioning"),choice.targets.map{it.graph})
                }
                // A plan must be issued against, not mutate, its authentic parent.
                assertEquals(original,architecture.toString())
            }
        }
    }
}
