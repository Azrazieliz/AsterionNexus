package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/**
 * A combination is local to one producer. The interpreter is physically
 * lowered into its immutable package. Knowledge is referenced by immutable
 * package SHA (including its signed parent pins), NOT by the mutable Library
 * head. A producer switch must never change another consumer's Library.
 *
 * The evaluator contract reserves E07 for the exact embedded checkpoint,
 * Kxx:namespace for each selected root, and parent:Kxx:namespace for each
 * additional transitive dependency. A signed hash for some other dependency
 * cannot authorize a different execution path. These receipts don't certify
 * any result made with custom inputs or outside the measured conditions.
 */
internal object NexusJointActivation {
    private val p=NexusCorpusProtocol
    private val store=NexusIntegratedExecutables
    private const val FIELD="jointKnowledge"
    private const val SCHEMA="nexus.production-knowledge-pair/1"
    private const val CHANGED="nexus.production-knowledge-pair/2"
    internal fun changesAllowed(profile:String)=profile=="E01"||profile=="E02"||profile=="E03"||profile=="E04"||profile=="E05"||profile=="E06"||profile=="E07"||profile=="E08"||profile=="E09"
    private fun matched(profile:String,selection:JSONObject?,old:JSONObject,next:JSONObject){
        if(selection?.optString("schema")!=CHANGED)return
        require(changesAllowed(profile))
        val roles=old.keys().asSequence().toSet()+next.keys().asSequence().toSet()
        require(old.has("E07")==next.has("E07")&&(old.has("E07")||profile!="E07")){
            "Compare two editions sharing the same direct Voice or interpreted operation."
        }
        for(role in roles)if(role!="E07"){
            val absent=p.digest("asterion.knowledge.absent/1/"+role)
            for(vector in listOf(old,next)){
                if(vector.has(role))require(vector.getString(role)!=absent)
                else vector.put(role,absent)
            }
        }
    }
    fun key(row:JSONObject)=row.getString("profile")+":"+row.getString("namespace")

    fun operation(profile:String):String=when(profile){
        "E01","E02"->"produce/image"
        "E03"->"produce/geometry"
        "E04"->"produce/animation"
        "E05"->"produce/sound"
        "E06"->"produce/voice"
        "E07"->"produce/document"
        "E08"->"produce/identification"
        "E09"->"produce/knowledge-proposal"
        else->error("Unsupported producer")
    }

    private fun pair(spec:JSONObject):JSONObject?{
        if(!spec.has(FIELD))return null
        return spec.getJSONObject(FIELD).also{value->
            val old=value.getJSONObject("before")
            val next=value.getJSONObject("after")
            if(value.getString("schema")==CHANGED)require(old.length()+next.length()>0)
            else require(value.getString("schema")==SCHEMA&&old.length()>0&&
                old.keys().asSequence().toSet()==next.keys().asSequence().toSet()){
                "The two arms must contain the same Knowledge identities"
            }
        }
    }

    // Only token-sized pins cross the approval and identity files.
    private fun roots(c:Context,profile:String,pins:JSONObject):List<JSONObject>{
        if(changesAllowed(profile)&&pins.length()==0)return emptyList()
        require(profile!="E09"&&pins.length() in 1..(if(profile=="E08")13 else 6))
        return pins.keys().asSequence().sorted().map{role->
            val namespace=role.substringAfter(':')
            val sha=pins.getString(role)
            require(p.uuid.matches(namespace)&&p.sha.matches(sha))
            val row=if(role.startsWith("K07:"))NexusK07Transfer.resolve(c,namespace,sha)
                else NexusKnowledgeFiles.resolve(c,namespace,sha)
            require(key(row)==role&&row.getString("sha256")==sha&&NexusVisualKnowledge.accepts(row,profile)){
                "The pinned Knowledge is unavailable or incompatible with this producer"
            }
            row
        }.toList()
    }

    /** Reopen exact native rules, rather than copying the unsigned history
     * projections into the evaluator or production request. Resolve also
     * checks embedded model payload, revision, namespace and manifest pins.
     * E08 permits several K01 roots; inspect their closures individually. */
    private fun open(c:Context,profile:String,pins:JSONObject,signal:CancellationSignal,
                     inspect:((JSONArray)->Unit)?=null):JSONObject{
        val selected=roots(c,profile,pins)
        if(selected.isEmpty())return JSONObject()
        val vector=p.copy(pins)
        val seen=mutableMapOf<String,String>()
        fun remember(role:String,sha:String){
            val prior=seen.put(role,sha)
            require(prior==null||prior==sha){"A dependency resolves to incompatible revisions"}
            if(!pins.has(role))vector.put("parent:$role",sha)
        }
        for(row in selected){
            signal.throwIfCanceled()
            remember(key(row),row.getString("sha256"))
            if(row.optBoolean("visual")){
                val closure=NexusVisualKnowledge.resolve(c,listOf(row),signal)
                for(i in 0 until closure.length()){
                    val rule=closure.getJSONObject(i)
                    remember(key(rule),rule.getString("sha256"))
                }
            }
        }
        // Also verify the actual consumer-specific projection: voice,
        // comparison/taxonomy, semantic memory, or the combined visual rules.
        val operators=NexusVisualKnowledge.production(c,profile,selected,signal)
        require(operators.length()>0)
        inspect?.invoke(operators)
        return vector
    }

