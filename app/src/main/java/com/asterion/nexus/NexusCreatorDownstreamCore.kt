package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import java.security.MessageDigest

/** Exact consumer-use comparisons. A matched rule outcome establishes
 * only the independently repeatable rule observation on that literal.
 * It is neither artistic approval nor proof the authored method caused it. */
internal object NexusCreatorDownstreamCore {
    private val p=NexusCorpusProtocol
    private fun hash(bytes:ByteArray)=p.hex(MessageDigest.getInstance("SHA-256").digest(bytes))
    const val SCHEMA="nexus.creator-downstream-methodology-use/1"
    fun context(native:JSONObject,section:JSONObject,ordinal:Int,total:Int):Pair<String,JSONObject>?{
        val evidence=section.optJSONObject("writtenMethodologyEvidence")?:return null
        if(evidence.optString("schema")!="asterion.writing-methodology-observation/1"||
            evidence.optString("literalSha256")!=section.optString("literalSha256"))return null
        val facts=evidence.optJSONObject("case")?.optJSONObject("writing")?:return null
        val original=native.getJSONArray("sections").getJSONObject(ordinal-1)
        val mode=when{
            native.optInt("revisedSection")==ordinal->"revise"
            !p.same(original,section)->"revise-context"
            ordinal==1->"open"
            else->"continue"
        }
        // A retained parent section may have been produced by an earlier
        // revision mode. Never invent/relabel its original context.
        val phase=if(mode.startsWith("revise"))"revision"else "production"
        if(facts.optString("mode")!=mode||facts.optString("phase")!=phase||
            facts.optInt("sectionOrdinal")!=ordinal||facts.optInt("sections")!=total)return null
        val context=JSONObject().put("phase",phase).put("sectionOrdinal",ordinal).put("sections",total)
        native.optJSONObject("creative")?.let{creative->
            val kind=creative.getString("kind");val genres=creative.getJSONArray("genres")
            if(facts.optString("kind")!=kind||p.canonical(facts.optJSONArray("genres")?:return null)!=p.canonical(genres))return null
            context.put("kind",kind).put("genres",genres)
        }
        return mode to context
    }
    fun compare(section:JSONObject,producerUse:JSONObject,independent:JSONObject,policy:JSONObject,namespace:String,revision:String,sha:String):JSONObject?{
        if(independent.optString("schema")!="asterion.retained-written-methodology-use/1"||
            independent.optString("namespace")!=namespace||independent.optString("revision")!=revision||
            independent.optString("literalSha256")!=section.optString("literalSha256")||
            independent.optBoolean("qualityAccepted",true)||independent.optBoolean("canonicalWrite",true))return null
        val original=producerUse.optJSONArray("policies")?:return null
        val matching=(0 until original.length()).map(original::getJSONObject).filter{
            it.optString("namespace")==namespace&&it.optString("revision")==revision&&it.optString("sha256")==sha
        }.singleOrNull()?:return null
        val measured=independent.getJSONObject("evaluation")
        val semantic=producerUse.optJSONObject("actualAcquiredSemanticOperands")
        val actual=independent.optJSONObject("actualAcquiredSemanticOperands")
        // A missing second semantic interpretation is not an evaluator
        // disagreement. Only the exact same source-bound readback can be
        // conditionally repeated; it cannot establish its own truth.
        if(semantic!=null&&semantic.optJSONObject("eventOrder")?.length()?.let{it>0}==true&&
            (actual==null||!p.same(semantic,actual)||!independent.optBoolean("conditionalOnSameAcquiredSemanticReadback")||
                independent.optBoolean("independentSemanticInterpretationEstablished",true)))return null
        if(!p.same(producerUse.getJSONObject("case"),independent.getJSONObject("case"))||
            !p.same(producerUse.getJSONObject("observedFacts"),independent.getJSONObject("observedFacts")))return null
        val declarations=policy.getJSONArray("rules").let{a->(0 until a.length()).map(a::getJSONObject).associateBy{it.getString("id")}}
        if(declarations.size!=policy.getJSONArray("rules").length())return null
        val source=policy.getString("source").toByteArray(Charsets.UTF_8)
        val sourceSha=hash(source)
        if(matching.getString("writtenSourceSha256")!=sourceSha)return null
        if(!p.same(matching.getJSONObject("evaluation"),measured))return JSONObject()
            .put("literalSha256",section.getString("literalSha256")).put("policySourceSha256",sourceSha)
            .put("verifiedConditionedConstraints",JSONArray()).put("evaluationAgreement",false)
            .put("independentEvaluator",independent.getString("mechanism")).put("contractChunk",independent.getString("contractChunk"))
            .put("producerEvaluationDigest",p.digest(matching.getJSONObject("evaluation"))).put("evaluationDigest",p.digest(measured))
            .put("qualityAccepted",false)
        val guides=producerUse.optJSONArray("guidance")?:return null
        val conditioned=linkedSetOf<String>()
        for(i in 0 until guides.length()){
            val guide=guides.getJSONObject(i)
            if(guide.optString("namespace")!=namespace||guide.optString("revision")!=revision||guide.optString("sha256")!=sha||
                guide.optString("sourceSha256")!=sourceSha||guide.optString("state") !in setOf("conditioned-exact-source-span","already-conditioned-exact-span"))continue
            val rule=guide.getString("rule")
            val declaration=declarations[rule]?:return null
            val span=guide.getJSONObject("span")
            if(!p.same(declaration.getJSONObject("span"),span))return null
            val start=span.getInt("startByte");val end=span.getInt("endByte")
            if(start<0||end<=start||end>source.size||hash(source.copyOfRange(start,end))!=guide.getString("spanSha256"))return null
            conditioned+=rule
        }
        fun semanticProcedure(value:Any?):Boolean=when(value){
            is JSONObject->{
                val operand=value.optJSONObject("procedure")?.optJSONObject("trace")
                (operand?.optString("from")=="native"&&operand?.optString("path")?.startsWith("/writing/semantic/eventOrder/")==true)||
                    value.keys().asSequence().any{key->semanticProcedure(value.opt(key))}
            }
            is JSONArray->(0 until value.length()).any{semanticProcedure(value.opt(it))}
            else->false
        }
        val trace=measured.getJSONArray("trace")
        val verified=JSONArray()
        val conditionallyRepeated=JSONArray()
        val seen=hashSetOf<String>()
        for(i in 0 until trace.length()){
            val result=trace.getJSONObject(i);val rule=result.getString("rule")
            if(!seen.add(rule)||declarations[rule]==null)return null
            val declaration=declarations.getValue(rule)
            if(!p.same(declaration.getJSONObject("span"),result.getJSONObject("span"))||declaration.getString("kind")!=result.getString("kind"))return null
            if(result.getString("kind")!="constraint")continue
            val status=result.getString("status")
            if(semanticProcedure(declaration)&&semantic!=null&&actual!=null&&status in setOf("satisfied","not-satisfied")){
                conditionallyRepeated.put(JSONObject().put("rule",rule).put("span",result.getJSONObject("span")).put("status",status)
                    .put("independentSemanticInterpretationEstablished",false))
                continue
            }
            if(rule !in conditioned)continue
            if(status in setOf("satisfied","not-satisfied"))
                verified.put(JSONObject().put("rule",rule).put("span",result.getJSONObject("span")).put("status",status))
        }
        if(seen!=declarations.keys)return null
        return JSONObject().put("literalSha256",section.getString("literalSha256")).put("policySourceSha256",sourceSha)
            .put("verifiedConditionedConstraints",verified).put("evaluationAgreement",true).put("independentEvaluator",independent.getString("mechanism"))
            .put("contractChunk",independent.getString("contractChunk")).put("evaluationDigest",p.digest(measured))
            .put("qualityAccepted",false).apply{if(conditionallyRepeated.length()>0){
                put("conditionallyRepeatedSemanticConstraints",conditionallyRepeated)
                put("conditionalOnSameAcquiredSemanticReadback",true)
            }}
    }
    fun summarize(pins:List<JSONObject>):JSONObject{
        val success=linkedSetOf<String>();val failure=linkedSetOf<String>();val disagreement=linkedSetOf<String>()
        // Deduplicate repeated use of byte-identical actual sections; never
        // inflate a curriculum score by repetitive playback or duplicated rules.
        for(section in pins){
            if(!section.optBoolean("evaluationAgreement",true))disagreement+=section.getString("literalSha256")
            val rows=section.getJSONArray("verifiedConditionedConstraints")
            for(i in 0 until rows.length()){
                val row=rows.getJSONObject(i);val key=section.getString("literalSha256")+":"+row.getString("rule")
                when(row.getString("status")){"satisfied"->success+=key;"not-satisfied"->failure+=key}
            }
        }
        return JSONObject().put("satisfied",success.size).put("failed",failure.size).put("sections",pins.size)
            .put("verifiedPositiveUse",success.isNotEmpty()&&failure.isEmpty()&&disagreement.isEmpty())
            .put("evaluatorDisagreements",disagreement.size).put("diagnosticFailure",failure.isNotEmpty()||disagreement.isNotEmpty()).put("causalUtilityEstablished",false)
            .put("productionQualityAccepted",false)
    }
}
