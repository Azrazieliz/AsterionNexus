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
    fun evidence(before:Prediction?,after:Prediction?)=JSONObject().put("schema","nexus.writing-impact/1")
        .put("decision",decide(before,after).wire).put("before",before?.wire()?:JSONObject.NULL).put("after",after?.wire()?:JSONObject.NULL)
        .put("independentlyVerified",false)
}
