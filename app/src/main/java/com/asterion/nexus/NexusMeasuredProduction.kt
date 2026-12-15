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
        val checks=values(cap.getJSONArray("exactChecks"))-NexusProductionMatrix.CHECK
        val metrics=values(cap.getJSONArray("metrics"))
        val conditions=values(cap.getJSONArray("conditions"))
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
        if(profile=="E04"&&(NexusAnimationReview.BRACKET in conditions||NexusAnimationReview.CHECK in checks)){
            require(drawnInterval(contract)){"Drawing production needs the complete independent inbetween contract."}
            return true
        }
        if(profile=="E07"&&(NexusWritingConsequences.CONDITION in conditions||NexusWritingConsequences.CHECK in checks)){
            require(carriedWriting(contract)){"A carried revision needs the complete independent consequence contract."}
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
        val checks=values(cap.getJSONArray("exactChecks"))-NexusProductionMatrix.CHECK
        return conditions==expected.conditions+NexusWritingConsequences.CONDITION&&
            checks.containsAll(setOf(expected.check,NexusWritingConsequences.CHECK))&&
            values(cap.getJSONArray("metrics"))==setOf(expected.metric)
    }

    /** A camera certificate cannot be used with even a single drawing. */
    fun drawnInterval(contract:JSONObject):Boolean{
        if(contract.optString("profile")!="E04"||contract.optString("activation")!="whole_revision")return false
        val cap=contract.optJSONObject("capabilities")?.optJSONObject(NexusJointActivation.operation("E04"))?:return false
        val expected=checkNotNull(domain("E04"))
        return values(cap.getJSONArray("conditions"))==expected.conditions+NexusAnimationReview.BRACKET&&
            (values(cap.getJSONArray("exactChecks"))-NexusProductionMatrix.CHECK)==setOf(expected.check,NexusAnimationReview.CHECK)&&
            values(cap.getJSONArray("metrics"))==setOf(expected.metric)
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

    data class Route(val pin:NexusPrivateReviewSource.Binding,val certificate:String,val general:String,val pins:JSONObject?,
                     val carriedWriting:Boolean=false,val drawnInterval:Boolean=false,val openSetRoster:Boolean=false){
        val title get()=checkNotNull(domain(pin.profile)).title+when{
            carriedWriting->" with controlled consequences"
            drawnInterval->" or a two-drawing interval"
            openSetRoster->" including mixed groups and empty scenes"
            else->""
        }
        fun check(c:Context){
            val actual=checkNotNull(current(c,pin,certificate))
            require(actual.general==general&&actual.carriedWriting==carriedWriting&&actual.openSetRoster==openSetRoster&&
                actual.drawnInterval==drawnInterval&&NexusCorpusProtocol.same(pins?:JSONObject(),actual.pins?:JSONObject())){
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
    fun current(c:Context,pin:NexusPrivateReviewSource.Binding,permit:String?):Route?{
        val active=NexusIntegratedExecutables.measuredRoute(c,pin.profile)
        if(permit==null){
            require(active?.pin!=pin){"Use this edition only through its reviewed production conditions."}
            return null
        }
        return checkNotNull(active?.takeIf{it.certificate==permit&&it.pin==pin}){
            "This reviewed route is no longer active. Reopen the workspace."
        }
    }
}
