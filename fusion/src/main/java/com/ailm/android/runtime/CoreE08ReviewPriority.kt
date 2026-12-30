package com.ailm.android.runtime

import org.json.JSONArray
import org.json.JSONObject

/** Only Review ordering for one actual grouped subject. Correlated regions
 * never multiply confidence. A complete candidate scan can offer an exact
 * reference/Index witness even if some K01 graph comparisons are unavailable. */
object CoreE08ReviewPriority{
    data class Hint(val identity:String,val reviewedRetrieval:Boolean,val agreeingIdentifiedRegions:Int,
                    val unscoredReferenceRegions:Int=0,val independentIndexRegions:Int=0,val indexedReferenceRegions:Int=0){
        fun explanation()=when{
            indexedReferenceRegions>0->"reference geometry and independently authored K07 attributes; calibrated comparison unavailable"
            independentIndexRegions>0 && unscoredReferenceRegions>0->"K07 attributes, reference geometry and reviewed visual contrast; some comparisons unavailable"
            independentIndexRegions>0->"K07 attributes and reviewed visual contrast; linked Character reference unavailable"
            unscoredReferenceRegions>0->"reference geometry and reviewed visual contrast; calibrated comparison unavailable"
            reviewedRetrieval->"alternate viewpoint and reviewed identity evidence"
            agreeingIdentifiedRegions>0->"alternate viewpoint and agreeing identified region"
            else->"alternate viewpoint"
        }
    }
    /** Authenticated host result only, explicitly Review ordering. The
     * proposed identity must already be a genuinely compared candidate of
     * every actual grouped region; no unobserved Character is introduced. */
    fun contextHint(evidence:JSONObject,subjectIndex:Int):String?{
        val body=evidence.optJSONObject("sceneIdentityContext")?:return null
        if(body.optString("schema")!="nexus.e08-reviewed-scene-context/1"||
            body.optString("source")!=evidence.optJSONObject("original")?.optString("sha256")||
            body.opt("reviewOrderingOnly")!=true||body.opt("identityAccepted")!=false||
            body.opt("canonicalWrite")!=false||body.opt("automaticFilingAuthority")!=false)return null
        val proposals=body.optJSONArray("candidates")?:return null
        val candidate=(0 until proposals.length()).mapNotNull(proposals::optJSONObject)
            .singleOrNull{it.optInt("subjectIndex")==subjectIndex}?:return null
        val id=candidate.optString("identity");val leading=candidate.optString("visualLeading")
        if(!id.matches(Regex("CH[0-9]+(?:-[0-9]+)?"))||candidate.opt("reviewOrderingOnly")!=true||
            candidate.opt("identityAccepted")!=false||candidate.opt("confidenceCalibrated")!=false||
            candidate.opt("exclusionAuthority")!=false||candidate.opt("automaticFilingAuthority")!=false||
            candidate.opt("canonicalWrite")!=false)return null
        val held=candidate.optJSONArray("independentAnchorContexts")?:return null
        if(held.length()==0||(0 until held.length()).any{i->
            val row=held.optJSONObject(i);row==null||row.optInt("heldGainSources")<2||
                row.optInt("heldRegressions",-1)!=0||row.optInt("heldConsultedSources")<2
        })return null
        val subject=evidence.optJSONArray("subjects")?.optJSONObject(subjectIndex)?:return null
        if(subject.optString("status")!="ambiguous"||!subject.isNull("identity"))return null
        val members=subject.optJSONArray("members")?:return null
        if(members.length()==0)return null
        for(i in 0 until members.length()){
            val row=members.optJSONObject(i)?:return null
            val ranks=row.optJSONObject("rankSummary")?:return null
            val a=ranks.optJSONObject("best")?:return null;val z=ranks.optJSONObject("runner")?:return null
            if(!row.optBoolean("pageScanComplete")||row.optJSONObject("knownness")?.optBoolean("permitsIdentity")!=true||
                a.optString("status")!="compared-inferred"||z.optString("status")!="compared-inferred"||
                a.optString("identity")!=leading||z.optString("identity")!=id)return null
        }
        val protected=consensus(members)
        return id.takeIf{protected==null||protected.identity==id}
    }
    /** Exact current retained Download source context is image-level only.
     * It never assigns an identity to any depicted subject. */
    fun publicationHint(evidence:JSONObject):String?{
        val row=evidence.optJSONObject("publicationIdentityCandidate")?:return null
        if(row.optString("schema")!="nexus.e08-current-publication-candidate/1"||
            row.optString("source")!=evidence.optJSONObject("original")?.optString("sha256")||
            row.opt("reviewOrderingOnly")!=true||row.opt("sourceLevelOnly")!=true||
            row.opt("identityAccepted")!=false||row.opt("confidenceCalibrated")!=false||
            row.opt("canonicalWrite")!=false||row.opt("automaticFilingAuthority")!=false)return null
        val id=row.optString("identity").takeIf{it.matches(Regex("CH[0-9]+(?:-[0-9]+)?"))}?:return null
        val name=row.optString("name").takeIf{it.isNotBlank()}?:return null
        val series=row.optString("seriesName").takeIf{it.isNotBlank()}?:return null
        return "Download attribution · $name ($id) · $series · "+
            (if(row.optBoolean("knowledgeAssociated"))"compare linked Character reference" else "canonical Character reference pending")+
            " · not visually identified"
    }

