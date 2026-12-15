package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/**
 * The producer, fixed consumer, both embedded interpreters and competing
 * K03 have different jobs. A proposal assertion is never a delivery receipt.
 * Keep editable pins tiny; private paths and exclusion sets are reopened
 * from authenticated records only when the comparison is prepared.
 */
internal object NexusCreatorReview {
    const val STRUCTURE="reopen-k03-layout-and-controls"
    const val ROLE="nativeVisualStudy/K03"
    const val FIELD="compositionReview"
    private const val SCHEMA="nexus.composition-consumer/1"
    const val retained="retained-composition"
    const val novel="unfamiliar-composition"
    const val guide="Family ⇥ Creator request ⇥ expected instruction ⇥ retained-composition or unfamiliar-composition ⇥ Illustration request ⇥ expected instruction ⇥ width height ⇥ independent target filename ⇥ each study filename (3 or more)."
    val conditions=setOf(retained,novel)
    private val p=NexusCorpusProtocol
    private val store=NexusIntegratedExecutables

    fun row(parts:List<String>):JSONObject{
        require(parts.size>=11&&parts.none{it.isBlank()}&&parts[3] in conditions){guide}
        require(parts.drop(7).distinct().size==parts.size-7){"A composition target cannot be one of the study originals."}
        val plan=NexusVisualReview.controls(listOf(parts[0],parts[5],parts[6],parts[7]))
        require(!parts[4].trimStart().startsWith('@')){"Use a plain Illustration request."}
        return JSONObject().put("family",parts[0]).put("condition",parts[3]).put("target","K03").put("canvas",plan)
            .put("canvasEmission",NexusVisualReview.EMISSION)
            .put("case",JSONObject().put("utterance",parts[1]).put("brief",parts[2]).put("argument","K03"))
            .put("consumer",JSONObject().put("utterance",parts[4]).put("brief",parts[5]))
    }

    private fun identity(pin:NexusPrivateReviewSource.Binding)=JSONObject().put("profile",pin.profile)
        .put("namespace",pin.namespace).put("revision",pin.revision).put("bytes",pin.bytes).put("sha256",pin.sha)

    fun current(c:Context,signal:CancellationSignal):NexusPrivateReviewSource.Binding{
        val head=checkNotNull(store.current(c,"E01",signal)){"Retain a learned Illustration edition first."}
        return store.generalUse(c,head,signal).binding
    }

    /** Explicitly consent to private issuance before the first exposure.
     * Never use a newly selected consumer in place of the one shown. */
    fun propose(c:Context,spec:JSONObject,consumer:NexusPrivateReviewSource.Binding?,competing:JSONObject?,
                signal:CancellationSignal):JSONObject{
        val marker=if(consumer==null) null else {
            require(current(c,signal)==consumer){"The Illustration edition changed. Reopen this comparison."}
            val rule=NexusKnowledgeFiles.binding(checkNotNull(competing))
            val m=JSONObject().put("schema",SCHEMA).put("issuePrivate",true)
                .put("consumer",identity(consumer)).put("competing",identity(rule))
            control(c,JSONObject().put(FIELD,m),signal)
            m
        }
        return store.updateProbeReview(c,"E09",spec.getString("baseline")){row->
            require(!row.optBoolean("automatic")&&p.same(row,spec)){"Reopen the changed comparison."}
            signal.throwIfCanceled()
            if(marker==null)row.remove(FIELD) else row.put(FIELD,marker)
        }
    }

    fun consumer(c:Context,control:JSONObject)=store.retainedBinding(c,"E01",control.getJSONObject("consumer").getString("sha256"))

