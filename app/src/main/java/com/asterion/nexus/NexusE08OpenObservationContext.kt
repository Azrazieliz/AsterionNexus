package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/**
 * Compact source-level context of actual native decisions. A calibrated
 * comparison against known identities, a supported outside-domain observation
 * and ordinary uncertainty are distinct. A deferred closed-set family is NOT
 * a newly discovered attribute. Mixed subjects abstain at this source scope;
 * local motif rows have no authority to name individual subject regions.
 */
internal object NexusE08OpenObservationContext {
    private val p=NexusCorpusProtocol
    private fun rows(a:JSONArray?)=if(a==null)emptyList()else List(a.length(),a::getJSONObject)
    data class State(val taxonomy:String,val kind:String,val family:String,val calibration:String,val state:String){
        val axis get()=p.digest(JSONObject().put("taxonomy",taxonomy).put("kind",kind).put("family",family).put("calibration",calibration))
        fun key(target:String)=p.digest(JSONObject().put("axis",axis).put("target",target))
        fun wire()=JSONObject().put("taxonomyDigest",taxonomy).put("kind",kind).put("family",family).put("calibration",calibration).put("state",state)
        companion object{
            fun read(row:JSONObject)=State(row.getString("taxonomyDigest"),row.getString("kind"),row.getString("family"),row.getString("calibration"),row.getString("state"))
        }
    }
    fun states(e:JSONObject):List<State>{
        if(e.optString("schema")!="nexus.core-native-recognition/1"||e.optString("interpretation")!="grounded-interpretation")return emptyList()
        val taxonomy=e.optJSONObject("taxonomy")?.let(p::digest)?:return emptyList()
        val original=e.optJSONObject("original")?:return emptyList()
        val sha=original.optString("sha256");if(!p.sha.matches(sha))return emptyList()
        val groups=rows(e.optJSONArray("subjects"));if(groups.isEmpty())return emptyList()
        val members=groups.flatMap{rows(it.optJSONArray("members"))}
        if(members.isEmpty()||groups.any{rows(it.optJSONArray("members")).isEmpty()})return emptyList()
        val result=mutableListOf<State>()
        val identities=members.mapNotNull{m->
            val hypothesis=m.optJSONObject("openSetHypothesis")?:return@mapNotNull null
            val candidate=hypothesis.optString("candidateCalibration").takeIf(String::isNotBlank)?:return@mapNotNull null
            val perceptual=hypothesis.optString("perceptualCalibration").takeIf(String::isNotBlank)?:return@mapNotNull null
            // Complete actual rival coverage is necessary for supported
            // novelty or perceptual-domain differentiation, not just failure.
            if(!m.optBoolean("pageScanComplete")||!hypothesis.optBoolean("candidateCoverageComplete")||
                hypothesis.optInt("missingCandidateComparisons",-1)!=0)return@mapNotNull null
            val state=when(hypothesis.optString("state")){
                "not-selected"->"known-comparison".takeIf{m.optString("status")=="identified-inferred"&&!m.isNull("identity")}
                "supported-no-known-match"->"supported-no-known-match".takeIf{m.optString("status")=="unknown-under-calibrated-scope"&&m.isNull("identity")}
                "supported-outside-perceptual-domain"->"supported-outside-perceptual-domain".takeIf{
                    m.optString("status")=="unknown-perceptual-domain"&&m.isNull("identity")&&hypothesis.optBoolean("perceptualDomainUnknown")}
                "retained-uncertain"->"retained-uncertain".takeIf{m.optString("status")=="ambiguous"&&m.isNull("identity")}
                else->null
            }?:return@mapNotNull null
            State(taxonomy,"subject-identity","CH",p.digest(candidate+"\u0000"+perceptual),state)
        }
        // Every actual member must agree; never label a mixed group from
        // the strongest region or one successful subject.
        if(identities.size==members.size)identities.distinct().singleOrNull()?.let(result::add)
        val observations=members.map{m->
            val traversal=m.optJSONObject("characterization")?:return@map emptyMap()
            val subject=traversal.optString("subject").takeIf(String::isNotBlank)?:return@map emptyMap()
            rows(traversal.optJSONArray("rows")).groupBy{it.optString("family")}.mapNotNull{(family,entries)->
                val row=entries.singleOrNull()?:return@mapNotNull null
                if(row.optString("scope")!="subject"||family.isBlank()||family in setOf("CH","SE"))return@mapNotNull null
                val o=row.optJSONObject("observation")?:return@mapNotNull null
                if(o.optString("subject")!=subject||o.optString("family")!=family||o.optString("visibility")!="visible"||
                    o.optString("applicability")!="applicable"||o.isNull("source"))return@mapNotNull null
                val source=o.optJSONObject("source")
                if(source?.optString("sha256")?.takeIf(String::isNotBlank)?.let{it!=sha}==true)return@mapNotNull null
                val calibration=o.optString("calibration").takeIf{it.isNotBlank()&&it!="null"}?:return@mapNotNull null
                val probability=o.optJSONObject("support")?.optDouble("probability",Double.NaN)?:return@mapNotNull null
                if(!probability.isFinite()||probability !in 0.0..1.0)return@mapNotNull null
                val state=when(o.optString("status")){
                    "accepted"->"known-family-observation".takeIf{(o.optJSONArray("values")?.length()?:0)>0}
                    "deferred-review"->"visible-applicable-deferred-review"
                    else->null
                }?:return@mapNotNull null
                family to State(taxonomy,"subject-family",family,calibration,state)
            }.toMap()
        }
        if(observations.isNotEmpty()){
            val common=observations.map{it.keys}.reduce{a,z->a.intersect(z)}
            for(family in common.sorted())observations.mapNotNull{it[family]}.distinct().singleOrNull()?.let(result::add)
        }
        return result
    }
    fun targets(s:State):List<String> = when(s.kind){
        "subject-family"->if(s.state in setOf("known-family-observation","visible-applicable-deferred-review"))listOf("visible-applicable-deferred-review")else emptyList()
        "subject-identity"->if(s.state=="known-comparison")listOf("supported-no-known-match","supported-outside-perceptual-domain","retained-uncertain")
            else if(s.state in setOf("supported-no-known-match","supported-outside-perceptual-domain","retained-uncertain"))listOf(s.state)else emptyList()
        else->emptyList()
    }
    fun queryKeys(e:JSONObject)=states(e).filter{it.state !in setOf("known-comparison","known-family-observation")}
        .flatMap{s->targets(s).map{s.key(it)}}.toSet()
}
