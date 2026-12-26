package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Full-frame preservation exercise, not a heldout artistic truth label.
 * Both outputs are genuinely rendered. The prior output is never a teacher. */
internal object NexusArtworkMatchedComposition {
    const val SCHEMA="nexus.artwork-matched-full-composition/1"
    private val p=NexusCorpusProtocol
    fun exact(before:JSONObject,after:JSONObject):Boolean{
        for(k in listOf("width","height","seed","brief","artworkHead","artworkPlan","artworkConstruction","artworkKnowledgeEvidence","rules","scene")){
            val a=before.opt(k);val z=after.opt(k)
            if(a==null||z==null||p.canonical(a)!=p.canonical(z))return false
        }
        val a=before.optJSONArray("artworkPhases")?:return false;val z=after.optJSONArray("artworkPhases")?:return false
        if(a.length()!=5||z.length()!=5)return false
        return NexusArtworkPlan.Phase.entries.all{phase->
            val i=phase.ordinal;a.getJSONObject(i).getString("phase")==phase.wire&&z.getJSONObject(i).getString("phase")==phase.wire
        }
    }
    fun assess(before:JSONObject,after:JSONObject,own:NexusArtworkPlan,identity:Int?,physical:Int?,identityExpected:Boolean,physicalExpected:Boolean):JSONObject{
        require(exact(before,after)){"Artwork comparison differs in actual authored conditions"}
        val a=before.getJSONObject("review");val z=after.getJSONObject("review")
        require(p.same(own.wire(),before.getJSONObject("artworkPlan")))
        val changes=NexusSceneGoals.changes(a,z);val losses=changes.getJSONArray("losses")
        val ae=a.getJSONObject("errors");val ze=z.getJSONObject("errors")
        val comparable=ae.keys().asSequence().toSet()==ze.keys().asSequence().toSet()&&a.optJSONArray("observedResolution")?.toString()==z.optJSONArray("observedResolution")?.toString()
        val aRaw=before.getJSONObject("artworkRawWinner").getString("rasterSha256")
        val zRaw=after.getJSONObject("artworkRawWinner").getString("rasterSha256")
        val phaseA=before.getJSONArray("artworkPhases");val phaseZ=after.getJSONArray("artworkPhases")
        val phasePreserved=(0 until 5).all{phaseA.getJSONObject(it).getString("winnerRasterSha256")==phaseZ.getJSONObject(it).getString("winnerRasterSha256")}
        val rawSame=aRaw==zRaw&&phasePreserved
        val auditA=before.getJSONObject("artworkFullRaster");val auditZ=after.getJSONObject("artworkFullRaster")
        val technical=NexusArtworkAudit.textureNonRegression(auditA,auditZ)
        val technicalGain=NexusArtworkAudit.preferableTexture(auditA,auditZ)
        val semanticLoss=own.defects(z).isNotEmpty()||losses.length()>0||own.compare(NexusArtworkPlan.Phase.FINAL_COHERENCE,z,a)
        val referencesComparable=(!identityExpected||identity!=null)&&(!physicalExpected||physical!=null)
        val gain=technicalGain||identity==-1||physical==-1||changes.getJSONArray("gains").length()>0
        // A changed global base is not silently attributed to local texture
        // correction. A new full creative candidate can be reviewed, but not
        // declared a preserved composition merely because its errors improved.
        val clearer=rawSame&&comparable&&technical&&!semanticLoss&&referencesComparable&&identity!=1&&physical!=1&&gain
        return JSONObject().put("schema",SCHEMA).put("sameAuthoredConditions",true).put("allFiveRawPhasesIdentical",phasePreserved)
            .put("sameRawComposition",rawSame).put("sceneMeasurementsComparable",comparable).put("sceneChanges",changes)
            .put("globalTechnicalNonRegression",technical).put("globalTechnicalGain",technicalGain).put("sceneNonRegression",!semanticLoss)
            .put("fixedEvaluatorIdentityComparison",identity?:JSONObject.NULL).put("fixedEvaluatorPhysicalComparison",physical?:JSONObject.NULL)
            .put("referenceObservationsComparable",referencesComparable).put("clearMeasuredPreservationGain",clearer)
            .put("semanticIdentityEstablished",false).put("artisticAcceptance",false).put("activationAuthorized",false)
    }
}
