package com.asterion.nexus

import org.json.JSONObject

/**
 * A navigational join, never a source of admission, signing authority,
 * qualification, or selection. A native producer can legitimately repeat
 * an identical proposal more than once, even in a single output. Only join
 * one verified span of one receipt to the revision produced from that span.
 * Old, incomplete or separately directed studies have no such link.
 */
internal object NexusProposal {
    private val p=NexusCorpusProtocol

    private fun fingerprint(output:String,index:Int,record:String,result:String,owner:String,
                            revision:String,producer:String,project:String):String? {
        if(!p.uuid.matches(output)||!p.uuid.matches(owner)||index<0||
            !listOf(record,result,revision,producer).all(p.sha::matches))return null
        return p.digest(listOf("nexus.creator-observation/1",output,index.toString(),record,result,
            owner,revision,producer,project).joinToString(""){it.length.toString()+":"+it})
    }

    fun origin(saved:NexusIntegratedResults.Saved,index:Int,spanSha:String,resultSha:String):String? {
        if(saved.profile!="E09"||saved.mime!="application/json")return null
        return fingerprint(saved.id,index,spanSha,resultSha,saved.namespace,saved.revision,
            saved.producer,saved.project?:return null)
    }

    fun origin(row:JSONObject):String? {
        if(!row.has("proposalId")||row.optBoolean("workingK07"))return null
        return runCatching{
            fun literal(key:String)=row.get(key) as String
            fingerprint(literal("proposalId"),p.integer(row,"proposalOrdinal",0L,Int.MAX_VALUE.toLong()).toInt(),
                literal("proposalSha256"),if(row.has("proposalGenerationDigest"))literal("proposalGenerationDigest") else literal("resultSha256"),literal("producer"),
                literal("producerRevision"),literal("producerSha256"),literal("project"))
        }.getOrNull()
    }
}

/** Closed vocabulary: instructions, evidence paths and generated field
 * names never become public shelf text. Model flags confer no authority. */
internal object NexusCreatorObservation {
    data class Summary(val title:String,val lines:List<String>,val candidate:Boolean)

    fun inspect(value:JSONObject):Summary{
        val proposal=value.optJSONObject("proposedKnowledge")
        val candidate=proposal?.optJSONObject("nativeCandidate")?:proposal
        val tree=value.optJSONObject("typedTree")
        val types=listOfNotNull(value.opt("derivative") as? String,proposal?.opt("derivative") as? String,
            candidate?.opt("derivative") as? String,tree?.opt("derivative") as? String).distinct()
        val code=types.singleOrNull()?.takeIf{it.matches(Regex("K0[1-7]"))}
        val kind=code?.let{NexusInitialBaselines.profiles[it]}
        val title=when{
            candidate!=null->"Knowledge proposal"
            tree!=null->"Construction record"
            else->"Creator record"
        }
        val lines=buildList{
            if(types.size>1)add("Conflicting Knowledge types. Review the original.")
            if(candidate!=null){
                val records=candidate.optJSONObject("records")
                val exports=candidate.optJSONObject("exports")
                val tables=listOf("objects","assertions","relations","mechanisms")
                val counts=tables.mapNotNull{key->records?.optJSONObject(key)?.length()?.let{"$it $key"}}
                if(counts.isNotEmpty())add(counts.joinToString(" · "))
                if(counts.size!=tables.size||exports==null||exports.length()==0)
                    add("Incomplete native structure. This record alone cannot be used as Knowledge.")
                else add("${exports.length()} exports · "+if(exports.has("asterion.profile"))
                    "profile declared" else "profile not declared")
                val dependencies=candidate.optJSONArray("dependencies")?.length()
                val chunks=candidate.optJSONArray("chunks")?.length()
                val parts=listOfNotNull(dependencies?.let{"$it declared dependencies"},chunks?.let{"$it chunks"})
                if(parts.isNotEmpty())add(parts.joinToString(" · "))
            }else if(tree!=null){
                tree.optJSONArray("nodes")?.let{add("${it.length()} typed nodes")}
                value.optJSONArray("tokens")?.let{add("${it.length()} generated tokens")}
                if(value.opt("independentVerification")=="pending")add("Independent verification pending at generation.")
            }else add("No native proposal in this record.")
            if(value.optBoolean("admittedAsKnowledge")||value.optBoolean("canonicalWrite"))
                add("An output claim does not prove a write or admission.")
        }
        return Summary(listOfNotNull(kind,title).joinToString(" · "),lines,candidate!=null)
    }
}