    fun cosplayerHint(evidence:JSONObject):String?{
        val row=evidence.optJSONObject("publicationCosplayerCandidate")?:return null
        if(row.optString("schema")!="nexus.e08-current-cosplay-publication-credit/1"||
            row.optString("source")!=evidence.optJSONObject("original")?.optString("sha256")||
            !row.optString("publicationRevision").matches(Regex("[a-f0-9]{64}"))||
            row.opt("sourceLevelOnly")!=true||row.opt("identityAccepted")!=false||
            row.opt("confidenceCalibrated")!=false||row.opt("canonicalWrite")!=false||
            row.opt("automaticFilingAuthority")!=false||row.opt("fictionalCharacterEstablished")!=false)return null
        return row.optString("name").takeIf{it.isNotBlank()}?.let{
            "Download cosplay performer credit · $it · independent of fictional Character recognition"
        }
    }

    /** Exact grounded native group membership, not inferred assignment.
     * A shared region, missing partition or changed subject ID abstains.
     * This permits distinct subject-local Review candidates in one image. */
    fun subjectRegionMap(evidence:JSONObject):Map<Int,Int>{
        if(evidence.optString("interpretation")!="grounded-interpretation")return emptyMap()
        val subjects=evidence.optJSONArray("subjects")?:return emptyMap()
        val learned=evidence.optJSONObject("learnedFeatures")?:return emptyMap()
        val groups=learned.optJSONArray("subjects")?:return emptyMap()
        if(groups.length()!=subjects.length()||learned.optInt("groupCount",-1)!=groups.length())return emptyMap()
        val assigned=linkedMapOf<Int,Int>()
        val conflicted=hashSetOf<Int>();val indices=hashSetOf<Int>()
        for(i in 0 until groups.length()){
            val group=groups.optJSONObject(i)?:return emptyMap()
            val index=group.optInt("subjectIndex",-1)
            val actual=subjects.optJSONObject(index)?:return emptyMap()
            val identity=group.optString("subject")
            if(!indices.add(index)||identity.isBlank()||actual.optString("subject")!=identity)return emptyMap()
            val regions=group.optJSONArray("regions")?:return emptyMap()
            for(j in 0 until regions.length()){
                val region=regions.optInt(j,-1)
                if(region<0)return emptyMap()
                val old=assigned.putIfAbsent(region,index)
                if(old!=null&&old!=index)conflicted.add(region)
            }
        }
        conflicted.forEach{assigned.remove(it)}
        return assigned
    }

