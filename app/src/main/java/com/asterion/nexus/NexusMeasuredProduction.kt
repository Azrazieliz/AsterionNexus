package com.asterion.nexus

import android.content.Context
import android.os.CancellationSignal
import org.json.JSONArray
import org.json.JSONObject

/**
 * A whole_revision review compares two intact executable files. It does
 * NOT imply that every consumer of the newer file was observed. The route
 * derives from the signed contract, not a UI flag, file date or profile.
 * The default workspace stays on the last unrestricted producer.
 */
internal object NexusMeasuredProduction {
    const val EXTRA="nexus.measuredProduction"
    data class Domain(val title:String,val metric:String,val check:String,val conditions:Set<String>)
    fun domain(profile:String):Domain?=when(profile){
        "E01"->Domain("Illustration · large canvas or protected rectangle","illustration-grid-and-frame",
            "protect-contours-and-unchanged-regions",NexusVisualReview.conditions)
        "E02"->Domain("Rendering · large canvas or protected rectangle","render-grid-and-frame",
            "protect-light-and-unchanged-regions",NexusVisualReview.conditions)
        "E03"->Domain("Geometry · direct rigged GLB","exported-shape-loss",
            "preserve-reopened-surface-and-rig",setOf("independent-family"))
        "E04"->Domain("Animation · silent camera and cuts","displayed-motion-and-continuity",
            "protect-timing-camera-coverage-and-regional-paths",NexusAnimationReview.conditions)
        // Preserve the historical check name: old contracts are narrow
        // too, but do not claim independent word discrimination.
        "E06"->Domain("Voice · a single stereo phrase","delivered-vocal-path",
            "aligned-phones-pitch-and-export",NexusVoiceReview.conditions)
        "E05"->Domain("Sound · priority development and reprise","delivered-arrangement-path",
            "protect-stereo-window-continuation-and-return",NexusSoundReview.conditions)
        "E09"->Domain("File Creator · new Illustration composition","issued-composition-usefulness",
            "protect-consumer-and-beat-absence-and-competing-composition",NexusCreatorReview.conditions)
        "E08"->Domain("Identification · visible instances and Character appearances","visible-support-and-roster",
            "protect-instance-geometry-and-appearance-abstention",NexusIdentificationReview.conditions)
        "E07"->Domain("Writing · chronological report and revision","controlled-report-order-and-revision",
            "protect-chronology-conclusion-correction-and-relation",setOf(NexusWritingReview.report,NexusWritingReview.revision))
        else->null
    }
    private fun values(a:JSONArray)=List(a.length()){a.getString(it)}.toSet().also{require(it.size==a.length())}

