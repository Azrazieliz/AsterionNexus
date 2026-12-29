package com.asterion.nexus

import android.os.CancellationSignal
import org.asterion.runtime.NativePackage
import org.json.JSONArray
import org.json.JSONObject

/** Reuse the actual learned E08 query features. Model outputs are scoped
 * proposals for Review and cannot replace calibrated character recognition. */
internal object NexusE08ConceptEvidence {
    private data class FitBasis(val classes:Map<String,String>,val identity:String)
    private data class Cached(val edition:String,val revision:String,val examples:String,val model:JSONObject,
                              val cache:JSONObject?,val basis:FitBasis?,val snapshot:com.ailm.android.runtime.CoreOwnerArtworkAnalysis.ConceptSnapshot?=null)
    /** Identify unchanged exact numerical review input groups before the
     * JNI transfer. The native process still authenticates every reused
     * result against its own source-group digest and previous receipt. */
    private fun basis(input:JSONObject):FitBasis{
        val hashes=linkedMapOf<String,java.security.MessageDigest>()
        val identity=java.security.MessageDigest.getInstance("SHA-256")
        fun update(h:java.security.MessageDigest,text:String){
            val bytes=NexusCorpusProtocol.utf8(text)
            h.update(java.nio.ByteBuffer.allocate(4).putInt(bytes.size).array());h.update(bytes)
        }
        val rows=input.getJSONArray("examples")
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i)
            val scope=row.getString("scope");val term=row.getString("term")
            val key="$scope\u0000$term"
            val content=NexusCorpusProtocol.canonical(row)
            update(hashes.getOrPut(key){java.security.MessageDigest.getInstance("SHA-256")},content)
            if(scope=="subject"&&row.optBoolean("positive")&&term.matches(Regex("CH[0-9]+")))update(identity,content)
        }
        update(identity,NexusCorpusProtocol.canonical(input.optJSONObject("population")?.optJSONObject("subject")))
        return FitBasis(hashes.mapValues{NexusCorpusProtocol.hex(it.value.digest())},NexusCorpusProtocol.hex(identity.digest()))
    }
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

    private fun retry(value:Cached,retryPendingIdentityMetric:Boolean)=retryPendingIdentityMetric&&(value.model.optBoolean("attributeProjectionPending")||value.model.optBoolean("associationPending")||value.model.optJSONObject("identityMetric")?.let{
            it.optString("state")=="identity-metric-resource-pending"||
                it.optJSONObject("descriptor")?.optString("state")=="descriptor-resource-pending"||
                it.optJSONObject("apertureMetric")?.optString("state")=="aperture-resource-pending"||
                it.optJSONObject("viewInterpolation")?.optString("state")=="interpolation-resource-pending"||
                it.optJSONObject("identityTransferMetric")?.optString("state")=="identity-transfer-resource-pending"
        }==true)

    /** Same-process immutable reviewed row text, never digest-only. This
     * ordinary path avoids parsing/hashing a growing review ledger after
     * every unlabelled original, and never copies learned banks over JNI
     * solely to update compact population moments. */
    @Synchronized fun fitSnapshot(native:NativePackage,revision:String,edition:String,
        snapshot:com.ailm.android.runtime.CoreOwnerArtworkAnalysis.ConceptSnapshot,
        retryPendingIdentityMetric:Boolean=false):JSONObject{
        val prior=cached?.takeIf{it.edition==edition&&it.revision==revision&&
            it.snapshot?.reviewedRows==snapshot.reviewedRows&&!retry(it,retryPendingIdentityMetric)}
        if(prior!=null){
            if(prior.snapshot!!.population==snapshot.population)return prior.model
            val projected=try{
                JSONObject(request(native,revision,"populationOnly",JSONObject().put("edition",edition)
                    .put("population",JSONObject(snapshot.population))))
            }catch(cancel:android.os.OperationCanceledException){throw cancel}
            catch(_:Exception){
                // Legacy native hosts retain the exact original route.
                val model=JSONObject(request(native,revision,"adaptPopulation",JSONObject().put("edition",edition)
                    .put("model",prior.model).put("population",JSONObject(snapshot.population))))
                require(model.getString("schema")=="asterion.e08-concept-retrieval/1"&&model.getString("edition")==edition)
                cached=prior.copy(examples="",model=model,snapshot=snapshot)
                return model
            }
            require(projected.getString("schema")=="asterion.e08-population-moments/1"&&
                projected.getString("producerRevision")==revision&&projected.getString("edition")==edition&&
                projected.getString("producerNamespace")==prior.model.getString("producerNamespace"))
            // Nested data are immutable fitted banks; only this new outer
            // model receives an updated population projection.
            val model=JSONObject()
            for(key in prior.model.keys())model.put(key,prior.model.get(key))
            model.put("population",projected.getJSONObject("population"))
            cached=prior.copy(examples="",model=model,snapshot=snapshot)
            return model
        }
        val model=fit(native,revision,edition,snapshot.wire(),retryPendingIdentityMetric)
        cached=cached?.copy(examples="",snapshot=snapshot)
        return model
    }
    /** Re-fit only on actual changed owner supervision or model revision.
     * Durable examples belong to Core's exact review ledger, not the cache. */
    @Synchronized fun fit(native:NativePackage,revision:String,edition:String,examples:String,retryPendingIdentityMetric:Boolean=false):JSONObject{
        cached?.takeIf{it.edition==edition&&it.revision==revision&&it.examples==examples&&!retry(it,retryPendingIdentityMetric)}?.let{return it.model}
        val data=org.json.JSONTokener(examples).nextValue()
        val input=if(data is JSONObject)NexusCorpusProtocol.copy(data)
            else JSONObject().put("examples",data as JSONArray)
        // Never use a caller-supplied reviewDigest alone to decide that
        // numerical supervision is unchanged. Check the actual rows.
        val current=basis(input)
        val previous=cached?.takeIf{it.edition==edition&&it.revision==revision&&it.basis?.classes==current.classes&&!retry(it,retryPendingIdentityMetric)}
        var nextCache=previous?.cache
        var nextBasis=previous?.basis
        val model=if(previous==null){
            nextBasis=current
            val prior=cached?.takeIf{it.edition==edition&&it.revision==revision&&it.cache!=null&&it.basis!=null}
            if(prior!=null){
                val old=prior.basis!!
                val unchanged=JSONArray()
                val concepts=prior.model.getJSONArray("concepts")
                for(i in 0 until concepts.length()){
                    val row=concepts.getJSONObject(i);val key="${row.getString("scope")}\u0000${row.getString("term")}"
                    if(current.classes[key]!=null&&current.classes[key]==old.classes[key])unchanged.put(row)
                }
                val reuse=JSONObject().put("schema","asterion.e08-concept-retrieval/1").put("edition",edition)
                    .put("canonicalWrite",false).put("concepts",unchanged)
                if(current.identity==old.identity&&!retry(prior,retryPendingIdentityMetric))reuse.put("identityMetric",prior.model.opt("identityMetric"))
                input.put("fitReuse",JSONObject().put("model",reuse).put("cache",prior.cache).put("retryIdentity",retry(prior,retryPendingIdentityMetric)))
            }
            JSONObject(request(native,revision,"fit",input.put("edition",edition))).also{
                nextCache=it.optJSONObject("fitReuseCache");it.remove("fitReuseCache")
            }
        }else JSONObject(request(native,revision,"adaptPopulation",JSONObject().put("edition",edition)
                .put("model",previous.model).put("population",input.optJSONObject("population")?:JSONObject())))
        require(model.getString("schema")=="asterion.e08-concept-retrieval/1"&&model.getString("edition")==edition)
        cached=Cached(edition,revision,examples,model,nextCache,nextBasis)
        return model
    }

    fun proposals(native:NativePackage,revision:String,edition:String,source:String,examples:String?,
                  features:JSONObject,signal:CancellationSignal,preparedModel:JSONObject?=null,
                  retained:Map<Int,JSONArray> = emptyMap(),
                  snapshot:com.ailm.android.runtime.CoreOwnerArtworkAnalysis.ConceptSnapshot?=null):JSONArray {
        val model=preparedModel?:snapshot?.let{fitSnapshot(native,revision,edition,it)}?:fit(native,revision,edition,requireNotNull(examples))
        val results=JSONArray()
        data class Query(val scope:String,val embedding:JSONArray,val index:Int?,val imageRegions:JSONArray?=null)
        val queries=mutableListOf<Query>()
        features.optJSONArray("image")?.let{queries.add(Query("image",it,null,com.ailm.android.runtime.CoreE08SceneBag.from(features,requireLearning=false)))}
        val subjects=features.getJSONArray("subjects")
        val ordered=linkedMapOf<Int,JSONArray>()
        for(i in 0 until subjects.length()){
            val row=subjects.getJSONObject(i);val index=row.getInt("subjectIndex")
            val previous=retained[index]
            if(previous!=null)ordered[index]=previous
            else queries.add(Query("subject",row.getJSONArray("embedding"),index))
        }
        fun fields()=JSONObject().put("edition",edition).put("source",source).put("model",model)
        signal.throwIfCanceled()
        val outputs=if(queries.isEmpty())JSONArray() else try{
            val batch=JSONArray(queries.map{q->JSONObject().put("scope",q.scope).put("embedding",q.embedding)
                .also{payload->q.imageRegions?.let{payload.put("imageRegions",it)}}})
            JSONArray(request(native,revision,"predictBatch",fields().put("queries",batch))).also{
                require(it.length()==queries.size)
            }
        }catch(cancel:android.os.OperationCanceledException){throw cancel}
        catch(failure:Exception){
            signal.throwIfCanceled()
            // Older native runtime or a batch exceeding its aggregate real
            // work/output grant: retain the previous per-query path.
            val fallback=JSONArray()
            for(q in queries){
                signal.throwIfCanceled()
                fallback.put(JSONArray(request(native,revision,"predict",fields().put("scope",q.scope).put("embedding",q.embedding).also{payload->q.imageRegions?.let{payload.put("imageRegions",it)}})))
            }
            fallback
        }
        fun append(output:JSONArray,index:Int?):JSONArray{
            val accepted=JSONArray()
            for(j in 0 until output.length()){
                val row=output.getJSONObject(j);require(row.getString("status") in setOf("learned-concept-proposal","learned-positive-retrieval")&&!row.getBoolean("calibrated"))
                if(index!=null)row.put("subjectIndex",index)
                accepted.put(row)
            }
            return accepted
        }
        for(i in queries.indices){
            val q=queries[i];val output=append(outputs.getJSONArray(i),q.index)
            if(q.index==null){for(j in 0 until output.length())results.put(output.getJSONObject(j))}
            else ordered[q.index]=output
        }
        // Preserve the established image-then-subject order exactly.
        for(i in 0 until subjects.length()){
            val index=subjects.getJSONObject(i).getInt("subjectIndex")
            val output=ordered.getValue(index)
            for(j in 0 until output.length())results.put(output.getJSONObject(j))
        }
        return results
    }
}
