package com.asterion.nexus

import org.json.JSONObject

/** Pure retained parent/child ownership. New children carry the course ID
 * before scheduling; a legacy child may be rejoined only from the same
 * signed parent population, including the pre-ID-commit interruption gap. */
internal object NexusLocalCourseFence {
    private val p=NexusCorpusProtocol
    fun profile(job:JSONObject):String?=when{
        job.has("neutralVisualPopulation")->job.getJSONObject("neutralVisualPopulation").getString("profile").also{require(it in setOf("E01","E02"))}
        job.has("neutralSoundPopulation")->"E05"
        job.has("geometryLabPopulation")->"E03"
        job.has("animationLabPopulation")->"E04"
        else->{require(!job.has("localStudyLab")&&!job.has("localStudyProfile"));null}
    }
    fun owningLab(job:JSONObject,course:JSONObject?):String?{
        val profile=profile(job)?:return null
        if(course==null||course.optString("profile")!=profile||course.optString("phase") !in setOf("queued","preparing","learning","testing"))return null
        val lab=course.optString("id").takeIf(p.uuid::matches)?:return null
        if(job.has("localStudyLab")||job.has("localStudyProfile"))return lab.takeIf{job.optString("localStudyLab")==lab&&job.optString("localStudyProfile")==profile}
        val (populationField,courseField,preparationField)=when(profile){
            "E01","E02"->Triple("neutralVisualPopulation","neutralVisualPopulation","neutralVisualPreparation")
            "E05"->Triple("neutralSoundPopulation","neutralSoundPopulation","neutralSoundPreparation")
            "E03"->Triple("geometryLabPopulation","population","preparation")
            else->Triple("animationLabPopulation","population","preparation")
        }
        val population=course.optJSONObject(courseField)?:return null
        val retained=course.optString(preparationField)
        val parent=job.optString("artworkPartitionParent").ifBlank{job.getString("id")}
        return lab.takeIf{(retained.isBlank()||retained==parent)&&p.same(population,job.getJSONObject(populationField))}
    }
}
