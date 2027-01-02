package com.asterion.nexus

import org.json.JSONObject

/** Actual corrective lesson scheduling. The old signed single-role course
 * remains exact. A new course may improve both measured roles together only
 * when each independently enrolled teacher is available; observation-only
 * disagreements never become waveform targets. */
internal object NexusVoiceCorrectivePlan{
    const val FIELD="voiceSupervisedCorrection"
    const val LEGACY="asterion.voice-supervised-corrective-course/1"
    const val ADAPTIVE="asterion.voice-supervised-corrective-course/2"
    private const val PERFORMANCE="performance"
    private const val FLOW="waveform-flow"
    const val JOINT="joint-performance-waveform"
    private val groupRoles=mapOf(PERFORMANCE to listOf(1,2,6),FLOW to listOf(8),JOINT to listOf(1,2,6,8))
    data class Schedule(val active:List<Int>,val weights:List<Int>,val steps:Int)
    private fun performance(d:JSONObject)=listOf("relative-dynamics","pitched-centre").count{d.optLong(it,0)>0}
    private fun waveform(d:JSONObject)=if(d.optLong("saturation",0)>0)1 else 0
    fun legacyChoice(d:JSONObject):String?{val p=performance(d);val f=waveform(d);return when{p>f->PERFORMANCE;f>p->FLOW;else->null}}
    /** The caller must actually check exact source/annotation teacher roots
     * first. A missing teacher leaves its deficiency unresolved rather than
     * claiming a complete repair or blocking the other supported role. */
    fun choose(d:JSONObject,performanceTeacher:Boolean,flowTeacher:Boolean):String?{
        val p=performance(d)>0&&performanceTeacher;val f=waveform(d)>0&&flowTeacher
        return when{p&&f->JOINT;p->PERFORMANCE;f->FLOW;else->null}
    }
    fun teachers(group:String):List<String> = when(group){JOINT->listOf(PERFORMANCE,FLOW);PERFORMANCE,FLOW->listOf(group);else->error("Unknown Voice corrective role")}
    fun roles(group:String)=groupRoles.getValue(group)
    fun schedule(group:String,d:JSONObject,policy:String=LEGACY):Schedule{
        val active=roles(group);val p=performance(d);val f=waveform(d)
        if(policy==LEGACY){
            require(group==legacyChoice(d))
            val distinct=if(group==PERFORMANCE)p else f
            val steps=(9+active.size*distinct+3)/4*4
            val weights=MutableList(9){1};repeat(steps-9){weights[active[it%active.size]]++}
            return Schedule(active,weights,steps)
        }
        require(policy==ADAPTIVE&&d.keys().asSequence().all{d.getLong(it)>0}&&teachers(group).all{if(it==PERFORMANCE)p>0 else f>0})
        val weights=MutableList(9){1}
        // Each distinct independent measured defect adds a visit on the
        // actual contributing training roles. An optimizer checkpoint may
        // require further role visits, not fictitious labels or a fixed cap.
        for(i in active)weights[i]+=if(i==8)f else p
        val requested=weights.sum();val steps=(requested+3)/4*4
        repeat(steps-requested){weights[active[it%active.size]]++}
        return Schedule(active,weights,steps)
    }
    fun required(group:String,d:JSONObject,policy:String):Set<String>{
        schedule(group,d,policy)
        return teachers(group).flatMap{if(it==PERFORMANCE)listOf("pitched-centre","relative-dynamics")else listOf("saturation")}
            .filter{d.optLong(it,0)>0}.toSet().also{require(it.isNotEmpty())}
    }
    fun remaining(group:String,d:JSONObject,policy:String):Set<String>{
        val targeted=required(group,d,policy)
        return listOf("pitched-centre","relative-dynamics","saturation").filter{d.optLong(it,0)>0&&it !in targeted}.toSet()
    }
}
