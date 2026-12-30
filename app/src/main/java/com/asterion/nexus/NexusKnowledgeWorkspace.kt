package com.asterion.nexus

import org.json.JSONObject

/**
 * Workspace availability comes from the actual signed operation catalogue,
 * not whether a Knowledge revision was produced by a visual study or has an
 * independently accepted quality verdict. Opening is not acceptance:
 * explicit task authorization and native operation/dependency checks remain
 * required for every execution.
 */
internal object NexusKnowledgeWorkspace {
    fun available(row:JSONObject):Boolean {
        val profile=row.optString("profile")
        if(profile !in setOf("K02","K03","K04","K05","K06"))return false
        // Historical rows retain their previously available workspace while
        // normal catalogue/opening recovery obtains the exact signed snapshot.
        // Never infer a new capability from a legacy incomplete study.
        if(!NexusKnowledgeCapabilities.current(row))return profile in setOf("K02","K03")||!row.optBoolean("visual")&&!row.optBoolean("incomplete")
        val exports=row.getJSONObject("signedCapabilities").getJSONArray("exports")
        val names=(0 until exports.length()).map(exports::getString).toSet()
        return when(profile){
            "K02"->names.containsAll(setOf("methodology.construct","methodology.validate","methodology.produce-task"))
            "K03"->names.containsAll(setOf("theme.resolve","theme.construct","theme.construct-task","theme.produce","theme.study"))
            "K04"->names.containsAll(setOf("style.apply","style.construct-passes","style.study"))
            "K05"->names.containsAll(setOf("artist.compose","artist.develop","artist.articulate","artist.audition"))
            "K06"->"motion.evaluate" in names&&names.any{it in setOf("motion.sample-fields","motion.sample-timeline",
                "motion.sample-observed-interval","motion.respond","motion.sample-authored-timeline","motion.sample-rig-cycle","motion.sample-rig-finite")}
            else->false
        }
    }
}