    /** Direct Voice owns its pronunciation and timing. A historical paired
     * edition still needs the exact separately acquired Writing checkpoint. */
    internal fun directVoice(profile:String,journal:JSONObject?):Boolean=profile=="E06"&&journal?.optBoolean("directVoiceOnly")==true&&
        !journal.has("resolverCheckpoint")
    internal fun directCreator(profile:String,journal:JSONObject?):Boolean=profile=="E09"&&journal?.optBoolean("directCreatorOnly")==true&&
        !journal.has("resolverCheckpoint")
    internal fun directRecognition(profile:String,journal:JSONObject?):Boolean=profile=="E08"&&journal?.optBoolean("directRecognitionOnly")==true&&
        !journal.has("resolverCheckpoint")
    internal fun directSpecialist(profile:String,journal:JSONObject?):Boolean=
        profile in setOf("E01","E02","E03","E04","E05")&&journal?.optBoolean("directProductionOnly")==true&&
            !journal.has("resolverCheckpoint")
    internal fun direct(profile:String,journal:JSONObject?)=directSpecialist(profile,journal)||
        directVoice(profile,journal)||directCreator(profile,journal)||directRecognition(profile,journal)
    private fun expected(c:Context,profile:String,owner:JSONObject,pins:JSONObject?,signal:CancellationSignal):JSONObject{
        val vector=if(pins==null)JSONObject() else open(c,profile,pins,signal)
        if(profile=="E07"){
            // This interpreter is part of Writing itself; the preserved
            // signed package hash, not an external dependency, pins it.
            vector.put("E07",owner.getString("sha256").also{require(p.sha.matches(it))})
        }else if(!direct(profile,store.learningEvidence(owner))){
            val checkpoint=store.learningEvidence(owner)?.optString("resolverCheckpoint").orEmpty()
            // Earlier image rows recorded only the signed resolver model
            // revision. It is an exact pin, not a license to use today's E07.
            val resolver=checkpoint.ifBlank{owner.optJSONObject("imageEvidence")?.optString("resolver").orEmpty()}
            require(p.sha.matches(resolver)){"No exact provenance for this edition’s embedded interpreter"}
            vector.put("E07",resolver)
        }
        return vector
    }

    /** Called with an authenticated native certificate and owner-signed
     * prospective workload. Reject both missing and extra dependencies. */
    fun requirePair(c:Context,profile:String,report:JSONObject,old:JSONObject,next:JSONObject,
                    verified:JSONObject,signal:CancellationSignal){
        val scope=verified.getJSONArray("scope")
        val spec=report.getJSONObject("frozenCases")
        val creator=profile=="E09"&&spec.has(NexusCreatorReview.FIELD)
        val role=if(creator)NexusCreatorReview.ROLE else operation(profile)
        require((0 until scope.length()).any{scope.getString(it)==role}){
            "A qualified specialist check cannot activate the complete production operation"
        }
        val selection=pair(spec)
        val left=expected(c,profile,old,selection?.getJSONObject("before"),signal)
        val right=expected(c,profile,next,selection?.getJSONObject("after"),signal)
        if(profile!="E07")require(left.has("E07")==right.has("E07")){"Direct and interpreted editions require separate like-for-like evaluation."}
        if(creator){
            require(selection==null)
            val controls=NexusCreatorReview.control(c,spec,signal)
            NexusCreatorReview.pins(left,controls);NexusCreatorReview.pins(right,controls)
        }
        // The original E07 external contract bound the self-contained
        // resolver through the producer pins only. Admit that exact layout
        // only for unchanged roots, never an asymmetric or changed pair.
        if(profile=="E07"&&selection?.optString("schema")!=CHANGED&&
            !verified.getJSONObject("dependenciesBefore").has("E07")&&
            !verified.getJSONObject("dependenciesAfter").has("E07")){
            left.remove("E07");right.remove("E07")
        }
        matched(profile,selection,left,right)
        NexusProductionMatrix.requirePair(verified,role,!p.same(left,right))
        for((side,actual) in listOf("Before" to left,"After" to right)){
            require(p.same(actual,verified.getJSONObject("dependencies$side"))){
                "Qualification does not bind the exact embedded interpreter and approved Knowledge closure"
            }
        }
    }

