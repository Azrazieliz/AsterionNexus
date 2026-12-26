package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import android.util.AtomicFile
import androidx.work.*
import org.json.JSONObject
import org.json.JSONArray
import kotlinx.serialization.json.*
import java.io.File

/** The File Creator's future test-driven curriculum. A rated file is a
 * source of owner preference, never proof of its asserted facts. Reopen
 * its exact independent signed closure before retaining measured feedback;
 * this is an evidence bank and does not start E09 itself. */
internal object NexusCreatorLabFeedback {
    private val p=NexusCorpusProtocol
    private fun root(c:Context)=File(c.noBackupFilesDir.canonicalFile,"nexus-creator-lab-feedback").also{
        require(it.canonicalFile==it&&(it.isDirectory||it.mkdirs()))
    }
    private fun record(c:Context,sha:String)=AtomicFile(File(root(c),"$sha.signed").also{require(p.sha.matches(sha)&&it.canonicalFile==it)})
    private fun construction(c:Context,sha:String)=AtomicFile(File(root(c),"$sha.construction.signed").also{
        require(p.sha.matches(sha)&&it.canonicalFile==it)
    })

    /** Retain the actual typed construction proposal, not just its section
     * names. It is an output-structure example only: a signed closure does
     * not establish factual truth or artistic quality. The owner's rating
     * remains a preference used when choosing examples. */
    fun retainConstruction(c:Context,row:JSONObject,candidate:JsonObject,s:CancellationSignal){
        if(candidate["portableClosure"]?.jsonPrimitive?.booleanOrNull!=true)return
        val proof=candidate["construction"]?.jsonObject?:return
        val proposal=proof["proposal"]?.jsonObject?:return
        val exact=proposal.toString()
        val raw=p.utf8(exact)
        // The existing signed local lesson container has a real 9 MiB read
        // limit; this is a structural continuation sample, not the file size.
        if(raw.size !in 32..4_194_304)return
        require(candidate.getValue("namespace").jsonPrimitive.content==row.getString("namespace")&&
            candidate.getValue("derivative").jsonPrimitive.content==row.getString("profile")&&
            proof.getValue("sourceRevision").jsonPrimitive.content==row.getString("producerRevision")&&
            proposal.getValue("derivative").jsonPrimitive.content==row.getString("profile"))
        require(p.sha.matches(row.getString("creationResultSha256")))
        s.throwIfCanceled()
        val body=JSONObject().put("schema","nexus.creator-complete-proposal-example/1")
            .put("namespace",row.getString("namespace")).put("revision",row.getString("revision"))
            .put("fileSha256",row.getString("sha256")).put("manifestChunk",row.getString("manifestChunk"))
            .put("profile",row.getString("profile")).put("sourceRevision",row.getString("producerRevision"))
            .put("creationResultSha256",row.getString("creationResultSha256"))
            .put("proposalSha256",NexusCreatorIntake.hash(raw)).put("proposal",exact)
            .put("semanticAssertionTruthVerified",false).put("productionQualityAccepted",false)
        // A post-lowering proposal can contain automatically installed
        // mechanisms. Teach the exact PRE-lowering tree and the exact
        // context sent to the decoder, never its augmented output.
        proof["trainingPair"]?.jsonObject?.let{pair->
            if(pair["schema"]?.jsonPrimitive?.content=="asterion.creator-construction-pair/1"&&
                pair["tree"]?.jsonObject?.get("derivative")?.jsonPrimitive?.content==row.getString("profile")&&
                pair["context"] is JsonObject){
                val rawPair=pair.toString()
                if(p.utf8(rawPair).size+p.utf8(body.toString()).size<=4_194_304)
                    body.put("trainingPair",rawPair).put("trainingPairSha256",p.digest(rawPair))
            }
        }
        NexusPhoneReview.save(construction(c,row.getString("sha256")),body)
    }
    private fun retainedConstruction(c:Context,pin:NexusPrivateReviewSource.Binding):JSONObject?{
        val value=NexusPhoneReview.load(construction(c,pin.sha))?:return null
        val row=NexusKnowledgeFiles.metadata(c,pin)
        require(value.getString("schema")=="nexus.creator-complete-proposal-example/1"&&
            value.getString("fileSha256")==pin.sha&&value.getString("revision")==pin.revision&&
            value.getString("namespace")==pin.namespace&&value.getString("profile")==pin.profile&&
            value.getString("manifestChunk")==row.getString("manifestChunk")&&
            value.getString("creationResultSha256")==row.getString("creationResultSha256")&&
            value.getString("sourceRevision")==row.getString("producerRevision")&&
            NexusCreatorIntake.hash(p.utf8(value.getString("proposal")))==value.getString("proposalSha256"))
        return value
    }