    // Only a broader, independently signed inventory may replace additional
    // routes. A missing role, incomplete inventory or a known metric with the
    // wrong control never falls through as broad acceptance.
    fun restricted(profile:String,contract:JSONObject):Boolean {
        val expected=domain(profile)?:return false
        val composition=profile=="E09"&&contract.getJSONObject("capabilities").has(NexusCreatorReview.ROLE)
        val role=if(composition)NexusCreatorReview.ROLE else NexusJointActivation.operation(profile)
        require(contract.getString("profile")==profile&&contract.getString("activation")=="whole_revision")
        val cap=contract.getJSONObject("capabilities").getJSONObject(role)
        val checks=values(cap.getJSONArray("exactChecks"))-NexusProductionMatrix.CHECK-(if(profile=="E07")setOf(NexusWriterControllerRefresh.CHECK)else emptySet())
        val metrics=values(cap.getJSONArray("metrics"))
        val conditions=values(cap.getJSONArray("conditions"))
        if(NexusCreatorReview.PROPOSALS in checks){
            require(composition&&NexusCreatorReview.complete(contract)){
                "Creator proposal and composition output each need their complete independent evidence."
            }
            return true
        }
        if(NexusCreatorReview.STRUCTURE in checks){
            require(composition&&checks==setOf(expected.check,NexusCreatorReview.STRUCTURE)&&
                metrics==setOf(expected.metric)&&conditions==expected.conditions){
                "The structural comparison covers only the exact Illustration consumer and competing composition."
            }
            return true
        }
        if(NexusVisualReview.CHECK in checks){
            require(profile in setOf("E01","E02")&&checks==setOf(expected.check,NexusVisualReview.CHECK)&&
                metrics==setOf(expected.metric)&&conditions==expected.conditions){
                "The progressive PNG check needs both plain creation and protected editing in the same technical contract."
            }
            return true
        }
        if(profile=="E03"&&NexusGeometryReview.MATERIAL_CHECK in checks){
            require(geometryMaterialViews(contract)){
                "Geometry material views need the independently reopened rig and matched controls."
            }
            return true
        }
        if(profile=="E04"&&(NexusAnimationReview.BRACKET in conditions||NexusAnimationReview.CHECK in checks||
                NexusAnimationReview.EXPORT in checks)){
            require(drawnInterval(contract)||directedAnimationExport(contract)){
                "Animation production needs the complete independent drawing or emitted-animation contract."
            }
            return true
        }
        if(profile=="E07"&&(NexusWritingContinuity.CONDITION in conditions||NexusWritingContinuity.CHECK in checks)){
            require(approvedEarlierWriting(contract)){"Earlier recall needs the complete independent excerpt contract."}
            return true
        }
        if(profile=="E07"&&(NexusWritingConsequences.CONDITION in conditions||NexusWritingConsequences.CHECK in checks)){
            require(carriedWriting(contract)){"A carried revision needs the complete independent consequence contract."}
            return true
        }
        if(profile=="E05"&&(NexusSoundReview.CHECK in checks||conditions.any{it in NexusSoundReview.additional})){
            require(NexusSoundReview.fullArrangement(contract)){
                "Search and bar memory need the complete independent Sound arrangement contract."
            }
            return true
        }
        if(profile=="E06"&&(NexusVoiceReview.CHECK in checks||conditions.any{it in NexusVoiceReview.additional})){
            require(NexusVoiceReview.phraseSequence(contract)){
                "Multiple phrases need the complete independent Voice sequence contract."
            }
            return true
        }
        if(profile=="E08"&&(NexusIdentificationReview.SPATIAL_CHECK in checks||
                conditions.any{it in NexusIdentificationReview.spatial})){
            require(spatialIdentification(contract)){
                "Roster-free Identification needs the complete exact spatial contract."
            }
            return true
        }
        if(profile=="E08"&&(NexusIdentificationReview.mixed in conditions||NexusIdentificationReview.empty in conditions||
                NexusIdentificationReview.CHECK in checks)){
            require(openSetRoster(contract)){"Background and mixed groups need the complete matched Identification contract."}
            return true
        }
        if(!composition&&expected.metric !in metrics&&expected.check !in checks&&conditions!=expected.conditions)return false
        require(expected.metric in metrics&&expected.check in checks&&conditions.containsAll(expected.conditions)){
            "A partial production contract cannot broaden or substitute a measured operation"
        }
        return composition||conditions==expected.conditions||metrics.size==1||checks.size==1
    }

    /** Ordered-report certificates from before controlled propagation
     * continue to authorize exactly their previous two operations. */
    fun carriedWriting(contract:JSONObject):Boolean{
        if(contract.optString("profile")!="E07"||contract.optString("activation")!="whole_revision")return false
        val cap=contract.optJSONObject("capabilities")?.optJSONObject(NexusJointActivation.operation("E07"))?:return false
        val expected=checkNotNull(domain("E07"))
        val conditions=values(cap.getJSONArray("conditions"))
        val checks=values(cap.getJSONArray("exactChecks"))-NexusProductionMatrix.CHECK-NexusWriterControllerRefresh.CHECK
        return approvedEarlierWriting(contract)||(
            conditions==expected.conditions+NexusWritingConsequences.CONDITION&&
                checks.containsAll(setOf(expected.check,NexusWritingConsequences.CHECK))&&
                NexusWritingContinuity.CHECK !in checks&&
                values(cap.getJSONArray("metrics"))==setOf(expected.metric))
    }

    /** Earlier excerpt use is not inferred from a carried-revision receipt. */
    fun approvedEarlierWriting(contract:JSONObject):Boolean{
        if(contract.optString("profile")!="E07"||contract.optString("activation")!="whole_revision")return false
        val cap=contract.optJSONObject("capabilities")?.optJSONObject(NexusJointActivation.operation("E07"))?:return false
        val expected=checkNotNull(domain("E07"))
        return values(cap.getJSONArray("conditions"))==expected.conditions+NexusWritingConsequences.CONDITION+
                NexusWritingContinuity.CONDITION&&
            (values(cap.getJSONArray("exactChecks"))-NexusWriterControllerRefresh.CHECK)==setOf(expected.check,NexusWritingConsequences.CHECK,
                NexusWritingContinuity.CHECK,NexusProductionMatrix.CHECK)&&
            values(cap.getJSONArray("metrics"))==setOf(expected.metric)
    }

