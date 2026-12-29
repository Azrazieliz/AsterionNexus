package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Genuine development-only structural observations can select an existing
 * mechanism, never supply a target mesh or sealed teaching sample. */
internal object NexusGeometryLabDiagnosis {
    private val p=NexusCorpusProtocol
    private fun rows(a:JSONArray)= (0 until a.length()).map(a::getJSONObject)
    private fun metric(row:JSONObject):Double{
        val n=row.getLong("opportunities");val count=row.getLong("count")
        require(n>=0&&count in 0..n);return if(n==0L)0.0 else count.toDouble()/n
    }
    private fun metrics(observation:JSONObject):Map<String,Double> =
        rows(observation.optJSONArray("localMeasuredOpportunities")?:JSONArray()).groupBy{it.getString("defect")}
            .mapValues{(_,rows)->rows.maxOf(::metric)}
    private fun actualFamily(defect:String)=when(defect){
        "zero-area-face","unreferenced-vertex","nonmanifold-edge-incidence","unbound-texture-coordinate"->"surface-construction"
        "unweighted-skinned-vertex","out-of-palette-weighted-joint","invalid-skin-weight","world-transform-collapsed-face","default-skin-collapsed-face"->"geometry-reconstruction"
        else->null
    }
    /** Keep one uniquely implicated mechanism. Two tied different families
     * need further independent evidence, not an arbitrary focus. */
    fun select(observation:JSONObject):JSONObject?{
        val candidates=rows(observation.optJSONArray("localDefects")?:JSONArray()).filter{
            actualFamily(it.getString("defect"))==it.getString("family")&&it.getLong("count")>0
        }.sortedWith(compareByDescending<JSONObject>{metric(it)}.thenBy{it.getString("family")}
            .thenBy{it.getInt("node")}.thenBy{it.getInt("primitive")})
        val first=candidates.firstOrNull()?:return null
        if(candidates.any{it.getString("family")!=first.getString("family")&&kotlin.math.abs(metric(it)-metric(first))<=1e-12})return null
        return p.copy(first)
    }
    fun development(trial:NexusGeometryPrivateTrial.Result):JSONObject{
        val receipt=trial.receipt;val identity=receipt.getJSONObject("identity")
        val source=identity.getJSONObject("development");val comparison=receipt.getJSONObject("developmentComparison")
        val actual=receipt.getJSONObject("observation")
        require(source.getString("partition")=="development"&&comparison.getBoolean("developmentOnly")&&!comparison.getBoolean("sourceGeometryFedToProducer")&&
            comparison.getString("sourceSha256")==source.getString("originalSha256")&&comparison.getString("sourceObservationDigest")==p.digest(source.getJSONObject("observation"))&&
            comparison.getString("candidateSha256")==receipt.getString("sha256")&&comparison.getString("candidateObservationDigest")==p.digest(actual))
        val sourceShape=source.getJSONObject("observation").optJSONObject("worldShapeEvidence")
        val actualShape=NexusGeometryShapeReadback.compare(sourceShape,actual.optJSONObject("worldShapeEvidence"))
        val retainedShape=comparison.optJSONObject("shapeFidelity")
        require(if(actualShape==null)retainedShape==null else retainedShape!=null&&p.same(actualShape,retainedShape))
        return JSONObject().put("trial",trial.id).put("sourceSha256",source.getString("originalSha256"))
            .put("seed",identity.getString("seed")).put("sourceObservationDigest",comparison.getString("sourceObservationDigest"))
            .put("candidateSha256",comparison.getString("candidateSha256")).put("candidateObservationDigest",comparison.getString("candidateObservationDigest"))
            .put("comparisonDigest",p.digest(comparison)).put("observation",actual)
            .apply{
                if(sourceShape!=null)put("sourceWorldShapeObserved",true).put("candidateWorldShapeObserved",actualShape!=null)
                actualShape?.let{put("shapeFidelity",it)}
            }
    }
    fun focus(development:JSONObject,parent:JSONObject):JSONObject?{
        val defect=select(development.getJSONObject("observation"))?:return null
        val acquisition=parent.getJSONObject("acquisition")
        return JSONObject().put("schema","e03.source-bound-local-defect-focus/1").put("parentJob",acquisition.getString("job"))
            .put("parentRequest",acquisition.getString("requestDigest")).put("developmentOriginalSha256",development.getString("sourceSha256"))
            .put("developmentObservationSha256",development.getString("sourceObservationDigest")).put("candidateSha256",development.getString("candidateSha256"))
            .put("candidateObservationSha256",development.getString("candidateObservationDigest")).put("developmentComparisonSha256",development.getString("comparisonDigest"))
            .put("localDefect",defect).put("developmentOnly",true).put("sealedUsedForTraining",false).put("independentQualityVerified",false)
    }
    /** Matched normalized local evidence. No triangle count, artistic
     * assumption or raw incomparable role loss becomes a quality score. */
    fun compare(previous:JSONObject?,next:JSONObject,focus:JSONObject?):JSONObject{
        if(previous==null)return JSONObject().put("comparable",false)
            .put("noObservedRegression",!next.optBoolean("sourceWorldShapeObserved")||next.optBoolean("candidateWorldShapeObserved"))
            .put("focusedImprovement",focus==null).put("qualityVerified",false)
        require(previous.getString("sourceSha256")==next.getString("sourceSha256")&&previous.getString("seed")==next.getString("seed")&&
            previous.getString("sourceObservationDigest")==next.getString("sourceObservationDigest"))
        val old=previous.getJSONObject("observation");val new=next.getJSONObject("observation")
        val a=metrics(old);val z=metrics(new)
        val rows=JSONArray();var sameOrBetter=true
        for(k in (a.keys+z.keys).sorted()){
            val before=a[k];val after=z[k]
            if(before!=null&&(after==null||after>before+1e-12)||before==null&&after!=null&&after>0.0)sameOrBetter=false
            rows.put(JSONObject().put("defect",k).put("before",before?:JSONObject.NULL).put("after",after?:JSONObject.NULL))
        }
        // Removing the only actually observed UV/rig/material capability
        // is not a measured improvement merely because fewer defects can
        // now be observed. Counts do not otherwise score creative quality.
        val lost=listOf("uvPrimitives","riggedPrimitives","materialPrimitives","embeddedImages").filter{old.optInt(it)>0&&new.optInt(it)==0}
        val beforeShape=NexusGeometryShapeReadback.errors(previous.optJSONObject("shapeFidelity"))
        val afterShape=NexusGeometryShapeReadback.errors(next.optJSONObject("shapeFidelity"))
        // Actual matched surface distribution guards against replacing a
        // detailed coherent form with a structurally valid but unrelated
        // blob. Missing prior evidence is unknown, never artistic proof.
        val shapeComparable=beforeShape!=null&&afterShape!=null
        val shapeNonRegressing=(!next.optBoolean("sourceWorldShapeObserved")||afterShape!=null)&&
            (beforeShape==null||afterShape!=null&&beforeShape.indices.all{afterShape[it]<=beforeShape[it]+1e-8})
        val shapeImproved=beforeShape!=null&&afterShape!=null&&beforeShape.indices.any{afterShape[it]+1e-8<beforeShape[it]}
        val structuralImproved=a.any{(key,before)->z[key]?.let{it+1e-12<before}==true}
        val focused=focus?.getJSONObject("localDefect")?.getString("defect")
        val improved=if(focused==null)if(shapeComparable)shapeImproved||structuralImproved else true
            else a[focused]?.let{before->z[focused]?.let{after->after+1e-12<before}==true}==true
        return JSONObject().put("comparable",true).put("noObservedRegression",sameOrBetter&&lost.isEmpty()&&shapeNonRegressing)
            .put("focusedImprovement",improved).put("observations",rows).put("lostObservedCapability",JSONArray(lost))
            .put("shapeComparisonAvailable",shapeComparable).put("shapeObservedNonRegression",if(shapeComparable)shapeNonRegressing else JSONObject.NULL)
            .put("shapeObservedImprovement",if(shapeComparable)shapeImproved else JSONObject.NULL).put("qualityVerified",false)
    }
    fun populationIdentity(population:JSONObject):String{
        val actual=rows(population.getJSONArray("items")).sortedBy{it.getString("sha256")}.map{
            JSONObject().put("sha256",it.getString("sha256")).put("preference",it.getDouble("preference"))
        }
        return p.digest(p.canonical(JSONArray(actual)))
    }
}
