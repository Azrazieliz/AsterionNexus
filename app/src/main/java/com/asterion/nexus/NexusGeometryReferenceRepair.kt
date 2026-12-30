package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** An actual failed camera observation can nominate a different already-owned
 * signed view in the SAME selected Character. A missing view count alone
 * cannot authorize a download or identify an external catalogue original. */
internal object NexusGeometryReferenceRepair {
    private val p=NexusCorpusProtocol
    private const val SCHEMA="nexus.e03-owned-view-repair/1"
    private const val PAGED="nexus.e03-owned-view-repair/2"
    fun surfaceCount(plan:JSONObject)=if(plan.getString("schema")==PAGED)plan.getInt("surfaceCount")else plan.getJSONArray("previous").length()
    private const val FAILURE="insufficient-measured-and-independently-checked-camera-views"
    private fun rows(a:JSONArray)=List(a.length(),a::getJSONObject)
    private fun source(row:JSONObject)=row.getString("sourceResourceSha256")
    private fun projection(row:JSONObject)=row.getString("projectionSha256")
    private fun usable(row:JSONObject)=row.getJSONObject("camera").optString("state")=="fitted"&&row.optLong("disjointShapeAnchors")>0
    private data class Checked(val selected:List<JSONObject>,val views:List<JSONObject>,val observed:JSONObject,val surfaceCount:Int)
    private fun verifiedViews(studio:JSONObject):Checked?{
        val surface=rows(studio.optJSONArray("canonicalAppearanceReferences")?:return null)
        val witness=studio.optJSONObject("acquiredReferenceFitWitness")?:return null
        if(witness.optString("inputDigest")!=studio.optString("inputDigest")||!p.sha.matches(witness.optString("inputDigest")))return null
        val main=witness.getJSONObject("observed")
        val extras=if(studio.optBoolean("supplementalResourceDeferred"))emptyList() else rows(studio.optJSONArray("supplementalAppearanceReferences")?:JSONArray())
        val supplemental=studio.optJSONObject("supplementalNativeReferenceProof")
        // The retained full attempted observation is separate from the chosen
        // geometry, so a failed page fit cannot silently shrink the roster.
        val observed=if(extras.isNotEmpty()){
            if(supplemental==null||
                supplemental.optString("inputDigest")!=witness.optString("inputDigest")||
                supplemental.optString("object")!=witness.optString("object"))return null
            val proof=supplemental.getJSONObject("observed")
            if(proof.opt("actualRefinementAttempted")!=true||proof.opt("independentGeometryVerified")!=false||
                proof.optInt("sourceCount")!=extras.size||p.canonical(proof.getJSONArray("sourceUses"))!=p.canonical(JSONArray(extras)))return null
            val attempted=main.optJSONObject("supplementalOutcome")?:return null
            if(proof.opt("actualRefinementSelected")!=attempted.opt("selected")||proof.optString("actualRefinementState")!=attempted.optString("state"))return null
            attempted.optJSONObject("observation")?:if(attempted.optBoolean("selected"))main else return null
        }else main
        val selected=surface+extras
        if(selected.size<3||selected.any{!p.sha.matches(it.optString("characterSha256"))}||
            selected.map{it.getString("characterSha256")}.distinct().size!=1||selected.map(::source).distinct().size!=selected.size||
            selected.map(::projection).distinct().size!=selected.size||selected.count{it.optString("sourceRole")=="signed-canonical"}!=1)return null
        if(selected.any{it.optString("sourceRole") !in setOf("signed-canonical","signed-original-reference-custody")})return null
        if(observed.opt("worldCalibrationEstablished")!=false||observed.opt("independentGeometryVerified")!=false)return null
        val views=rows(observed.optJSONArray("views")?:return null).sortedBy{it.getInt("view")}
        if(views.size!=selected.size||views.indices.any{i->views[i].getInt("view")!=i||!p.same(views[i].getJSONObject("source"),selected[i])})return null
        return Checked(selected,views,observed,surface.size)
    }
    fun plan(studio:JSONObject):JSONObject?{
        val (selected,views,observed,surfaceCount)=verifiedViews(studio)?:return null
        val witness=studio.getJSONObject("acquiredReferenceFitWitness")
        if(observed.optString("state")!="original-learned-proposal-retained"||observed.optString("reason")!=FAILURE||views.count(::usable)!=2)return null
        val replace=views.indices.firstOrNull{!usable(views[it])&&selected[it].getString("sourceRole")=="signed-original-reference-custody"}?:return null
        val group=selected.first().getString("characterSha256")
        val alternatives=rows(studio.optJSONArray("referenceCoverageDecisions")?:return null).filter{
            it.optString("characterSha256")==group&&it.opt("usedInFinalReferenceTensor")==false&&
                it.optString("sourceRole")=="signed-original-reference-custody"&&p.sha.matches(it.optString("sourceSha256"))&&p.sha.matches(it.optString("projectionSha256"))&&
                it.optString("decision") in setOf("selected-distinct-view","selected-coverage-improvement","selected-independent-character-view-coverage","lower-measured-coverage","retained-independent-fitting-views")&&
                selected.none{old->source(old)==it.getString("sourceSha256")||projection(old)==it.getString("projectionSha256")}
        }.sortedBy{it.getString("sourceSha256")}
        val replacement=alternatives.firstOrNull()?:return null
        return JSONObject().put("schema",if(surfaceCount==selected.size)SCHEMA else PAGED).apply{if(surfaceCount!=selected.size)put("surfaceCount",surfaceCount)}.put("previous",JSONArray(selected)).put("replace",replace)
            .put("replacementSha",replacement.getString("sourceSha256")).put("replacementProjection",replacement.getString("projectionSha256"))
            .put("witnessSha",p.digest(witness)).put("priorChecked",JSONArray(views.indices.filter{usable(views[it])}))
            .put("externalAcquisition",false).put("canonicalWrite",false).also{validate(it)}
    }
    fun validate(plan:JSONObject){
        val schema=plan.getString("schema")
        require(schema in setOf(SCHEMA,PAGED))
        val fields=setOf("schema","previous","replace","replacementSha","replacementProjection","witnessSha","priorChecked","externalAcquisition","canonicalWrite")
        require(plan.keys().asSequence().toSet()==if(schema==PAGED)fields+"surfaceCount" else fields)
        require(plan.get("externalAcquisition")==false&&plan.get("canonicalWrite")==false)
        val refs=rows(plan.getJSONArray("previous"));val replace=plan.getInt("replace");val checked=plan.getJSONArray("priorChecked")
        require((schema!=PAGED||surfaceCount(plan) in 1 until refs.size)&&refs.size>=3&&replace in refs.indices&&refs[replace].getString("sourceRole")=="signed-original-reference-custody"&&
            refs.map{it.getString("characterSha256")}.distinct().size==1&&refs.count{it.getString("sourceRole")=="signed-canonical"}==1)
        require(listOf("replacementSha","replacementProjection","witnessSha").all{p.sha.matches(plan.getString(it))})
        require(refs.none{source(it)==plan.getString("replacementSha")||projection(it)==plan.getString("replacementProjection")})
        require(checked.length()==2&&(0 until checked.length()).map(checked::getInt).let{it.distinct().size==2&&it.all{n->n in refs.indices&&n!=replace}})
    }
    fun matches(index:Int,actual:JSONObject,plan:JSONObject):Boolean{
        val old=plan.getJSONArray("previous").getJSONObject(index)
        return if(index!=plan.getInt("replace"))p.same(old,actual)else
            actual.getString("sourceRole")=="signed-original-reference-custody"&&actual.getString("characterSha256")==old.getString("characterSha256")&&
                actual.getString("revision")==old.getString("revision")&&actual.getString("namespace")==old.getString("namespace")&&
                source(actual)==plan.getString("replacementSha")&&projection(actual)==plan.getString("replacementProjection")
    }
    /** A different source set is not directly comparable in absolute error.
     * Require new native checked-camera support, a strictly improved real
     * held-out fit against that SAME new roster, and preserve the previously
     * checked cameras. Broader independent shape truth is not established. */
    fun useful(plan:JSONObject,studio:JSONObject):Boolean{
        validate(plan)
        val (selected,views,observation,surfaceSlots)=verifiedViews(studio)?:return false
        if(surfaceSlots!=surfaceCount(plan))return false
        if(plan.getString("schema")==PAGED&&studio.optJSONObject("supplementalNativeReferenceProof")?.getJSONObject("observed")?.optBoolean("actualRefinementSelected")!=true)return false
        if(selected.size!=plan.getJSONArray("previous").length()||selected.indices.any{!matches(it,selected[it],plan)})return false
        val checked=plan.getJSONArray("priorChecked")
        if(!usable(views[plan.getInt("replace")])||(0 until checked.length()).any{!usable(views[checked.getInt(it)])})return false
        fun improved(before:String,after:String):Boolean{
            val a=observation.optDouble(before,Double.NaN);val b=observation.optDouble(after,Double.NaN)
            return a.isFinite()&&b.isFinite()&&a>b&&b>=0
        }
        return observation.optString("state")=="reference-reprojection-improved-candidate"&&
            observation.opt("heldoutViewExcludedFromShapeFit")==true&&observation.opt("exactCrossComponentFaceContactIncidencePreserved")==true&&
            improved("originalFitRmsSigma","fitRmsSigma")&&improved("originalHeldoutRmsSigma","heldoutRmsSigma")
    }
}
