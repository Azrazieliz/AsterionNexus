package com.asterion.nexus

import com.ailm.android.runtime.PersonalRating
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

    private fun payload(c:Context,sha:String,kind:String,digest:String)=File(root(c),"$sha.$kind-$digest.json").also{
        require(p.sha.matches(sha)&&p.sha.matches(digest)&&kind in setOf("proposal","pair","scoped","source-scoped")&&it.canonicalFile==it)
    }
    private fun retainPayload(c:Context,sha:String,kind:String,raw:ByteArray,s:CancellationSignal):String{
        val digest=NexusCreatorIntake.hash(raw);val file=payload(c,sha,kind,digest)
        if(NexusOriginalStore.matches(file,raw.size.toLong(),digest){s.throwIfCanceled()})return digest
        require(NexusPhoneBudget.spendable(file.parentFile!!)>=raw.size.toLong()){"Free space to retain the actual Creator feedback"}
        val target=AtomicFile(file);val out=target.startWrite()
        try{
            var at=0
            while(at<raw.size){s.throwIfCanceled();val n=minOf(raw.size-at,1 shl 20);out.write(raw,at,n);at+=n}
            out.fd.sync();target.finishWrite(out)
        }catch(e:Throwable){target.failWrite(out);throw e}
        require(NexusOriginalStore.matches(file,raw.size.toLong(),digest){s.throwIfCanceled()})
        return digest
    }
    private fun reopenPayload(c:Context,sha:String,kind:String,bytes:Long,digest:String,s:CancellationSignal):String?{
        require(bytes>0&&p.sha.matches(digest))
        val file=payload(c,sha,kind,digest)
        // The entire exact output survives independently of whichever
        // numerical request window happens to fit this phone today.
        require(file.isFile&&file.length()==bytes)
        if(bytes>NexusJournalWire.request)return null
        try{NexusJournalWire.admit(bytes.toInt(),NexusJournalWire.request,8)}
        catch(_:NexusResidentBudget.MemoryPressure){return null}
        require(NexusOriginalStore.matches(file,bytes,digest){s.throwIfCanceled()})
        return file.readText(Charsets.UTF_8).also{require(p.digest(it)==digest)}
    }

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
        require(raw.isNotEmpty())
        require(candidate.getValue("namespace").jsonPrimitive.content==row.getString("namespace")&&
            candidate.getValue("derivative").jsonPrimitive.content==row.getString("profile")&&
            proof.getValue("sourceRevision").jsonPrimitive.content==row.getString("producerRevision")&&
            proposal.getValue("derivative").jsonPrimitive.content==row.getString("profile"))
        require(p.sha.matches(row.getString("creationResultSha256")))
        s.throwIfCanceled()
        val fileSha=row.getString("sha256")
        val body=JSONObject().put("schema","nexus.creator-complete-proposal-example/2")
            .put("namespace",row.getString("namespace")).put("revision",row.getString("revision"))
            .put("fileSha256",row.getString("sha256")).put("manifestChunk",row.getString("manifestChunk"))
            .put("profile",row.getString("profile")).put("sourceRevision",row.getString("producerRevision"))
            .put("creationResultSha256",row.getString("creationResultSha256"))
            .put("proposalSha256",retainPayload(c,fileSha,"proposal",raw,s)).put("proposalBytes",raw.size.toLong())
            .put("semanticAssertionTruthVerified",false).put("productionQualityAccepted",false)
        // A post-lowering proposal can contain automatically installed
        // mechanisms. Teach the exact PRE-lowering tree and the exact
        // context sent to the decoder, never its augmented output.
        proof["trainingPair"]?.jsonObject?.let{pair->
            if(pair["schema"]?.jsonPrimitive?.content=="asterion.creator-construction-pair/1"&&
                pair["tree"]?.jsonObject?.get("derivative")?.jsonPrimitive?.content==row.getString("profile")&&
                pair["context"] is JsonObject){
                val rawPair=p.utf8(pair.toString())
                body.put("trainingPairSha256",retainPayload(c,fileSha,"pair",rawPair,s)).put("trainingPairBytes",rawPair.size.toLong())
                    .put("teachingAttribution",NexusCreatorTeachingAttribution.assess(proposal,pair,proof))
            }
        }
        NexusCreatorScopedFeedback.retain(proposal,proof)?.let{scoped->
            val bytes=p.utf8(scoped.toString())
            body.put("scopedPairSha256",retainPayload(c,fileSha,"scoped",bytes,s)).put("scopedPairBytes",bytes.size.toLong())
        }
        NexusCreatorScopedFeedback.sourceCourse(proof)?.let{scoped->
            val bytes=p.utf8(scoped.toString())
            body.put("sourceScopedPairSha256",retainPayload(c,fileSha,"source-scoped",bytes,s)).put("sourceScopedPairBytes",bytes.size.toLong())
        }
        // The signed result may already be visible in the incremental
        // index. Stage a durable hint before the proof commit so interruption
        // cannot advance the teaching frontier past the only exact source.
        // Failure to enroll is not failure of the original Knowledge.
        runCatching{NexusCreatorAutoStudy.stageConstruction(c,row.getString("namespace"),fileSha,row.getString("profile"))}
        NexusPhoneReview.save(construction(c,fileSha),body)
        // If a transient database failure preceded the proof commit, one
        // idempotent retry may still stage it without redoing the proposal.
        runCatching{
            NexusCreatorAutoStudy.stageConstruction(c,row.getString("namespace"),fileSha,row.getString("profile"))
            NexusCreatorAutoStudy.constructionReady(c,fileSha,s)
        }
    }
    private fun retainedConstruction(c:Context,pin:NexusPrivateReviewSource.Binding,s:CancellationSignal):JSONObject?{
        val value=NexusPhoneReview.load(construction(c,pin.sha))?:return null
        val row=NexusKnowledgeFiles.metadata(c,pin)
        val schema=value.getString("schema")
        require(schema in setOf("nexus.creator-complete-proposal-example/1","nexus.creator-complete-proposal-example/2")&&
            value.getString("fileSha256")==pin.sha&&value.getString("revision")==pin.revision&&
            value.getString("namespace")==pin.namespace&&value.getString("profile")==pin.profile&&
            value.getString("manifestChunk")==row.getString("manifestChunk")&&
            value.getString("creationResultSha256")==row.getString("creationResultSha256")&&
            value.getString("sourceRevision")==row.getString("producerRevision"))
        if(schema.endsWith("/1")){
            require(NexusCreatorIntake.hash(p.utf8(value.getString("proposal")))==value.getString("proposalSha256"))
            return value
        }
        reopenPayload(c,pin.sha,"proposal",value.getLong("proposalBytes"),value.getString("proposalSha256"),s)?.let{value.put("proposal",it)}
        if(value.has("trainingPairBytes"))reopenPayload(c,pin.sha,"pair",value.getLong("trainingPairBytes"),value.getString("trainingPairSha256"),s)
            ?.let{value.put("trainingPair",it)}
        if(value.has("scopedPairBytes"))reopenPayload(c,pin.sha,"scoped",value.getLong("scopedPairBytes"),value.getString("scopedPairSha256"),s)
            ?.let{value.put("scopedPair",it)}
        if(value.has("sourceScopedPairBytes"))reopenPayload(c,pin.sha,"source-scoped",value.getLong("sourceScopedPairBytes"),value.getString("sourceScopedPairSha256"),s)
            ?.let{value.put("sourceScopedPair",it)}
        value.optString("trainingPair").takeIf{it.isNotBlank()}?.let{raw->
            // Existing retained files can yield this new independent source
            // course without reconstructing or silently upgrading their
            // original accepted Knowledge.
            val old=runCatching{Json.parseToJsonElement(raw).jsonObject}.getOrNull()
            val stored=value.optString("sourceScopedPair").takeIf(String::isNotBlank)?.let{
                runCatching{Json.parseToJsonElement(it).jsonObject["scope"]?.jsonObject?.get("schema")?.jsonPrimitive?.contentOrNull}.getOrNull()
            }
            if(old!=null&&stored!=NexusCreatorScopedFeedback.SOURCE_COMPLETION)
                NexusCreatorScopedFeedback.sourceCourse(buildJsonObject{put("trainingPair",old)})?.let{
                    if(stored==null||it["scope"]?.jsonObject?.get("schema")?.jsonPrimitive?.contentOrNull==NexusCreatorScopedFeedback.SOURCE_COMPLETION)
                        value.put("sourceScopedPair",it.toString()).put("sourceScopedPairSha256",p.digest(it.toString()))
                            .put("sourceScopedPairBytes",p.utf8(it.toString()).size.toLong())
                }
        }
        return value
    }

    fun enqueue(c:Context,pin:NexusPrivateReviewSource.Binding){
        if(pin.kind!="knowledge"||pin.profile=="K07")return
        val work=OneTimeWorkRequestBuilder<NexusCreatorLabFeedbackWorker>().setInputData(workDataOf("namespace" to pin.namespace,"sha" to pin.sha))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork("nexus-creator-lab-feedback:"+pin.sha,ExistingWorkPolicy.KEEP,work)
    }
    fun enqueueTaxonomy(c:Context,pin:NexusPrivateReviewSource.Binding,family:String,term:String){
        if(pin.kind!="first"||pin.profile!="K07")return
        require(family.isNotBlank()&&term.isNotBlank()&&p.sha.matches(pin.sha))
        val work=OneTimeWorkRequestBuilder<NexusCreatorLabFeedbackWorker>().setInputData(workDataOf(
            "namespace" to pin.namespace,"sha" to pin.sha,"family" to family,"term" to term))
            .setConstraints(Constraints.Builder().setRequiresBatteryNotLow(true).setRequiresStorageNotLow(true).build()).build()
        WorkManager.getInstance(c).enqueueUniqueWork("nexus-creator-taxonomy-feedback:"+p.digest(pin.sha+":"+family+":"+term),ExistingWorkPolicy.KEEP,work)
    }
    fun verify(c:Context,pin:NexusPrivateReviewSource.Binding,s:CancellationSignal):JSONObject{
        val row=NexusKnowledgeFiles.metadata(c,pin)
        val existing=NexusPhoneReview.load(record(c,pin.sha))
        if(existing!=null&&existing.optString("schema")=="nexus.creator-laboratory-observation/4"){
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
            val observation=JSONObject().put("schema","nexus.creator-laboratory-observation/4").put("namespace",pin.namespace).put("revision",pin.revision)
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
                .put("testedOperationSource",NexusCreatorDomainTrials.sourceProjection(pin.profile,actual.optJSONObject("data")?:JSONObject()))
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
    /** K07 lives under independent taxonomy authority. Its exact read-only
     * semantic pairs can teach a proposal, but never masquerade as a
     * Creator-produced, downstream-qualified complete Knowledge file. */
    fun taxonomyLesson(c:Context,s:CancellationSignal,learned:Set<String>,excluded:(String)->Boolean,
                       fits:((JSONObject)->Boolean)?):JSONObject?=try{
        NexusCreatorTaxonomyLessons.select(c,s,learned,excluded,fits)
    }catch(stop:android.os.OperationCanceledException){throw stop}
    catch(_:Exception){s.throwIfCanceled();null}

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
            .map{pin->Triple(pin,NexusKnowledgeRatings.get(c,pin),runCatching{NexusCreatorDownstreamFeedback.summary(c,pin)}.getOrDefault(JSONObject()))}
            .sortedWith(compareBy<Triple<NexusPrivateReviewSource.Binding,Int,JSONObject>>{it.first.sha in learned}
                .thenByDescending{NexusCreatorDownstreamFeedback.priority(it.third)}.thenByDescending{PersonalRating.value(it.second)?:0}.thenBy{it.first.sha})
            .mapNotNull{(pin,rating,downstream)->testedRow(c,pin,rating,downstream,s)}
            .distinctBy{it.getString("namespace")}
    }
    /** Reopen just the actual newly verified revision. An auto-study offer
     * does not enumerate the existing Knowledge population to find itself. */
    /** A construction receipt is only a discovery hint. Reopen its exact
     * signed closure and actual attributed training pair before admission. */
    fun retainedConstructionPresent(c:Context,sha:String):Boolean{
        val file=construction(c,sha).baseFile
        return file.isFile||File(file.path+".bak").isFile
    }
    fun eligibleExactTeaching(c:Context,pin:NexusPrivateReviewSource.Binding,s:CancellationSignal):Boolean{
        if(pin.kind!="knowledge"||pin.profile !in setOf("K01","K02","K03","K04","K05","K06"))return false
        return exactTeachingRow(c,pin,s)!=null
    }
    internal fun exactTeachingRow(c:Context,pin:NexusPrivateReviewSource.Binding,s:CancellationSignal):JSONObject?{
        if(pin.kind!="knowledge"||pin.profile !in setOf("K01","K02","K03","K04","K05","K06"))return null
        val row=testedRow(c,pin,NexusKnowledgeRatings.get(c,pin),JSONObject(),s)?:return null
        return row.takeIf{it.optBoolean("operationalTestPassed")&&
            (it.optString("trainingPair").isNotBlank()||it.optString("scopedTrainingPair").isNotBlank())||
            it.optString("sourceScopedTrainingPair").isNotBlank()}
    }
    private fun testedRow(c:Context,pin:NexusPrivateReviewSource.Binding,rating:Int,downstream:JSONObject,s:CancellationSignal):JSONObject?{
                s.throwIfCanceled()
                val test=try{verify(c,pin,s)}catch(stop:android.os.OperationCanceledException){throw stop}
                    catch(_:Exception){s.throwIfCanceled();return null}
                val structure=test.optJSONObject("testedNativeStructure")?:return null
                val output=JSONObject().put("native",structure)
                test.optJSONObject("testedRuleStructure")?.let{output.put("writtenRules",it)}
                val operational=test.optJSONObject("domainOperationTests")
                val written=test.optJSONObject("writtenTrials")
                val operationalTotal=operational?.optInt("total")?:0
                val writtenTotal=written?.optInt("total")?:0
                // A positive boundary probe cannot mask a known failure in
                // another independently exercised part of the same file.
                val checkedDomain=(operationalTotal>0||writtenTotal>0)&&
                    (operationalTotal==0||operational?.optInt("passed")==operationalTotal)&&
                    (writtenTotal==0||written?.optInt("matched")==writtenTotal)
                return JSONObject().put("namespace",pin.namespace).put("revision",pin.revision).put("fileSha256",pin.sha).put("profile",pin.profile)
                    .put("structure",output).put("observationSha256",p.digest(test)).put("ownerRating",PersonalRating.value(rating)?:JSONObject.NULL).put("ratingScale",PersonalRating.SCHEMA)
                    .put("studyPriority",PersonalRating.value(rating)?.let{(it+100)/2.0}?:50.0)
                    .put("operationalTestPassed",checkedDomain).put("downstreamEvidence",downstream)
                    .apply{(try{retainedConstruction(c,pin,s)}catch(stop:android.os.OperationCanceledException){throw stop}
                        catch(_:Exception){s.throwIfCanceled();null})?.let{full->
                        full.optString("proposal").takeIf{it.isNotBlank()}?.let{proposal->put("fullProposal",proposal)
                            .put("proposalSha256",full.getString("proposalSha256"))}
                        full.optString("trainingPair").takeIf{it.isNotBlank()}?.let{pair->
                            require(p.digest(pair)==full.getString("trainingPairSha256"))
                            val sourceProposal=full.optString("proposal").takeIf{it.isNotBlank()}
                            val comparisonBytes=Math.addExact(full.optLong("proposalBytes",sourceProposal?.length?.toLong()?.times(4)?:0),
                                full.optLong("trainingPairBytes",pair.length.toLong()*4))
                            val fits=sourceProposal!=null&&NexusJournalWire.admitLocal(comparisonBytes,12)
                            val proposal=if(fits)Json.parseToJsonElement(checkNotNull(sourceProposal)).jsonObject else null
                            val pairValue=if(fits)Json.parseToJsonElement(pair).jsonObject else null
                            val attribution=full.optJSONObject("teachingAttribution")?:proposal?.let{
                                NexusCreatorTeachingAttribution.assess(it,checkNotNull(pairValue),null)
                            }?:JSONObject().put("schema",NexusCreatorTeachingAttribution.SCHEMA)
                                .put("state","exact-proposal-unavailable").put("eligibleForIndependentOperationTest",false)
                            put("teachingAttribution",attribution)
                            // An exact signed attribution never substitutes
                            // for the original decoder and final proposal bytes.
                            if(attribution.optString("schema")==NexusCreatorTeachingAttribution.SCHEMA&&
                                attribution.optBoolean("eligibleForIndependentOperationTest")&&proposal!=null&&
                                NexusCreatorTeachingAttribution.sameTree(checkNotNull(pairValue).getValue("tree").jsonObject,proposal)&&
                                NexusCreatorDomainTrials.matchesTestedSource(pin.profile,JSONObject(proposal.toString()),test)){
                                put("trainingPair",pair).put("trainingPairSha256",full.getString("trainingPairSha256"))
                            }
                        }
                        full.optString("sourceScopedPair").takeIf{it.isNotBlank()}?.let{raw->
                            require(p.digest(raw)==full.getString("sourceScopedPairSha256"))
                            if(NexusJournalWire.admitLocal(full.getLong("sourceScopedPairBytes"),12)){
                                NexusCreatorScopedFeedback.sourceTested(raw,pin,test)?.let{pair->
                                    put("sourceScopedTrainingPair",pair).put("sourceScopedTrainingPairSha256",p.digest(pair))
                                }
                            }
                        }
                        full.optString("scopedPair").takeIf{it.isNotBlank()}?.let{raw->
                            require(p.digest(raw)==full.getString("scopedPairSha256"))
                            val exact=full.optString("proposal").takeIf{it.isNotBlank()}
                            if(exact!=null&&NexusJournalWire.admitLocal(Math.addExact(full.getLong("proposalBytes"),full.getLong("scopedPairBytes")),12)){
                                NexusCreatorScopedFeedback.tested(raw,Json.parseToJsonElement(exact).jsonObject,pin,test,checkedDomain)?.let{pair->
                                    put("scopedTrainingPair",pair).put("scopedTrainingPairSha256",p.digest(pair))
                                }
                            }
                        }
                        }}
    }
    fun ranked(c:Context,s:CancellationSignal):List<JSONObject>{
        // Scores are read from the same authoritative rating store each time;
        // clearing or revising one does not duplicate its training weight.
        return NexusKnowledgeRatings.rated(c,s).filter{it.pin.profile!="K07"}.mapNotNull{rated->
            s.throwIfCanceled()
            val test=NexusPhoneReview.load(record(c,rated.pin.sha))?:return@mapNotNull null
            require(test.getString("namespace")==rated.pin.namespace&&test.getString("revision")==rated.pin.revision)
            p.copy(test).put("ownerRating",rated.score).put("ratingScale",PersonalRating.SCHEMA).put("studyPriority",(rated.score+100)/2.0)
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
            val family=inputData.getString("family")
            val term=inputData.getString("term")
            if(family!=null&&term!=null){
                val row=NexusK07Transfer.resolve(applicationContext,namespace,sha)
                val pin=NexusFirstFiles.binding(row)
                NexusCreatorAutoStudy.offerTaxonomy(applicationContext,pin,family,term,signal)
            }else{
                val row=NexusKnowledgeFiles.resolve(applicationContext,namespace,sha)
                val pin=NexusKnowledgeFiles.binding(row)
                NexusCreatorLabFeedback.verify(applicationContext,pin,signal)
                NexusCreatorAutoStudy.offer(applicationContext,pin,signal)
            }
            Result.success()
        }catch(_:android.os.OperationCanceledException){Result.retry()}
        catch(_:Exception){if(runAttemptCount<3)Result.retry()else Result.failure()}
    }
}
