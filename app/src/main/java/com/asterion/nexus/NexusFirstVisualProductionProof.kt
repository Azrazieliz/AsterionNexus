package com.asterion.nexus

import org.json.JSONObject

/** Evidence of one actual independently unconditioned native original. This
 * proves execution and retained pixels, not artistic merit or permission to
 * make a private acquired candidate the general producer. */
internal object NexusFirstVisualProductionProof {
    const val SCHEMA="nexus.first-private-visual-production/1"
    private val p=NexusCorpusProtocol
    /** The only completed courses eligible for the new independent trial.
     * This is a navigation predicate, not proof: reopen the original signed
     * held-out observation, acquisition and live grants before enrollment. */
    fun legacyPending(row:JSONObject,profile:String,sourcePriority:Boolean,future:Boolean):Boolean{
        val observed=row.optJSONObject("neutralVisualObservation")?:return false
        return profile in setOf("E01","E02")&&!sourcePriority&&future&&row.optString("profile")==profile&&
            row.optBoolean("initialPreparation")&&row.optString("phase")=="complete"&&
            row.optBoolean("localFutureEnabled")&&p.uuid.matches(row.optString("id"))&&p.sha.matches(row.optString("nativeJob"))&&
            row.optBoolean("candidateRetainedAsNumericalParent")&&observed.optString("schema")=="nexus.initial-public-visual-observation/1"&&
            observed.optBoolean("localReconstructionNonRegression")&&observed.optBoolean("wholeCompositionAndNativeDetail")&&
            observed.opt("activationAuthorized")==false&&observed.opt("generalArtisticQualityEstablished")==false&&
            observed.opt("semanticIdentityEstablished")==false&&!row.has("neutralVisualInitialProduction")&&!row.has("neutralVisualProductionIntent")&&
            p.sha.matches(observed.optString("candidate"))&&p.sha.matches(observed.optString("revision"))
    }
    /** Recover the same committed migration intent if its WorkManager
     * enrollment was interrupted. A terminal failure never re-enters. */
    fun retainedPending(row:JSONObject,profile:String,sourcePriority:Boolean,future:Boolean):Boolean{
        val intent=row.optJSONObject("neutralVisualProductionIntent")?:return false
        val proof=row.optJSONObject("neutralVisualObservation")?:return false
        return profile in setOf("E01","E02")&&!sourcePriority&&future&&row.optString("profile")==profile&&
            row.optBoolean("initialPreparation")&&row.optString("phase")=="testing"&&row.optBoolean("localFutureEnabled")&&
            !row.has("neutralVisualInitialProduction")&&row.optBoolean("candidateRetainedAsNumericalParent")&&
            p.sha.matches(row.optString("nativeJob"))&&p.sha.matches(proof.optString("candidate"))&&
            intent.optString("schema")==SCHEMA&&intent.optString("job")==row.optString("nativeJob")&&
            intent.optString("candidate")==proof.optString("candidate")&&intent.optString("numericalObservation")==p.digest(proof)
    }
    fun seed(job:String,candidate:String,observation:String):String{
        require(listOf(job,candidate,observation).all(p.sha::matches))
        return p.digest("$SCHEMA/$job/$candidate/$observation")
    }
    /** Freeze the actual acquired head, grid, and continuous plan before
     * the first native window. A later source revision cannot silently
     * change the initial trial's construction or work address. */
    fun request(job:String,profile:String,candidate:String,revision:String,observation:String,head:String,width:Int,height:Int,packed:Boolean,plan:JSONObject):JSONObject{
        require(profile in setOf("E01","E02")&&listOf(job,candidate,revision,observation).all(p.sha::matches)&&head.isNotBlank()&&width>0&&height>0)
        require(plan.getString("schema")=="nexus.artwork-five-phases/1"&&plan.getString("creationProtocol")=="continuous/1"&&
            plan.isNull("preference")&&!plan.has("preferenceObservation"))
        return JSONObject().put("schema","nexus.first-private-visual-request/1").put("job",job).put("profile",profile)
            .put("candidate",candidate).put("revision",revision).put("numericalObservation",observation).put("head",head)
            .put("width",width).put("height",height).put("packedTexture",packed).put("seed",seed(job,candidate,observation)).put("plan",p.copy(plan))
    }
    fun observe(job:String,profile:String,candidate:String,revision:String,observation:String,work:String,request:JSONObject,receipt:JSONObject):JSONObject{
        require(profile in setOf("E01","E02")&&listOf(job,candidate,revision,observation,work).all(p.sha::matches))
        require(p.same(request,NexusFirstVisualProductionProof.request(job,profile,candidate,revision,observation,request.getString("head"),request.getInt("width"),
            request.getInt("height"),request.getBoolean("packedTexture"),request.getJSONObject("plan"))))
        require(receipt.getString("initialPrivateProduction")==SCHEMA&&receipt.getString("privateArtworkReviewJob")==job&&
            receipt.getString("executable")==candidate&&receipt.getString("revision")==revision&&receipt.getString("canvasWork")==work&&
            receipt.getString("seed")==p.digest(seed(job,candidate,observation))&&receipt.getString("brief").isEmpty()&&
            receipt.getJSONArray("rules").length()==0&&!receipt.has("artworkOwnerReferenceRoster")&&!receipt.has("artworkRawWinner")&&
            receipt.getString("artworkCreationProtocol")=="continuous/1"&&receipt.getString("artisticAcceptance")=="unreviewed"&&
            receipt.getString(NexusArtworkCoherence.FIELD)==NexusArtworkCoherence.SCHEMA&&
            NexusCanvasProjection.transfer(receipt)==NexusCanvasProjection.LINEAR)
        val plan=receipt.getJSONObject("artworkPlan")
        require(p.same(plan,request.getJSONObject("plan"))&&receipt.getString("artworkHead")==request.getString("head")&&
            receipt.getInt("width")==request.getInt("width")&&receipt.getInt("height")==request.getInt("height"))
        val phases=receipt.getJSONArray("artworkPhases");val expected=NexusArtworkPlan.Phase.entries
        require(phases.length()==expected.size)
        var prior: String?=null
        for(i in expected.indices){
            val row=phases.getJSONObject(i);val raster=row.getString("rasterSha256")
            require(row.getString("phase")==expected[i].wire&&p.sha.matches(raster)&&row.optJSONObject("construction")!=null)
            if(i>0){
                val parent=row.getString("parentRasterSha256");val state=row.getString("state")
                require(p.sha.matches(parent)&&state in setOf("constructed","retained-preceding-state"))
                // The Foundation may be projected to full-resolution before
                // Identity, but later phases share the exact same raster.
                if(i>1)require(parent==prior)
                if(state=="retained-preceding-state")require(raster==parent)
            }
            prior=raster
        }
        val audit=receipt.getJSONObject("artworkFullRaster")
        val width=receipt.getInt("width");val height=receipt.getInt("height")
        val pixels=Math.multiplyExact(width.toLong(),height.toLong());val visible=audit.getLong("visible")
        require(width>0&&height>0&&audit.getInt("width")==width&&audit.getInt("height")==height&&
            audit.getLong("pixels")==pixels&&visible in 1..pixels&&audit.getString("rgbaSha256")==prior&&
            p.sha.matches(receipt.getString("encodedSha256")))
        return JSONObject().put("schema",SCHEMA).put("job",job).put("profile",profile).put("candidate",candidate).put("revision",revision)
            .put("numericalObservation",observation).put("work",work).put("request",p.copy(request)).put("receiptDigest",p.digest(receipt)).put("encodedSha256",receipt.getString("encodedSha256"))
            .put("width",width).put("height",height).put("rasterSha256",prior).put("visiblePixels",visible)
            .put("continuousNativeOriginalReopened",true).put("independentArtisticAcceptance",false).put("generalArtisticQualityEstablished",false)
            .put("semanticIdentityEstablished",false).put("activationAuthorized",false).put("published",false)
    }
}