    fun geometryMaterialViews(contract:JSONObject):Boolean{
        if(contract.optString("profile")!="E03"||contract.optString("activation")!="whole_revision")return false
        val cap=contract.optJSONObject("capabilities")?.optJSONObject(NexusJointActivation.operation("E03"))?:return false
        val expected=checkNotNull(domain("E03"))
        return values(cap.getJSONArray("conditions"))==expected.conditions&&
            values(cap.getJSONArray("exactChecks"))==setOf(expected.check,"independent-multiview-and-articulation",
                NexusGeometryReview.MATERIAL_CHECK,NexusProductionMatrix.CHECK)&&
            values(cap.getJSONArray("metrics"))==setOf(expected.metric)
    }

    /** Only the existing silent directed shots; post-encoding coverage adds
     * assurance about the actual file, not authority to generate other cuts. */
    fun directedAnimationExport(contract:JSONObject):Boolean{
        if(contract.optString("profile")!="E04"||contract.optString("activation")!="whole_revision")return false
        val cap=contract.optJSONObject("capabilities")?.optJSONObject(NexusJointActivation.operation("E04"))?:return false
        val expected=checkNotNull(domain("E04"))
        return values(cap.getJSONArray("conditions"))==expected.conditions&&
            values(cap.getJSONArray("exactChecks"))==setOf(expected.check,NexusAnimationReview.EXPORT,NexusProductionMatrix.CHECK)&&
            values(cap.getJSONArray("metrics"))==setOf(expected.metric)
    }

    /** A camera certificate cannot be used with even a single drawing. */
    fun drawnInterval(contract:JSONObject):Boolean{
        if(contract.optString("profile")!="E04"||contract.optString("activation")!="whole_revision")return false
        val cap=contract.optJSONObject("capabilities")?.optJSONObject(NexusJointActivation.operation("E04"))?:return false
        val expected=checkNotNull(domain("E04"))
        val checks=values(cap.getJSONArray("exactChecks"))
        val historical=(checks-NexusProductionMatrix.CHECK)==setOf(expected.check,NexusAnimationReview.CHECK)
        val emitted=checks==setOf(expected.check,NexusAnimationReview.CHECK,NexusAnimationReview.EXPORT,
            NexusProductionMatrix.CHECK)
        return values(cap.getJSONArray("conditions"))==expected.conditions+NexusAnimationReview.BRACKET&&
            (historical||emitted)&&values(cap.getJSONArray("metrics"))==setOf(expected.metric)
    }

    /** Still a technical appearance comparison, never a named-identity
     * decision. Earlier three-condition scopes do not inherit this claim. */
    fun openSetRoster(contract:JSONObject):Boolean{
        if(contract.optString("profile")!="E08"||contract.optString("activation")!="whole_revision")return false
        val cap=contract.optJSONObject("capabilities")?.optJSONObject(NexusJointActivation.operation("E08"))?:return false
        val expected=checkNotNull(domain("E08"))
        return values(cap.getJSONArray("conditions"))==NexusIdentificationReview.extended&&
            values(cap.getJSONArray("exactChecks"))==setOf(expected.check,NexusIdentificationReview.CHECK,NexusProductionMatrix.CHECK)&&
            values(cap.getJSONArray("metrics"))==setOf(expected.metric)
    }

    /** A zero-roster qualification covers geometry and absence only. */
    fun spatialIdentification(contract:JSONObject):Boolean{
        if(contract.optString("profile")!="E08"||contract.optString("activation")!="whole_revision")return false
        val cap=contract.optJSONObject("capabilities")?.optJSONObject(NexusJointActivation.operation("E08"))?:return false
        val expected=checkNotNull(domain("E08"))
        val before=contract.optJSONObject("dependenciesBefore")?:return false
        val after=contract.optJSONObject("dependenciesAfter")?:return false
        return before.length()==1&&after.length()==1&&NexusCorpusProtocol.sha.matches(before.optString("E07"))&&
            NexusCorpusProtocol.sha.matches(after.optString("E07"))&&
            values(cap.getJSONArray("conditions"))==NexusIdentificationReview.spatial&&
            values(cap.getJSONArray("exactChecks"))==setOf(expected.check,NexusIdentificationReview.SPATIAL_CHECK,
                NexusProductionMatrix.CHECK)&&values(cap.getJSONArray("metrics"))==setOf(expected.metric)
    }