    /** Report actual independently calibrated pairwise candidate comparisons,
     * never an invented subject-level or catalogue posterior. A small runner
     * margin can leave identity uncertain even with a large leading score. */
    fun calibratedComparisonHint(evidence:JSONObject,index:Int):String?{
        val proof=evidence.optJSONObject("identityCalibrationReview")?:return null
        if(proof.optString("schema")!="nexus.e08-independent-pairwise-calibration-review/1"||
            proof.optString("source")!=evidence.optJSONObject("original")?.optString("sha256")||
            proof.opt("independent")!=true||proof.opt("catalogPosteriorAvailable")!=false||
            proof.optString("scoreScope")!="binary-pairwise-candidate-compatibility"||
            !proof.optString("evidence").matches(Regex("[a-f0-9]{64}")))return null
        val revision=proof.optString("revision").takeIf{it.isNotBlank()}?:return null
        val subject=evidence.optJSONArray("subjects")?.optJSONObject(index)?:return null
        val members=subject.optJSONArray("members")?:return null
        if(members.length()==0)return null
        val leaders=hashSetOf<String>();val scores=mutableListOf<Double>();val margins=mutableListOf<Double>()
        var complete=true;var missing=0L
        for(i in 0 until members.length()){
            val member=members.optJSONObject(i)?:return null
            val open=member.optJSONObject("openSetHypothesis")?:return null
            if(member.opt("canonical_write")!=false||member.optString("calibration")!=revision||
                open.optString("candidateCalibration")!=revision||open.optString("candidateScoreScope")!=proof.optString("scoreScope")||
                open.opt("catalogPosteriorAvailable")!=false)return null
            val absent=open.optLong("missingCandidateComparisons",-1)
            if(absent<0||absent>Long.MAX_VALUE-missing)return null
            missing=Math.addExact(missing,absent)
            complete=complete&&member.optBoolean("pageScanComplete")&&open.optBoolean("candidateCoverageComplete")&&absent==0L
            val rank=member.optJSONObject("rankSummary")?:return null
            val first=rank.optJSONObject("best")?:continue
            val id=first.optString("identity").takeIf{it.matches(Regex("CH[0-9]+(?:-[0-9]+)?"))}?:return null
            val score=first.optDouble("probability",Double.NaN)
            if(first.optString("status")!="compared-inferred"||!score.isFinite()||score !in 0.0..1.0)return null
            leaders.add(id);scores.add(score)
            rank.optJSONObject("runner")?.let{second->
                val runner=second.optDouble("probability",Double.NaN)
                if(second.optString("status")!="compared-inferred"||!runner.isFinite()||runner !in 0.0..score)return null
                margins.add(score-runner)
            }
        }
        fun pct(v:Double)=String.format(java.util.Locale.ROOT,"%.1f",v*100)
        val state=when(subject.optString("status")){
            "identified-inferred"->"identified under native threshold"
            "unknown-under-calibrated-scope"->"no known match under native threshold"
            "unknown-perceptual-domain"->"outside learned perceptual domain"
            else->"identity uncertain"
        }
        if(scores.isEmpty())return if(!complete)"Comparison evidence incomplete · $state" else null
        val low=scores.minOrNull()!!;val high=scores.maxOrNull()!!
        val range=if(low==high)pct(low)+"%" else pct(low)+"–"+pct(high)+"%"
        val leader=if(leaders.size==1)leaders.single() else "regions disagree"
        return "Calibrated pairwise comparison $range · $leader"+
            (margins.minOrNull()?.let{" · smallest measured lead "+pct(it)+" points"}.orEmpty())+
            (if(complete)"" else " · incomplete comparison coverage ($missing unavailable)")+" · $state"
    }

    fun consensus(members:JSONArray):Hint?{
        if(members.length()==0)return null
        var identity:String?=null
        var reviewHints=0
        var reviewedRetrieval=false
        var identified=0
        var unscored=0
        var index=0
        var indexedReference=0
        for(i in 0 until members.length()){
            val member=members.getJSONObject(i)
            val chosen=if(member.optString("status")=="identified-inferred"&&member.opt("canonical_write")==false&&
                member.optJSONObject("knownness")?.optBoolean("permitsIdentity")==true&&!member.isNull("calibration")){
                identified++
                member.optString("identity").takeIf{it.isNotBlank()}
            }else{
                val view=member.optJSONObject("alternateViewReview")?.takeIf{
                    it.optString("scope")=="review-first-not-identity"&&it.opt("canonicalWrite")==false
                }?:return null
                if(member.optJSONObject("knownness")?.optBoolean("permitsIdentity")!=true)return null
                val basis=view.optString("basis")
                when(member.optString("status")){
                    "ambiguous"->if(basis!="geometry-only"&&basis!="geometry-and-reviewed-retrieval")return null
                    "unresolved"->{
                        // The native decision explicitly distinguishes an
                        // exhaustive candidate scan from scored comparison
                        // coverage. Only its actual review-first witness
                        // can support the unavailable-comparison case.
                        if(member.opt("pageScanComplete")!=true||member.opt("complete")!=false||
                            member.opt("canonical_write")!=false||!member.isNull("identity"))return null
                        when(basis){
                            "unscored-reference-and-reviewed-retrieval"->unscored++
                            "independent-index-and-reviewed-contrast"->index++
                            "reference-geometry-and-signed-index"->indexedReference++
                            else->return null
                        }
                    }
                    else->return null
                }
                reviewHints++
                reviewedRetrieval=reviewedRetrieval||basis in setOf("geometry-and-reviewed-retrieval","unscored-reference-and-reviewed-retrieval","independent-index-and-reviewed-contrast")
                view.optString("identity").takeIf{it.isNotBlank()}
            }?:return null
            if(identity!=null&&identity!=chosen)return null
            identity=chosen
        }
        // Never create another Review for an already fully identified group.
        return identity?.takeIf{reviewHints>0}?.let{Hint(it,reviewedRetrieval,identified,unscored,index,indexedReference)}
    }
}
