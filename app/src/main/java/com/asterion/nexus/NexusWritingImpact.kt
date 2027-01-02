package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Internal acquired entailment is a prediction, not authorial or independent
 * truth. Only a predicted contradiction against the new event can trigger an
 * automatic downstream rewrite; an uncertain passage remains intact for review. */
internal object NexusWritingImpact {
    enum class Decision(val wire:String){REVISE("affected"),PRESERVE("consistent"),UNRESOLVED("unresolved")}
    data class Prediction(val label:String,val digest:String,val logits:List<Double>){
        init{require(label in setOf("entailed","contradicted","unknown","ambiguous")&&NexusCorpusProtocol.sha.matches(digest)&&logits.size==3&&logits.all{it.isFinite()})}
        fun wire()=JSONObject().put("label",label).put("outputDigest",digest).put("logits",JSONArray(logits))
        companion object{fun fromNative(row:JSONObject,revision:String):Prediction{
            require(row.getString("revision")==revision)
            val values=row.getJSONArray("logits")
            return Prediction(row.getString("label"),row.getString("outputDigest"),List(values.length()){values.getDouble(it)})
        }}
    }
    fun decide(before:Prediction?,after:Prediction?):Decision=when{
        before?.label=="entailed"&&after?.label=="contradicted"->Decision.REVISE
        after?.label=="entailed"->Decision.PRESERVE
        else->Decision.UNRESOLVED
    }
    /** This is a narrow positive observation of three-way discrimination,
     * not general prose qualification. Exact source revision and complete
     * independently witnessed contrast groups are required; a single lucky
     * match per class across unrelated passages is not enough. */
    fun discrimination(report:JSONObject?,revision:String):Boolean{
        if(report?.optString("schema")!="nexus.initial-writing-held-originals/1"||report.optString("revision")!=revision||
            !NexusCorpusProtocol.sha.matches(report.optString("sourceCourse"))||
            report.optString("scope")!="independent public-domain literal entailment")return false
        val rows=report.optJSONArray("observations")?:return false
        if(rows.length()!=report.optInt("total"))return false
        val labels=setOf("entailed","contradicted","unknown")
        val groups=linkedMapOf<String,MutableSet<String>>();val families=linkedSetOf<String>()
        for(i in 0 until rows.length()){
            val row=rows.optJSONObject(i)?:return false
            val expected=row.optString("expected");val actual=row.optString("actual")
            if(expected !in labels||actual !in labels+"ambiguous"||row.optString("family").isBlank()||
                !families.add(row.optString("family"))||!NexusCorpusProtocol.sha.matches(row.optString("sourceSha256"))||
                !NexusCorpusProtocol.sha.matches(row.optString("outputDigest")))return false
            if(expected!=actual||!groups.getOrPut(row.getString("sourceSha256")){linkedSetOf()}.add(expected))return false
        }
        return groups.isNotEmpty()&&groups.values.all{it==labels}
    }
    fun evidence(before:Prediction?,after:Prediction?,discriminationObserved:Boolean=false):JSONObject{
        val predicted=decide(before,after)
        // A held literal study qualifies at most a proposal. It cannot grant
        // independent authority over the author's unrelated manuscript. The
        // exact previous text remains effective until independently reviewed.
        return JSONObject().put("schema","nexus.writing-impact/2")
            .put("decision",Decision.UNRESOLVED.wire).put("predictedDecision",predicted.wire)
            .put("independentHeadDiscriminationObserved",discriminationObserved)
            .put("draftEligible",discriminationObserved&&predicted==Decision.REVISE)
            .put("before",before?.wire()?:JSONObject.NULL).put("after",after?.wire()?:JSONObject.NULL)
            .put("independentlyVerified",false)
    }
}
