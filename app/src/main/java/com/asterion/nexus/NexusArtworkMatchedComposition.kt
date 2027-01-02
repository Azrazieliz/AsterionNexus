package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Full-frame preservation exercise, not a heldout artistic truth label.
 * Both outputs are genuinely rendered. The prior output is never a teacher. */
internal object NexusArtworkMatchedComposition {
    const val SCHEMA="nexus.artwork-matched-full-composition/1"
    private val p=NexusCorpusProtocol
    private const val CONTINUOUS="continuous/1"
    fun coherence(record:JSONObject)=record.optString(NexusArtworkCoherence.FIELD,NexusArtworkCoherence.LEGACY)
    private fun creation(record:JSONObject)=record.optString("artworkCreationProtocol","legacy/1")
    private fun digest(row:JSONObject?,key:String)=row?.optString(key)?.takeIf{p.sha.matches(it)}
    private fun phase(row:JSONObject,i:Int)=row.optJSONArray("artworkPhases")?.optJSONObject(i)
    /** A historical replay keeps its original witness; a continuous replay
     * has no raw winner. Only an observed unchanged prefix and exact native
     * pre-texture raster can establish a texture-local comparison. */
    private fun continuousChain(record:JSONObject):Boolean{
        val rows=(0 until 5).map{phase(record,it)?:return false}
        if(rows.any{digest(it,"rasterSha256")==null})return false
        if((1 until 5).any{digest(rows[it],"parentRasterSha256")==null})return false
        // Foundation may be at an earlier resolution before Identity.
        if((2 until 5).any{digest(rows[it],"parentRasterSha256")!=digest(rows[it-1],"rasterSha256")})return false
        return digest(rows[4],"rasterSha256")==digest(record.optJSONObject("artworkFullRaster"),"rgbaSha256")
    }
    private fun preTexture(record:JSONObject):String?{
        val fine=phase(record,3)?:return null
        if(fine.optString("state")!="constructed")return null
        val construction=fine.optJSONObject("construction")?:return null
        val proof=construction.optJSONObject("integratedTexture")?:return null
        val audit=construction.optJSONObject("fullRaster")?:return null
        val input=digest(proof,"parentRasterSha256")?:return null
        val output=digest(proof,"resultRasterSha256")?:return null
        if(!proof.optBoolean("continuousFineConstruction")||input!=digest(audit,"nativePreTextureRasterSha256")||
            output!=digest(audit,"rgbaSha256")||output!=digest(construction,"rasterSha256")||output!=digest(fine,"rasterSha256"))return null
        return input
    }
    fun physicalParent(record:JSONObject):String?=when(creation(record)){
        CONTINUOUS->if(continuousChain(record))digest(phase(record,2),"parentRasterSha256") else null
        "legacy/1"->digest(record.optJSONObject("artworkRawWinner"),"rasterSha256")
        else->null
    }
    fun exact(before:JSONObject,after:JSONObject):Boolean{
        val transfer=NexusCanvasProjection.transfer(before)
        if(transfer !in setOf("encoded/1",NexusCanvasProjection.LINEAR)||transfer!=NexusCanvasProjection.transfer(after)||
            before.optString(NexusCanvasProjection.FIELD)!=after.optString(NexusCanvasProjection.FIELD))return false
        if(creation(before)!=creation(after)||creation(before) !in setOf(CONTINUOUS,"legacy/1")||
            coherence(before)!=coherence(after)||coherence(before) !in setOf(NexusArtworkCoherence.LEGACY,NexusArtworkCoherence.SCHEMA))return false
        if(creation(before)==CONTINUOUS&&(!continuousChain(before)||!continuousChain(after)))return false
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
        val changes=NexusSceneGoals.changes(a,z,coherence(before)==NexusArtworkCoherence.SCHEMA);val losses=changes.getJSONArray("losses")
        val ae=a.getJSONObject("errors");val ze=z.getJSONObject("errors")
        val comparable=ae.keys().asSequence().toSet()==ze.keys().asSequence().toSet()&&a.optJSONArray("observedResolution")?.toString()==z.optJSONArray("observedResolution")?.toString()
        val continuous=creation(before)==CONTINUOUS
        val phaseKey=if(continuous)"rasterSha256" else "winnerRasterSha256"
        fun equalPhase(i:Int):Boolean{val x=digest(phase(before,i),phaseKey);return x!=null&&x==digest(phase(after,i),phaseKey)}
        val phasePreserved=(0 until 5).all(::equalPhase)
        val rawSame=if(continuous){
            val aPre=preTexture(before);val zPre=preTexture(after)
            val finalUnchangedOrRetained=equalPhase(4)||listOf(before,after).all{
                phase(it,4)?.optString("state")=="retained-preceding-state"&&digest(phase(it,4),"rasterSha256")==digest(phase(it,3),"rasterSha256")
            }
            (0 until 3).all(::equalPhase)&&digest(phase(before,1),"parentRasterSha256")==digest(phase(after,1),"parentRasterSha256")&&aPre!=null&&aPre==zPre&&finalUnchangedOrRetained
        }else{
            val aRaw=digest(before.optJSONObject("artworkRawWinner"),"rasterSha256")
            aRaw!=null&&aRaw==digest(after.optJSONObject("artworkRawWinner"),"rasterSha256")&&phasePreserved
        }
        val auditA=before.getJSONObject("artworkFullRaster");val auditZ=after.getJSONObject("artworkFullRaster")
        val technical=NexusArtworkAudit.textureNonRegression(auditA,auditZ)
        val technicalGain=NexusArtworkAudit.preferableTexture(auditA,auditZ)
        val observedCoherence=coherence(before)==NexusArtworkCoherence.SCHEMA
        val semanticLoss=own.defects(z).isNotEmpty()||losses.length()>0||own.compare(NexusArtworkPlan.Phase.FINAL_COHERENCE,z,a,observedCoherence)
        val referencesComparable=(!identityExpected||identity!=null)&&(!physicalExpected||physical!=null)
        val gain=technicalGain||identity==-1||physical==-1||changes.getJSONArray("gains").length()>0
        // A changed global base is not silently attributed to local texture
        // correction. A new full creative candidate can be reviewed, but not
        // declared a preserved composition merely because its errors improved.
        val clearer=rawSame&&comparable&&technical&&!semanticLoss&&referencesComparable&&identity!=1&&physical!=1&&gain
        return JSONObject().put("schema",SCHEMA).put("sameAuthoredConditions",true).put("allFiveRawPhasesIdentical",!continuous&&phasePreserved)
            .put("allFiveContinuousPhasesIdentical",continuous&&phasePreserved)
            .put("compositionWitness",if(continuous)"continuous-prefix-and-native-pre-texture" else "historical-raw-phases")
            .put("sameRawComposition",rawSame).put("sceneMeasurementsComparable",comparable).put("sceneChanges",changes)
            .put("globalTechnicalNonRegression",technical).put("globalTechnicalGain",technicalGain).put("sceneNonRegression",!semanticLoss)
            .put("fixedEvaluatorIdentityComparison",identity?:JSONObject.NULL).put("fixedEvaluatorPhysicalComparison",physical?:JSONObject.NULL)
            .put("referenceObservationsComparable",referencesComparable).put("clearMeasuredPreservationGain",clearer)
            .put("semanticIdentityEstablished",false).put("artisticAcceptance",false).put("activationAuthorized",false)
    }
}
