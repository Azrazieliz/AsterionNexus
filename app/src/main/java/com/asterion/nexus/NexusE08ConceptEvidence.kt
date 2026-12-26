package com.asterion.nexus

import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject

/** Reuse the actual learned E08 query features. Model outputs are scoped
 * proposals for Review and cannot replace calibrated character recognition. */
internal object NexusE08ConceptEvidence {
    private data class Cached(val edition:String,val examples:String,val reviewDigest:String,val model:JSONObject)
    @Volatile private var cached:Cached?=null
    private fun request(native:NativePackage,revision:String,mode:String,fields:JSONObject):String =
        native.request(fields.put("method","nativeRecognitionConcepts").put("expected",revision).put("mode",mode).toString())

    private fun embedding(native:NativePackage,revision:String,features:JSONObject,regions:JSONArray,measurements:JSONArray?=null):JSONArray? =
        JSONObject(request(native,revision,"project",JSONObject().put("features",features).put("regions",regions)
            .also{if(measurements!=null)it.put("measurements",measurements)})).optJSONArray("embedding")

    fun project(native:NativePackage,revision:String,features:JSONObject,groups:JSONArray,signal:CancellationSignal,measurements:JSONArray):JSONObject{
        val subjects=JSONArray()
        val seen=hashSetOf<Int>()
        for(i in 0 until groups.length()){
            signal.throwIfCanceled()
            val group=groups.getJSONObject(i)
            val regions=group.getJSONArray("regions")
            for(j in 0 until regions.length())require(seen.add(regions.getInt(j)))
            val projected=embedding(native,revision,features,regions,measurements)?:continue
            subjects.put(JSONObject().put("subjectIndex",i).put("subject",group.getString("identity"))
                .put("regions",regions).put("embedding",projected))
        }
        val shape=features.getJSONArray("shape")
        require(shape.length()==3&&shape.getInt(0)==1)
        val image=embedding(native,revision,features,JSONArray((0 until shape.getInt(1)).toList()))
        return JSONObject().put("groupCount",groups.length()).put("subjects",subjects).put("image",image?:JSONObject.NULL)
    }

    /** Re-fit only on actual changed owner supervision or model revision.
     * Durable examples belong to Core's exact review ledger, not the cache. */
    @Synchronized fun fit(native:NativePackage,revision:String,edition:String,examples:String,retryPendingIdentityMetric:Boolean=false):JSONObject{
        fun retry(value:Cached)=retryPendingIdentityMetric&&value.model.optJSONObject("identityMetric")?.let{
            it.optString("state")=="identity-metric-resource-pending"||
                it.optJSONObject("descriptor")?.optString("state")=="descriptor-resource-pending"
        }==true
        cached?.takeIf{it.edition==edition&&it.examples==examples&&!retry(it)}?.let{return it.model}
        val data=org.json.JSONTokener(examples).nextValue()
        val input=if(data is JSONObject)NexusCorpusProtocol.copy(data)
            else JSONObject().put("examples",data as JSONArray)
        val digest=input.optString("reviewDigest").takeIf(NexusCorpusProtocol.sha::matches)
            ?:NexusCorpusProtocol.digest(input.getJSONArray("examples").toString())
        val previous=cached?.takeIf{it.edition==edition&&it.reviewDigest==digest&&!retry(it)}
        val model=if(previous==null)JSONObject(request(native,revision,"fit",input.put("edition",edition)))
            else JSONObject(request(native,revision,"adaptPopulation",JSONObject().put("edition",edition)
                .put("model",previous.model).put("population",input.optJSONObject("population")?:JSONObject())))
        require(model.getString("schema")=="asterion.e08-concept-retrieval/1"&&model.getString("edition")==edition)
        cached=Cached(edition,examples,digest,model)
        return model
    }

    fun proposals(native:NativePackage,revision:String,edition:String,source:String,examples:String,
                  features:JSONObject,signal:CancellationSignal):JSONArray {
        val model=fit(native,revision,edition,examples)
        val results=JSONArray()
        fun run(scope:String,embedding:JSONArray,index:Int?){
            signal.throwIfCanceled()
            val q=JSONObject().put("edition",edition).put("scope",scope).put("source",source)
                .put("embedding",embedding).put("model",model)
            val output=JSONArray(request(native,revision,"predict",q))
            for(j in 0 until output.length()){
                val row=output.getJSONObject(j);require(row.getString("status") in setOf("learned-concept-proposal","learned-positive-retrieval")&&!row.getBoolean("calibrated"))
                if(index!=null)row.put("subjectIndex",index)
                results.put(row)
            }
        }
        features.optJSONArray("image")?.let{run("image",it,null)}
        val subjects=features.getJSONArray("subjects")
        for(i in 0 until subjects.length()){
            val row=subjects.getJSONObject(i);run("subject",row.getJSONArray("embedding"),row.getInt("subjectIndex"))
        }
        return results
    }
}