    fun enqueue(c:Context,pin:NexusPrivateReviewSource.Binding){
        if(pin.kind!="knowledge"||pin.profile=="K07")return
        val work=OneTimeWorkRequestBuilder<NexusCreatorLabFeedbackWorker>().setInputData(workDataOf("namespace" to pin.namespace,"sha" to pin.sha))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork("nexus-creator-lab-feedback:"+pin.sha,ExistingWorkPolicy.KEEP,work)
    }
    fun verify(c:Context,pin:NexusPrivateReviewSource.Binding,s:CancellationSignal):JSONObject{
        val row=NexusKnowledgeFiles.metadata(c,pin)
        val existing=NexusPhoneReview.load(record(c,pin.sha))
        if(existing!=null&&existing.optString("schema")=="nexus.creator-laboratory-observation/3"){
            require(existing.getString("revision")==pin.revision&&existing.getString("namespace")==pin.namespace)
            return existing
        }
        val measured=NexusVisualKnowledge.read(c,pin,s){native->
            val closure=JSONObject(native.request("{\"method\":\"verifyClosure\",\"semanticTables\":true}"))
            require(closure.getBoolean("complete")&&closure.getJSONObject("report").getString("signedManifestChunk")==row.getString("manifestChunk"))
            val cap=JSONObject(native.request("{\"method\":\"capabilities\"}"))
            require(cap.getString("namespace")==pin.namespace&&cap.getString("revision")==pin.revision&&
                cap.getString("profile")==pin.profile&&cap.getString("authority")=="Authorized"&&!cap.getBoolean("edit"))
            val query=JSONObject().put("method","nativeQuery").put("operation","manifestMetadata")
                .put("namespace",pin.namespace).put("revision",pin.revision).put("manifestChunk",row.getString("manifestChunk"))
            val manifest=JSONObject(native.request(query.toString()))
            require(manifest.getBoolean("complete")&&manifest.getString("revision")==pin.revision&&manifest.getString("namespace")==pin.namespace)
            val root=manifest.getJSONObject("exports").getJSONObject("asterion.profile").getString("object")
            query.remove("manifestChunk")
            val objects=JSONObject(native.request(query.put("operation","get").put("kind","objects").put("id",root).toString()))
            require(objects.getJSONArray("records").length()==1&&objects.getJSONArray("records").getJSONObject(0).getString("id")==root)
            val observation=JSONObject().put("schema","nexus.creator-laboratory-observation/3").put("namespace",pin.namespace).put("revision",pin.revision)
                .put("sha256",pin.sha).put("profile",pin.profile).put("manifestChunk",row.getString("manifestChunk"))
                .put("nativeClosureVerified",true).put("profileObject",root).put("manifestDigest",p.digest(manifest))
                .put("semanticAssertionTruthVerified",false).put("productionQualityAccepted",false)
            val actual=objects.getJSONArray("records").getJSONObject(0).getJSONObject("payload")
            val derivative=JSONObject(native.request("{\"method\":\"derivativeValidate\"}"))
            require(derivative.getString("state")=="structurally-admissible")
            observation.put("testedNativeStructure",JSONObject().put("profile",pin.profile)
                .put("operations",JSONArray(actual.getJSONObject("operations").keys().asSequence().sorted().toList()))
                .put("contentRoles",JSONArray(actual.getJSONObject("content").keys().asSequence().sorted().toList())))
            val operational=NexusCreatorDomainTrials.evaluate(pin.profile,actual.optJSONObject("data")?:JSONObject(),
                manifest.getJSONObject("exports"),s::throwIfCanceled){operation,input->
                val response=JSONObject(native.request(JSONObject().put("method","nativeInvoke")
                    .put("operation",operation).put("inputs",input).toString()))
                response.getJSONObject("result")
            }
            observation.put("domainOperationTests",operational)
            if(pin.profile=="K02"){
                val policy=objects.getJSONArray("records").getJSONObject(0).getJSONObject("payload")
                    .optJSONObject("data")?.optJSONObject("methodology")?.optJSONObject("writtenPolicy")
                val tests=if(policy!=null&&manifest.getJSONObject("exports").has("methodology.evaluate-written")){
                    val plan=NexusWrittenMethodologyTrials.plan(policy)
                    NexusWrittenMethodologyTrials.evaluate(plan,{input->
                        val response=JSONObject(native.request(JSONObject().put("method","nativeInvoke")
                            .put("operation","methodology.evaluate-written").put("inputs",input).toString()))
                        response.getJSONObject("result")
                    },s::throwIfCanceled)
                }else JSONObject().put("state","no-owned-written-evaluator")
                observation.put("writtenTrials",tests)
                if(policy!=null&&tests.optInt("total")>0&&tests.optInt("matched")==tests.optInt("total")){
                    // This is a verified structural teaching sample, not the
                    // author document or a claim that the authored rule is true.
                    observation.put("testedRuleStructure",JSONObject().put("schema",policy.getString("schema"))
                        .put("rules",policy.getJSONArray("rules")))
                }
            }
            observation
        }
        row.optString("producerSha256").takeIf(p.sha::matches)?.let{sha->
            val producer=runCatching{NexusIntegratedExecutables.retainedBinding(c,"E09",sha)}.getOrNull()
            if(producer!=null&&producer.namespace==row.optString("producer")&&producer.revision==row.optString("producerRevision"))
                measured.put("creatorSha256",sha).put("creatorRevision",producer.revision).put("creatorNamespace",producer.namespace)
        }
        s.throwIfCanceled();NexusPhoneReview.save(record(c,pin.sha),measured);return measured
    }
    fun testedConstructions(c:Context,s:CancellationSignal,maximum:Int,learned:Set<String> = emptySet(),
                            profile:String?=null):List<JSONObject>{
        require(maximum>0)
        return testedConstructionSequence(c,s,learned,profile).take(maximum).toList()
    }
    fun testedConstructionSequence(c:Context,s:CancellationSignal,learned:Set<String> = emptySet(),
                                   profile:String?=null,excluded:(String)->Boolean={false}):Sequence<JSONObject>{
        // Rank exact independent constructions from the current store;
        // unrated verified outputs remain eligible. No owner rating is a
        // target or factual label. A damaged revision does not block others.
        return NexusKnowledgeFiles.entries(c,s).asSequence().filter{it.optString("profile") in setOf("K01","K02","K03","K04","K05","K06")&&
            (profile==null||it.optString("profile")==profile)}
            .map{row->NexusKnowledgeFiles.binding(row)}.filterNot{excluded(it.sha)}
            .map{pin->pin to NexusKnowledgeRatings.get(c,pin)}
            .sortedWith(compareBy<Pair<NexusPrivateReviewSource.Binding,Int>>{it.first.sha in learned}
                .thenByDescending{it.second}.thenBy{it.first.sha})
            .mapNotNull{(pin,rating)->
                s.throwIfCanceled()
                val test=try{verify(c,pin,s)}catch(stop:android.os.OperationCanceledException){throw stop}
                    catch(_:Exception){s.throwIfCanceled();return@mapNotNull null}
                val structure=test.optJSONObject("testedNativeStructure")?:return@mapNotNull null
                val output=JSONObject().put("native",structure)
                test.optJSONObject("testedRuleStructure")?.let{output.put("writtenRules",it)}
                val operational=test.optJSONObject("domainOperationTests")
                val written=test.optJSONObject("writtenTrials")
                val checkedDomain=(operational?.optInt("total")?:0)>0&&operational?.optInt("passed")==operational?.optInt("total")||
                    (written?.optInt("total")?:0)>0&&written?.optInt("matched")==written?.optInt("total")
                JSONObject().put("namespace",pin.namespace).put("revision",pin.revision).put("fileSha256",pin.sha).put("profile",pin.profile)
                    .put("structure",output).put("observationSha256",p.digest(test)).put("ownerRating",rating)
                    .put("operationalTestPassed",checkedDomain)
                    .apply{runCatching{retainedConstruction(c,pin)}.getOrNull()?.let{full->put("fullProposal",full.getString("proposal"))
                        .put("proposalSha256",full.getString("proposalSha256"))
                        full.optString("trainingPair").takeIf{it.isNotBlank()}?.let{pair->
                            require(p.digest(pair)==full.getString("trainingPairSha256"))
                            put("trainingPair",pair).put("trainingPairSha256",full.getString("trainingPairSha256"))
                        }}}
            }.distinctBy{it.getString("namespace")}
    }
    fun ranked(c:Context,s:CancellationSignal):List<JSONObject>{
        // Scores are read from the same authoritative rating store each time;
        // clearing or revising one does not duplicate its training weight.
        return NexusKnowledgeRatings.rated(c,s).filter{it.pin.profile!="K07"}.mapNotNull{rated->
            s.throwIfCanceled()
            val test=NexusPhoneReview.load(record(c,rated.pin.sha))?:return@mapNotNull null
            require(test.getString("namespace")==rated.pin.namespace&&test.getString("revision")==rated.pin.revision)
            p.copy(test).put("ownerRating",rated.score)
        }
    }
}
class NexusCreatorLabFeedbackWorker(c:Context,p:WorkerParameters):Worker(c,p){
    private val signal=CancellationSignal()
    override fun onStopped(){signal.cancel();super.onStopped()}
    override fun doWork():Result{
        val namespace=inputData.getString("namespace")?:return Result.failure()
        val sha=inputData.getString("sha")?:return Result.failure()
        return try{
            val row=NexusKnowledgeFiles.resolve(applicationContext,namespace,sha)
            val pin=NexusKnowledgeFiles.binding(row)
            NexusCreatorLabFeedback.verify(applicationContext,pin,signal)
            Result.success()
        }catch(_:android.os.OperationCanceledException){Result.retry()}
        catch(_:Exception){if(runAttemptCount<3)Result.retry()else Result.failure()}
    }
}