    /** The development suite can exercise the actual production request for
     * raster, geometry, animation and audio. The E07/E08 probes are isolated
     * tasks, not document/identification production or joint qualification. */
    fun development(c:Context,profile:String,spec:JSONObject,side:String):List<JSONObject>{
        require(side=="before"||side=="after")
        val selection=pair(spec)?:return emptyList()
        if(profile=="E07"||profile=="E08"||profile=="E09")return emptyList()
        require(profile in setOf("E01","E02","E03","E04","E05","E06"))
        return roots(c,profile,selection.getJSONObject(side))
    }

    /** Resolve immutable operator bodies on both sides. A saved projection
     * alone is never permission to compare a changed dependency. */
    fun experiment(c:Context,pin:NexusPrivateReviewSource.Binding,base:NexusPrivateReviewSource.Binding,
                   signal:CancellationSignal):JSONObject{
        val profile=pin.profile
        require(changesAllowed(profile)&&base.profile==profile&&pin.namespace==base.namespace)
        val visual=profile in setOf("E01","E02")
        val spec=checkNotNull(if(visual)store.imageReview(c,profile)else store.probeReview(c,profile)){"Freeze the production workload before learning"}
        val candidate=store.evidence(c,pin)
        require(spec.optBoolean("automatic")&&spec.getString("baseline")==base.sha&&
            NexusControllerRefresh.comparison(candidate.getJSONObject(if(visual)"imageEvidence" else "journal"))==p.digest(spec)){
            "This trial does not have a matching prospective production workload"
        }
        val selection=pair(spec)
        val actual=store.productionKnowledge(c,base)?:JSONObject()
        require(p.same(actual,selection?.getJSONObject("before")?:JSONObject())){
            "The previous arm must use the exact operational Knowledge selection"
        }
        val controls=if(profile=="E09")NexusCreatorReview.control(c,spec,signal)else null
        fun arm(owner:JSONObject,side:String):JSONObject{
            val pins=selection?.getJSONObject(side)
            val vector=expected(c,profile,owner,pins,signal)
            if(controls!=null)NexusCreatorReview.pins(vector,controls)
            val picked=if(profile=="E07"||profile=="E08")roots(c,profile,pins?:JSONObject())else development(c,profile,spec,side)
            val rules=NexusVisualKnowledge.production(c,profile,picked,signal)
            return JSONObject().put("dependencies",vector).put("operators",rules).apply{
                if(profile=="E08")put("comparisonEvidence",NexusVisualKnowledge.comparisonEvidence(c,picked,signal))
            }
        }
        val old=arm(store.evidence(c,base),"before")
        val next=arm(candidate,"after")
        if(profile=="E08"){
            NexusIdentificationReview.requirePair(old.getJSONArray("operators"),next.getJSONArray("operators"))
            if(next.getJSONArray("operators").length()==0){
                require(selection==null&&NexusIdentificationReview.spatialArm(old)&&NexusIdentificationReview.spatialArm(next)){
                    "Only two roster-free editions can be compared on spatial evidence alone."
                }
            }
        }
        val before=old.getJSONObject("dependencies")
        val after=next.getJSONObject("dependencies")
        if(profile!="E07")require(before.has("E07")==after.has("E07")){"Direct and interpreted editions require separate like-for-like evaluation."}
        matched(profile,selection,before,after)
        if(p.same(before,after))require(p.same(old,next)){"Same pins produced different Knowledge operators"}
        return JSONObject().put("baseline",old).put("candidate",next).put("suite",p.digest(spec))
            .apply{
                if(controls!=null)put("composition",controls)
                if(profile=="E07"&&candidate.getJSONObject("journal").has(NexusWriterControllerRefresh.FIELD)){
                    val prior=checkNotNull(store.learningEvidence(store.evidence(c,base)))
                    require(NexusWriterControllerRefresh.matches(candidate.getJSONObject("journal"),base.sha,base.revision,prior,spec)&&
                        NexusWriterControllerRefresh.controller(c,pin,signal)==NexusWriterControllerRefresh.CONTROLLER&&
                        NexusWriterControllerRefresh.sameExternal(before,after,base.sha,pin.sha))
                    put("writerControllerPolicy",NexusWriterControllerRefresh.POLICY)
                }else if(profile=="E07"&&NexusWriterControllerRefresh.previouslyReviewed(c,base)){
                    // Keep the previously qualified actual semantic
                    // document operation in later ordinary learning.
                    put("writerControllerPolicy",NexusWriterControllerRefresh.PRESERVE_POLICY)
                }
            }
    }

