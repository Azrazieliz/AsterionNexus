package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Provisional local contrast only. The existing acquired raw field is
 * distinct from signed whole-subject features. Preserve actual region
 * bounds, original, model, reviewed support and scope; never a mask,
 * positive/negative label, identity, preference vote or accepted taxonomy. */
internal object NexusRawAttributeEvidence {
    private val p=NexusCorpusProtocol
    const val SCHEMA="nexus.core-provisional-local-attribute-evidence/1"
    private const val MODEL="asterion.e08-reviewed-spatial-contrast/1"
    private fun array(v:JSONArray?)=if(v==null)emptyList() else (0 until v.length()).mapNotNull{v.optJSONObject(it)}
    private fun family(term:String)=Regex("^[A-Za-z]+").find(term)?.value?.takeUnless{it in setOf("CH","SE")}
    fun unresolved(evidence:JSONObject,aperture:String?=null):Set<String>{
        if(evidence.optString("interpretation")!="grounded-interpretation")return emptySet()
        val unresolved=linkedSetOf<String>();val observed=hashSetOf<String>()
        for(subject in array(evidence.optJSONArray("subjects")))for(member in array(subject.optJSONArray("members"))){
            val traversal=member.optJSONObject("characterization")?:continue
            val subjectId=traversal.optString("subject").takeIf(String::isNotBlank)?:continue
            for(row in array(traversal.optJSONArray("rows"))){
                val family=row.optString("family")
                if(row.optString("scope")!="subject"||family.isBlank()||family in setOf("CH","SE"))continue
                val o=row.optJSONObject("observation")?:continue
                if(o.optString("subject")!=subjectId||o.optString("family")!=family||o.optString("visibility")!="visible"||
                    o.optString("applicability")!="applicable"||o.isNull("source")||o.optJSONObject("support")==null)continue
                if(o.optString("status")=="accepted"&&(o.optJSONArray("values")?.length()?:0)>0)observed.add(family)
                else if((aperture==null||aperture==subjectId)&&o.optString("status") in setOf("deferred-review","unsupported"))unresolved.add(family)
            }
        }
        // Raw local regions cannot assign individual subject slots. Do not
        // suggest a family's local cue when another actual subject already
        // supplied accepted evidence for that family in this image.
        return unresolved-observed
    }
    /** Actual native angular evidence only; controls are numerical, not
     * semantic negatives or supervised qualification. */
    fun recurrenceControls(study:JSONObject):Boolean{
        if(study.optString("schema")!="asterion.e08-unlabeled-local-recurrence/1"||
            listOf("semanticLabelEstablished","semanticNoveltyEstablished","semanticNegativeLabels","canonicalWrite","learned").any{study.opt(it)!=false})return false
        val h=study.optJSONObject("hypothesis")?:return study.has("hypothesis")&&study.isNull("hypothesis")
        if(h.opt("heldParticipatedInSelection")!=false||study.opt("heldEncoderUnseenEstablished")!=false||study.opt("familyLocalSegmentationEstablished")!=false)return false
        for(prefix in listOf("discovery","held")){
            val match=h.optDouble(prefix+"Similarity",Double.NaN);val whole=h.optDouble(prefix+"WholeControl",Double.NaN)
            val other=h.optDouble(prefix+"CompetingLocalControl",Double.NaN)
            if(!match.isFinite()||!whole.isFinite()||!other.isFinite()||match<=0.0||match<=whole||match<=other)return false
        }
        return true
    }
    fun qualified(term:JSONObject):Boolean{
        if(!term.optBoolean("eligibleForTentativeRegions")||term.opt("calibrated")!=false||term.opt("canonicalWrite")!=false||
            term.optJSONObject("fitOnlyModeComparison")?.opt("heldLabelsUsed")!=false)return false
        val rows=array(term.optJSONArray("heldLabels"))
        if(rows.size!=2||rows.map{it.opt("positive")}.toSet()!=setOf(true,false))return false
        var improved=false
        for(row in rows){
            val local=row.optDouble("localAgreement",Double.NaN);val whole=row.optDouble("wholeAgreement",Double.NaN)
            if(row.optLong("groups")<=0||row.optLong("observedPixels")<=0||local !in 0.0..1.0||whole !in 0.0..1.0||local<whole)return false
            improved=improved||local>whole
        }
        return improved
    }
    fun eligible(model:JSONObject,families:Set<String>):Map<String,JSONObject>{
        if(model.optString("schema")!=MODEL||model.opt("heldLabelsConsumedByFit")!=false||model.opt("segmentationQualified")!=false||
            model.opt("calibrated")!=false||model.opt("canonicalWrite")!=false||!p.sha.matches(model.optString("edition")))return emptyMap()
        return array(model.optJSONArray("terms")).groupBy{it.optString("term")}.mapNotNull{(term,rows)->
            rows.singleOrNull()?.takeIf{family(term) in families&&qualified(it)}?.let{term to it}
        }.toMap()
    }
    fun currentTerms(eligible:Map<String,JSONObject>,rows:List<JSONObject>,namespace:String,heldEvaluation:JSONArray):Map<String,JSONObject>{
        val heldByTerm=array(heldEvaluation).groupBy{it.optString("term")}
        // Identity context is optional and only from explicit owner Review
        // on this exact subject aperture. It cannot certify transfer.
        val knownIdentities=rows.filter{it.optInt("positive",-1)==1&&it.optString("term").matches(Regex("CH[0-9]+"))}
            .groupBy{Triple(it.optString("source_sha"),it.optString("qualificationGroup"),it.optString("aperture"))}
        return rows.filter{row->row.optString("term") in eligible&&row.optString("scope")=="subject"}
            .groupBy{it.getString("term")}.mapNotNull{(term,allRows)->
                val observed=eligible.getValue(term).optJSONObject("observedSourceGroups")?:return@mapNotNull null
                val sourceRows=allRows.filter{row->val sha=row.optString("source_sha");p.sha.matches(sha)&&
                    observed.optString(sha)==row.optString("qualificationGroup")&&p.sha.matches(row.optString("qualificationGroup"))}
                if(sourceRows.isEmpty()||!sourceRows.map{it.getString("source_sha")}.toSet().containsAll(observed.keys().asSequence().toSet()))return@mapNotNull null
                val pins=sourceRows.mapNotNull{it.optJSONObject("taxonomyTermPin")}
                if(pins.size!=sourceRows.size||pins.any{it.optString("namespace")!=namespace||it.optString("term")!=term||
                    it.optString("family")!=family(term)||it.optString("scope")!="subject"||it.opt("canonicalWrite")!=false||
                    !p.sha.matches(it.optString("semanticDigest"))})return@mapNotNull null
                val semantic=pins.map{it.getString("semanticDigest")}.distinct().singleOrNull()?:return@mapNotNull null
                // Real owner polarity from separate exact source groups;
                // do not rely on the local model's output as supervision.
                fun groups(positive:Int)=sourceRows.filter{it.optInt("positive",-1)==positive}.map{it.optString("qualificationGroup")}.filter(p.sha::matches).toSet()
                if((groups(1)-groups(0)).isEmpty()||(groups(0)-groups(1)).isEmpty())return@mapNotNull null
                val held=heldByTerm[term].orEmpty()
                if(held.isEmpty()||held.any{r->
                    sourceRows.none{it.getString("source_sha")==r.optString("source")&&
                        it.getString("qualificationGroup")==r.optString("qualificationGroup")&&
                        it.optString("aperture")==r.optString("aperture")&&r.opt("positive")==(it.optInt("positive")==1)}
                })return@mapNotNull null
                fun heldGroups(polarity:Boolean)=held.filter{it.opt("positive")==polarity}.map{it.getString("qualificationGroup")}.toSet()
                val hp=heldGroups(true);val hn=heldGroups(false);val excluded=hp+hn
                if((hp-hn).isEmpty()||(hn-hp).isEmpty()||(groups(1)-excluded).isEmpty()||(groups(0)-excluded).isEmpty())return@mapNotNull null
                val summary=array(eligible.getValue(term).getJSONArray("heldLabels"))
                if(summary.any{row->row.getLong("groups")!=(if(row.getBoolean("positive"))hp.size else hn.size).toLong()})return@mapNotNull null
                val fit=(groups(1)+groups(0))-excluded
                val identities=sourceRows.mapNotNull{row->knownIdentities[
                    Triple(row.getString("source_sha"),row.getString("qualificationGroup"),row.optString("aperture"))]
                    ?.map{it.getString("term")}?.distinct()?.singleOrNull()}.toSet()
                term to JSONObject().put("family",family(term)).put("term",term).put("semanticDigest",semantic)
                    .put("scope","subject").put("sourceNamespace",namespace)
                    .put("heldGroupWitness",JSONObject().put("positiveHeld",JSONArray(hp.sorted())).put("negativeHeld",JSONArray(hn.sorted())).put("fit",JSONArray(fit.sorted())))
                    .put("explicitlyReviewedIdentityCount",identities.size).put("crossIdentityGeneralizationEstablished",false)
            }.toMap()
    }
    fun provisional(result:JSONObject,sha:String,bytes:Long,extent:JSONArray,terms:Map<String,JSONObject>,
                    eligible:Map<String,JSONObject>,taxonomy:JSONObject,reviewDigest:String):JSONObject?{
        require(result.getString("schema")=="asterion.e08-raw-aperture-concepts/1"&&result.get("localOnly")==true&&
            result.get("reviewOnly")==true&&result.get("calibrated")==false&&result.get("canonicalWrite")==false&&
            result.get("automaticFilingAuthority")==false&&result.get("subjectSegmentationQualified")==false&&
            result.get("heldLabelsConsumedByFit")==false&&p.sha.matches(reviewDigest)&&
            listOf("edition","rawCheckpointSha256","rawRequestSha256","sourcePayloadSha256").all{p.sha.matches(result.getString(it))})
        val review=result.getJSONArray("tentativeSpatialReview")
        val page=review.getJSONObject(0)
        require(review.length()==1&&page.getString("basis")==MODEL&&page.getString("source")==sha&&p.canonical(page.getJSONArray("sourceExtent"))==p.canonical(extent)&&
            page.get("reviewOnly")==true&&page.get("segmentationQualified")==false&&page.get("calibrated")==false&&page.get("canonicalWrite")==false)
        val out=JSONArray()
        for(row in array(page.getJSONArray("regions"))){
            val term=row.getString("term");val pin=checkNotNull(terms[term]);val learned=checkNotNull(eligible[term])
            require(qualified(learned)&&p.canonical(row.getJSONArray("heldLabels"))==p.canonical(learned.getJSONArray("heldLabels"))&&
                row.get("subjectIdentityEstablished")==false&&row.get("calibrated")==false&&row.getString("kind")=="tentative-reviewed-local-contrast")
            val bounds=row.getJSONArray("sourceBounds")
            val x=bounds.getLong(0);val y=bounds.getLong(1);val w=bounds.getLong(2);val h=bounds.getLong(3)
            require(bounds.length()==4&&x>=0&&y>=0&&w>0&&h>0&&x<=extent.getLong(1)-w&&y<=extent.getLong(0)-h&&
                !(x==0L&&y==0L&&w==extent.getLong(1)&&h==extent.getLong(0))&&
                row.getLong("positiveContrastCells")>0&&row.getDouble("strongestObservedContrast").let{it.isFinite()&&it>0})
            out.put(p.copy(row).put("family",pin.getString("family")).put("termPin",pin).put("semanticLabelEstablished",false)
                .put("ownerConfirmed",false).put("independentlyAccepted",false))
        }
        if(out.length()==0)return null
        return JSONObject().put("schema",SCHEMA).put("sourceSha256",sha).put("sourceBytes",bytes).put("sourceExtent",extent)
            .put("rawEdition",result.getString("edition")).put("rawCheckpointSha256",result.getString("rawCheckpointSha256"))
            .put("rawRequestSha256",result.getString("rawRequestSha256")).put("nativeSourcePayloadSha256",result.getString("sourcePayloadSha256"))
            .put("reviewDigest",reviewDigest).put("taxonomy",taxonomy).put("regions",out)
            .put("qualification","source-group held positive and negative contrast improved same-model whole-image control")
            .put("provisionalOnly",true).put("subjectIdentityEstablished",false).put("segmentationQualified",false)
            .put("canonicalWrite",false).put("automaticFilingAuthority",false).put("learningEvidence",false)
    }
}
