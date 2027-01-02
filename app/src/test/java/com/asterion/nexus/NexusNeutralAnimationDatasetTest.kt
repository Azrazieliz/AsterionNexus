package com.asterion.nexus

import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.nio.ByteBuffer

class NexusNeutralAnimationDatasetTest {
    private fun assets():File=listOf(File("src/main/assets"),File("app/src/main/assets"))
        .first{it.isDirectory}.resolve(NexusNeutralAnimationDataset.ROOT)
    @Test fun independentlyAuthoredMotionHasExactOriginalComponentsAndScrubbedRest(){
        val root=assets();val manifest=root.resolve("manifest.json").readBytes();val sources=NexusNeutralAnimationDataset.parse(manifest)
        assertEquals(3,sources.map{it.familyGroup()}.distinct().size)
        val reservations=NexusNeutralAnimationDataset.reservations(sources)
        assertEquals(reservations,NexusNeutralAnimationDataset.reservations(sources.reversed()))
        assertEquals(setOf("construction","development","sealed"),reservations.values.toSet())
        val publicGroups=sources.map{NexusGeometryRoleAssignment.Group(it.model.sha,if(it.work=="Fox")3 else 1,null)}
        val reserved=NexusGeometryRoleAssignment.withReservations(publicGroups,reservations.mapValues{setOf(it.value)})
        // Two unnamed public sources may contribute numeric motion, but
        // cannot themselves satisfy an independently named action trial.
        assertNull(NexusGeometryRoleAssignment.solveSubset(reserved,3) {})
        val extra=listOf(NexusGeometryRoleAssignment.Group("authored-one",3,null),NexusGeometryRoleAssignment.Group("authored-two",3,null))
        val complete=checkNotNull(NexusGeometryRoleAssignment.solveSubset(reserved+extra,3) {})
        assertEquals(setOf("construction","development"),extra.map{complete.getValue(it.id)}.toSet())
        for(source in sources){
            val raw=NexusNeutralAnimationDataset.verifiedSource(source,{root.resolve(it).inputStream()},{})
            val observation=NexusAnimationLabModels.observe(raw,normalizeAuthoredSource=true)
            val isolated=NexusAnimationRestIsolation.isolate(raw);val rest=NexusAnimationLabModels.reopen(isolated.model)
            assertFalse(rest.document.has("animations"));assertTrue(isolated.scrubbedBytes>0)
            assertTrue(observation.channels.isNotEmpty());assertTrue(observation.duration>0.0)
            val before=NexusGeometryTrialObservation.inspect(ByteBuffer.wrap(raw),{})
            val after=NexusGeometryTrialObservation.inspect(ByteBuffer.wrap(isolated.model),{})
            assertTrue(NexusNeutralGeometryDataset.structurallySound(before));assertTrue(NexusNeutralGeometryDataset.structurallySound(after))
            for(key in listOf("vertices","triangles","measuredTriangles","zeroAreaTriangles","localSurfaceArea","riggedPrimitives","uvPrimitives","materials"))assertEquals(key,before.get(key),after.get(key))
            val parsed=NexusAnimationLabModels.reopen(raw);val set=hashSetOf<Int>();val animations=parsed.document.getJSONArray("animations")
            for(i in 0 until animations.length()){
                val samplers=animations.getJSONObject(i).getJSONArray("samplers")
                for(j in 0 until samplers.length())for(key in listOf("input","output"))set.add(samplers.getJSONObject(j).getInt(key))
            }
            // These pinned sources use dedicated noninterleaved motion
            // views. Their exact original bytes are absent from the model
            // delivered to the independent learned-retargeting function.
            val views=set.map{parsed.document.getJSONArray("accessors").getJSONObject(it).getInt("bufferView")}.toSet()
            for(view in views){val r=parsed.document.getJSONArray("bufferViews").getJSONObject(view);val at=r.optInt("byteOffset",0)
                assertTrue(rest.binary.copyOfRange(at,at+r.getInt("byteLength")).all{it==0.toByte()})}
            assertEquals(set.size,isolated.removedAccessors);assertEquals(views.size,isolated.removedViews)
            when(source.work){
                "Fox"->{assertEquals("Survey",observation.action);assertEquals("sealed",reservations[source.model.sha]);assertEquals(21,observation.channels.size)}
                "RiggedFigure"->assertEquals("",observation.action)
                "SimpleSkin"->{assertEquals("",observation.action);assertTrue(observation.sourceRotationNormError>1e-4)
                    assertTrue(runCatching{NexusAnimationLabModels.observe(raw)}.isFailure)}
            }
        }
    }
}