    fun proposals(c:Context,profile:String):List<JSONObject>{
        val available=NexusKnowledgeFiles.history(c).filter{NexusVisualKnowledge.accepts(it,profile)}
        if(profile!="E08")return available
        return available+NexusK07Transfer.catalogs(c).map{it.put("selected",true)}
    }

    /** Save only an editable draft. Existing suite freeze, candidate
     * comparison digest and selection signature cover the actual approval. */
    fun propose(c:Context,profile:String,old:JSONObject,before:JSONObject,after:JSONObject,signal:CancellationSignal):JSONObject{
        val draft=p.copy(old)
        val flexible=changesAllowed(profile)
        if(flexible){
            val current=checkNotNull(store.current(c,profile,signal)).binding
            require(current.sha==old.getString("baseline")&&p.same(before,store.productionKnowledge(c,current)?:JSONObject())){
                "The production selection changed. Reopen this comparison."
            }
        }
        if(before.length()==0&&after.length()==0)draft.remove(FIELD)
        else{
            draft.put(FIELD,JSONObject().put("schema",if(flexible)CHANGED else SCHEMA).put("before",before).put("after",after))
            pair(draft)
            var priorRoster:JSONArray?=null
            var proposedRoster:JSONArray?=null
            val previous=open(c,profile,before,signal){if(profile=="E08")priorRoster=it}
            val proposed=open(c,profile,after,signal){if(profile=="E08")proposedRoster=it}
            if(profile=="E08")NexusIdentificationReview.requirePair(priorRoster?:JSONArray(),proposedRoster?:JSONArray())
            require(flexible||previous.keys().asSequence().toSet()==proposed.keys().asSequence().toSet()){
                "Use the same dependency identities on both sides of the comparison"
            }
        }
        val baseline=old.getString("baseline")
        fun change(spec:JSONObject){
            require(!spec.optBoolean("automatic")&&p.same(spec,old)){"The prospective comparison changed"}
            signal.throwIfCanceled()
            spec.put(FIELD,draft.optJSONObject(FIELD))
        }
        return if(profile in setOf("E01","E02"))store.updateImageReview(c,profile,baseline,::change)
            else store.updateProbeReview(c,profile,baseline,::change)
    }

    /** A later restoration reuses the already signed report. Authority
     * revocation is checked at run time, not just at initial promotion. */
    fun active(report:JSONObject,authorities:JSONObject?):JSONObject?{
        val frozen=report.optJSONObject("frozenCases")?:return null
        val approved=pair(frozen)
        if(approved==null&&!report.has("qualification"))return null // older owner-only evidence
        val proof=report.getJSONObject("qualification").getJSONObject("certificate")
        requireAuthority(proof,authorities)
        val pins=approved?.getJSONObject("after")?:return null
        val dependencies=proof.getJSONObject("body").getJSONObject("contract").getJSONObject("dependenciesAfter")
        require(pins.keys().asSequence().all{dependencies.getString(it)==pins.getString(it)})
        return if(pins.length()==0)null else p.copy(pins)
    }
    /** Signature keys are rechecked against the current enrollment,
     * including revocations, for both measured and isolated routes. */
    internal fun requireAuthority(proof:JSONObject,authorities:JSONObject?){
        val trust=checkNotNull(authorities){"The independent evaluator is not enrolled"}
        for(statement in listOf(proof,proof.getJSONObject("body").getJSONObject("review"))){
            val key=statement.getJSONObject("proof").getString("publicKey")
            val accepted=trust.getJSONObject("trustedKeys").getJSONArray(statement.getString("issuer"))
            val revoked=trust.getJSONArray("revokedKeys")
            require((0 until accepted.length()).any{accepted.getString(it).equals(key,true)}&&
                (0 until revoked.length()).none{revoked.getString(it).equals(key,true)}){
                "The joint evaluator is no longer authorized"
            }
        }
    }
    fun preserveForNext(spec:JSONObject,pins:JSONObject?){
        if(pins==null)spec.remove(FIELD)
        else spec.put(FIELD,JSONObject().put("schema",SCHEMA).put("before",p.copy(pins)).put("after",p.copy(pins)))
    }
    fun validate(c:Context,profile:String,pins:JSONObject,signal:CancellationSignal){
        open(c,profile,pins,signal)
    }
    fun production(c:Context,pin:NexusPrivateReviewSource.Binding,approved:JSONObject,signal:CancellationSignal):JSONArray{
        fun current(){
            require(p.same(approved,checkNotNull(store.productionKnowledge(c,pin)))){
                "The approved combination changed. Reopen this workspace."
            }
        }
        current()
        val operators=NexusVisualKnowledge.production(c,pin.profile,roots(c,pin.profile,approved),signal)
        signal.throwIfCanceled()
        require(operators.length()>0)
        current()
        return operators
    }
}