    private fun exclusion(c:Context,pin:NexusPrivateReviewSource.Binding,row:JSONObject,auth:JSONObject):JSONArray{
        val evidence=row.getJSONObject("imageEvidence")
        val raw=evidence.getString("scope")
        val approval=p.digest(raw)
        require(evidence.getBoolean("knownHistory")&&evidence.getString("approval")==approval&&
            auth.getString("approvalBinding")==approval&&auth.getString("checkpointSha256")==evidence.getString("checkpoint")){
            "Independent downstream comparison requires complete Illustration provenance."
        }
        val values=sortedSetOf<String>()
        fun add(items:JSONArray){for(i in 0 until items.length())values.add(items.getString(i))}
        fun text(s:String){
            values.add(p.digest(s))
            values.add(p.digest(java.text.Normalizer.normalize(s,java.text.Normalizer.Form.NFC).trim().replace(Regex("\\s+")," ").lowercase()))
        }
        for(name in listOf("roots","resolverRoots","previousSources"))add(evidence.getJSONArray(name))
        text(evidence.getString("brief"))
        val earlier=evidence.getJSONArray("previousBriefs")
        for(i in 0 until earlier.length())text(earlier.getString(i))
        val scope=JSONObject(raw)
        require(scope.getString("profile")=="E01")
        for(name in listOf("selection","heldOut")){
            val entries=scope.getJSONArray(name)
            for(i in 0 until entries.length()){
                val item=entries.getJSONObject(i)
                for(key in listOf("source","identity","work","sha256"))values.add(item.getString(key))
                add(item.getJSONArray("lineage"))
            }
        }
        for(spec in listOfNotNull(store.imageReview(c,"E01"),store.comparison(c,pin)?.optJSONObject("frozenCases"))){
            spec.optJSONArray("used")?.let(::add)
            val cases=spec.getJSONArray("cases")
            for(i in 0 until cases.length()){
                val item=cases.getJSONObject(i)
                for(name in listOf("source","sha256"))if(item.has(name))values.add(item.getString(name))
                for(name in listOf("brief","sceneBrief","argument","rgba"))(item.opt(name) as? String)?.let(::text)
            }
        }
        require(values.isNotEmpty())
        return JSONArray(values.toList())
    }

    fun control(c:Context,spec:JSONObject,signal:CancellationSignal):JSONObject{
        val marker=checkNotNull(spec.optJSONObject(FIELD)){"Before learning, approve a fixed Illustration edition and an independent competing Composition."}
        require(marker.getString("schema")==SCHEMA&&marker.getBoolean("issuePrivate")&&!spec.has("jointKnowledge"))
        val consumer=consumer(c,marker)
        require(p.same(identity(consumer),marker.getJSONObject("consumer")))
        val file=store.retained(c,consumer)
        val row=store.evidence(c,consumer)
        val auth=checkNotNull(store.learningEvidence(row)){"The Illustration interpreter provenance is missing."}
        val resolver=auth.getString("resolverCheckpoint").also{require(p.sha.matches(it))}
        val reference=marker.getJSONObject("competing")
        val rival=NexusKnowledgeFiles.resolve(c,reference.getString("namespace"),reference.getString("sha256"))
        val rule=NexusKnowledgeFiles.binding(rival)
        require(rule.profile=="K03"&&rival.getBoolean("visual")&&p.same(identity(rule),reference))
        val competingEvidence=NexusVisualKnowledge.comparisonEvidence(c,listOf(rival),signal)
        signal.throwIfCanceled()
        return p.copy(marker)
            .put("consumer",identity(consumer).put("manifestChunk",file.manifest).put("resolver",resolver)
                .put("file",store.file(c,consumer).path).put("trust",file.admission.trust))
            .put("competing",identity(rule).put("manifestChunk",rival.getString("manifestChunk"))
                .put("file",NexusKnowledgeFiles.file(c,rule).path).put("trust",NexusKnowledgeFiles.admission(c,rule).trust))
            .put("consumerEvidence",exclusion(c,consumer,row,auth)).put("competingEvidence",competingEvidence)
    }

    // A measured composition is not a generic File Creator or a mutable
    // Library policy. Re-open the exact controls from its signed workload.
    fun check(c:Context,route:NexusMeasuredProduction.Route,signal:CancellationSignal){
        val pin=route.pin
        require(pin.profile=="E09"&&route.pins==null)
        route.check(c)
        val report=checkNotNull(store.comparison(c,pin))
        NexusPairedDecision.verify(report)
        val spec=report.getJSONObject("frozenCases")
        val verified=report.getJSONObject("qualification").getJSONObject("verification")
        require(report.getString("candidate")==pin.sha&&report.getString("state")=="beneficial"&&
            verified.getString("certificateDigest")==route.certificate&&spec.has(FIELD))
        val old=store.retainedBinding(c,"E09",report.getString("baseline"))
        NexusJointActivation.requirePair(c,"E09",report,store.evidence(c,old),store.evidence(c,pin),verified,signal)
        NexusCanvasCapacity.inspect(c,consumer(c,spec.getJSONObject(FIELD)),signal)
        route.check(c)
    }

    fun pins(vector:JSONObject,control:JSONObject){
        require(vector.length()==1&&vector.has("E07"))
        val consumer=control.getJSONObject("consumer")
        vector.put("consumer:E01",consumer.getString("sha256")).put("consumer:E07",consumer.getString("resolver"))
            .put("competing:K03",control.getJSONObject("competing").getString("sha256"))
    }
}
