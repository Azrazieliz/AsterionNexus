package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Not another activation pointer. This is the narrow intersection of two
 * existing permissions: a self-contained fixed-input operation and a
 * separately measured Studio workspace which did not move general use.
 * Evaluate it over EACH accepted predecessor link, not merely the tip. */
internal object NexusScopedCoexistence {
    private val p=NexusCorpusProtocol
    private fun set(a:JSONArray)=List(a.length()){a.getString(it)}.toSet().also{require(it.size==a.length())}
    private fun one(contract:JSONObject,operation:String,scoped:Boolean):Boolean{
        val components=contract.getJSONObject("components")
        val capabilities=contract.getJSONObject("capabilities")
        if(components.length()!=1||capabilities.length()!=1||!capabilities.has(operation)||!components.has(operation))return false
        val component=components.getJSONObject(operation)
        val ability=capabilities.getJSONObject(operation)
        return component.getBoolean("independentlyRoutable")==scoped&&component.getJSONArray("uses").length()==0&&
            component.getString("before")==contract.getString("baseline")&&component.getString("after")==contract.getString("candidate")&&
            set(ability.getJSONArray("components"))==setOf(operation)&&ability.getString("requirement")=="improve"&&
            ability.getBoolean("critical")
    }

    /** Called only after actual authority, both signed closures, pair and
     * preservation checks. Never exempt a changed external interpreter or
     * Knowledge vector. E07's own signed file is its embedded interpreter;
     * the four measured arms must still cover the exact change of package. */
    fun measured(profile:String,contract:JSONObject):Boolean{
        val expected=NexusMeasuredProduction.domain(profile)?:return false
        if(contract.getString("profile")!=profile||contract.getString("activation")!="whole_revision")return false
        val role=if(profile=="E09")NexusCreatorReview.ROLE else NexusJointActivation.operation(profile)
        if(!one(contract,role,false)||!NexusMeasuredProduction.restricted(profile,contract))return false
        val cap=contract.getJSONObject("capabilities").getJSONObject(role)
        val checks=set(cap.getJSONArray("exactChecks"))-NexusProductionMatrix.CHECK
        val conditions=set(cap.getJSONArray("conditions"))
        if(set(cap.getJSONArray("metrics"))!=setOf(expected.metric))return false
        val extended:Set<String> = when(profile){
            "E01","E02"->setOf(NexusVisualReview.CHECK)
            "E09"->if(NexusCreatorReview.complete(contract))
                setOf(NexusCreatorReview.STRUCTURE,NexusCreatorReview.PROPOSALS) else setOf(NexusCreatorReview.STRUCTURE)
            "E03"->if(NexusMeasuredProduction.geometryMaterialViews(contract))
                setOf("independent-multiview-and-articulation",NexusGeometryReview.MATERIAL_CHECK)
                else setOf("independent-multiview-and-articulation")
            "E04"->when{
                NexusMeasuredProduction.drawnInterval(contract)->setOf(NexusAnimationReview.CHECK)+
                    (setOf(NexusAnimationReview.EXPORT) intersect checks)
                NexusMeasuredProduction.directedAnimationExport(contract)->setOf(NexusAnimationReview.EXPORT)
                else->emptySet()
            }
            "E05"->if(NexusSoundReview.fullArrangement(contract))setOf(NexusSoundReview.CHECK) else emptySet()
            "E06"->if(NexusVoiceReview.phraseSequence(contract))
                setOf("independent-minimal-pair-and-clock",NexusVoiceReview.CHECK)
                else setOf("independent-minimal-pair-and-clock")
            "E07"->when{
                NexusMeasuredProduction.approvedEarlierWriting(contract)->setOf(NexusWritingConsequences.CHECK,NexusWritingContinuity.CHECK)
                NexusMeasuredProduction.carriedWriting(contract)->setOf(NexusWritingConsequences.CHECK)
                else->emptySet()
            }
            "E08"->when{
                NexusMeasuredProduction.openSetRoster(contract)->setOf(NexusIdentificationReview.CHECK)
                NexusMeasuredProduction.spatialIdentification(contract)->setOf(NexusIdentificationReview.SPATIAL_CHECK)
                else->emptySet()
            }
            else->emptySet()
        }
        if(checks!=setOf(expected.check)&&checks!=setOf(expected.check)+extended)return false
        if(conditions!=expected.conditions&&!(profile=="E07"&&NexusMeasuredProduction.carriedWriting(contract))&&
            !(profile=="E08"&&(NexusMeasuredProduction.openSetRoster(contract)||
                NexusMeasuredProduction.spatialIdentification(contract)))&&
            !(profile=="E04"&&NexusMeasuredProduction.drawnInterval(contract))&&
            !(profile=="E05"&&NexusSoundReview.fullArrangement(contract))&&
            !(profile=="E06"&&NexusVoiceReview.phraseSequence(contract)))return false
        val before=p.copy(contract.getJSONObject("dependenciesBefore"))
        val after=p.copy(contract.getJSONObject("dependenciesAfter"))
        if(!before.has("E07")||!after.has("E07"))return false
        if(profile=="E07"){
            if(before.remove("E07")!=contract.getString("baselineSha256")||
                after.remove("E07")!=contract.getString("candidateSha256"))return false
        }
        return p.same(before,after)
    }

    fun fixed(profile:String,role:String,baseline:String,route:JSONObject,proof:JSONObject,verified:JSONObject):Boolean{
        val body=proof.getJSONObject("body")
        val contract=body.getJSONObject("contract")
        return route.getString("baseline")==baseline&&route.getString("candidate")!=baseline&&
            (if(profile=="E07")!route.has("capability") else route.getString("capability")==role)&&
            contract.getString("profile")==profile&&contract.getString("activation")=="scoped_components"&&
            one(contract,role,true)&&
            contract.getString("baselineSha256")==baseline&&contract.getString("candidateSha256")==route.getString("candidate")&&
            contract.getJSONObject("dependenciesBefore").length()==0&&contract.getJSONObject("dependenciesAfter").length()==0&&
            set(verified.getJSONArray("scope"))==setOf(role)&&verified.getString("activation")=="scoped_components"&&
            verified.getString("baselineSha256")==baseline&&verified.getString("candidateSha256")==route.getString("candidate")&&
            verified.getJSONObject("dependenciesBefore").length()==0&&verified.getJSONObject("dependenciesAfter").length()==0&&
            body.getString("allocation")==route.getString("allocation")&&
            verified.getString("reviewDigest")==route.getString("review")&&
            proof.getString("issuer")==verified.getString("issuer")&&body.getString("reviewDigest")==route.getString("review")&&
            verified.getString("profile")==profile&&verified.getString("baseline")==contract.getString("baseline")&&
            verified.getString("candidate")==contract.getString("candidate")&&
            // certificateDigest is the native evaluator-record digest of
            // the WHOLE verified envelope, not proof.digest of its body.

            verified.getString("certificateDigest")==route.getString("certificate")
    }
}
