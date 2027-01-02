package com.asterion.nexus

import org.json.JSONObject
import org.junit.Assert.*
import org.junit.Test

class NexusLocalCourseFenceTest {
    private val lab="11111111-1111-1111-1111-111111111111"
    private val different="22222222-2222-2222-2222-222222222222"
    private val child="33333333-3333-3333-3333-333333333333"
    private val population=JSONObject().put("profile","E01").put("source","exact-owner-local-source")
    private fun course(profile:String,field:String)=JSONObject().put("profile",profile).put("id",lab).put("phase","preparing").put(field,population)
    @Test fun persistedChildExistsBeforeParentIdAndCannotRunAfterPauseOrReplacement(){
        val job=JSONObject().put("id",child).put("neutralVisualPopulation",population).put("localStudyLab",lab).put("localStudyProfile","E01")
        val current=course("E01","neutralVisualPopulation")
        assertEquals(lab,NexusLocalCourseFence.owningLab(job,current))
        assertNull(NexusLocalCourseFence.owningLab(job,current.put("phase","paused")))
        assertNull(NexusLocalCourseFence.owningLab(job,current.put("phase","queued").put("id",different)))
        assertNull(NexusLocalCourseFence.owningLab(job,null))
        assertEquals(lab,NexusLocalCourseFence.owningLab(job,current.put("id",lab)))
    }
    @Test fun legacyPreparedJobRejoinsOnlyItsExactPopulationAndCurrentCourse(){
        for((profile,jobField,courseField) in listOf(Triple("E01","neutralVisualPopulation","neutralVisualPopulation"),Triple("E05","neutralSoundPopulation","neutralSoundPopulation"),
            Triple("E03","geometryLabPopulation","population"),Triple("E04","animationLabPopulation","population"))){
            val current=course(profile,courseField)
            val job=JSONObject().put("id",child).put(jobField,population)
            assertEquals(lab,NexusLocalCourseFence.owningLab(job,current))
            val key=when(profile){"E01"->"neutralVisualPreparation";"E05"->"neutralSoundPreparation";else->"preparation"}
            assertNull(NexusLocalCourseFence.owningLab(job,current.put(key,different)))
            assertEquals(lab,NexusLocalCourseFence.owningLab(job,current.put(key,child)))
            assertNull(NexusLocalCourseFence.owningLab(job,current.put(courseField,JSONObject().put("source","changed"))))
            current.put(courseField,population).put("phase","complete")
            assertNull(NexusLocalCourseFence.owningLab(job,current))
        }
        assertNull(NexusLocalCourseFence.profile(JSONObject().put("ordinaryLibrary",true)))
        assertTrue(runCatching{NexusLocalCourseFence.profile(JSONObject().put("localStudyLab",lab))}.isFailure)
    }
}