    data class Route(val pin:NexusPrivateReviewSource.Binding,val certificate:String,val general:String,val pins:JSONObject?,
                     val carriedWriting:Boolean=false,val drawnInterval:Boolean=false,val openSetRoster:Boolean=false,
                     val earlierWriting:Boolean=false,val fullArrangement:Boolean=false,val spatialOnly:Boolean=false,
                     val phraseSequence:Boolean=false,val coverage:JSONObject?=null,val comparedBaseline:String?=null){
        val title get()=when{
            fullArrangement->"Sound · priority, search and bar memory"
            phraseSequence->"Voice · linked speech and singing phrases"
            spatialOnly->"Identification · geometry and empty scenes without a Character roster"
            earlierWriting->checkNotNull(domain(pin.profile)).title+" with controlled consequences and earlier excerpts"
            else->checkNotNull(domain(pin.profile)).title+when{
            carriedWriting->" with controlled consequences"
            drawnInterval->" or a two-drawing interval"
            openSetRoster->" including mixed groups and empty scenes"
            else->""
            }
        }
        fun check(c:Context){
            val actual=checkNotNull(current(c,pin,certificate))
            require(actual.general==general&&actual.carriedWriting==carriedWriting&&actual.openSetRoster==openSetRoster&&
                actual.drawnInterval==drawnInterval&&actual.earlierWriting==earlierWriting&&
                actual.fullArrangement==fullArrangement&&actual.spatialOnly==spatialOnly&&
                actual.phraseSequence==phraseSequence&&NexusCorpusProtocol.same(pins?:JSONObject(),actual.pins?:JSONObject())){
                "The reviewed combination changed. Reopen this workspace."
            }
        }
        fun operators(c:Context,signal:CancellationSignal):JSONArray{
            check(c)
            return pins?.let{NexusJointActivation.production(c,pin,it,signal)}?:JSONArray()
        }
        fun mark(record:JSONObject){
            record.put("measuredProduction",JSONObject().put("certificate",certificate)
                .put("general",general).put("scope",title).put("resultQualified",false))
        }
    }
    /** Exact signed contract coverage and dependencies, not model size or
     * recency. A newer limited route can replace an earlier route only if
     * it actually covers every earlier measured condition/check/metric with
     * the same effective dependencies. Distinct capabilities remain usable. */
    internal fun coverage(contract:JSONObject):JSONObject?{
        val before=contract.optJSONObject("dependenciesBefore")?:return null
        val after=contract.optJSONObject("dependenciesAfter")?:return null
        return JSONObject().put("capabilities",NexusCorpusProtocol.copy(contract.getJSONObject("capabilities")))
            .put("before",NexusCorpusProtocol.copy(before)).put("dependencies",NexusCorpusProtocol.copy(after))
    }
    internal fun covers(newer:Route,older:Route):Boolean{
        if(newer.pin.profile!=older.pin.profile||newer.comparedBaseline!=older.pin.sha||newer.spatialOnly!=older.spatialOnly||
            !NexusCorpusProtocol.same(newer.pins?:JSONObject(),older.pins?:JSONObject()))return false
        val a=newer.coverage?:return false;val z=older.coverage?:return false
        if(!NexusCorpusProtocol.same(a.getJSONObject("before"),z.getJSONObject("dependencies"))||
            !NexusCorpusProtocol.same(a.getJSONObject("dependencies"),z.getJSONObject("dependencies")))return false
        val offered=a.getJSONObject("capabilities");val prior=z.getJSONObject("capabilities")
        return prior.keys().asSequence().all{role->
            val next=offered.optJSONObject(role)?:return@all false
            val old=prior.getJSONObject(role)
            listOf("conditions","exactChecks","metrics").all{key->
                values(next.getJSONArray(key)).containsAll(values(old.getJSONArray(key)))}
        }
    }
    internal fun retainedCombination(newestFirst:List<Route>):List<Route>{
        val retained=mutableListOf<Route>();val proven=mutableListOf<Route>()
        for(candidate in newestFirst){
            // A direct verified superset already replaced by another direct
            // verified superset can carry that exact coverage transitively.
            if(proven.none{covers(it,candidate)})retained.add(candidate)
            proven.add(candidate)
        }
        return retained
    }
    fun current(c:Context,pin:NexusPrivateReviewSource.Binding,permit:String?):Route?{
        val active=NexusIntegratedExecutables.measuredRoutes(c,pin.profile,includeSuperseded=permit==null)
        if(permit==null){
            require(active.none{it.pin==pin}){"Use this edition only through its reviewed production conditions."}
            return null
        }
        return checkNotNull(active.singleOrNull{it.certificate==permit&&it.pin==pin}){
            "This reviewed route is no longer active. Reopen the workspace."
        }
    }
}
