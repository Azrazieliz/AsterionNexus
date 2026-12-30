package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.ln

/** Explicit whole-image or sole-subject owner judgements on exact ordinary
 * visual comparisons. No regional labels are assumed. Subject terms require
 * disjoint observed Character identities on both sides of study/held, so a
 * recurrent illustration of the same Character cannot establish transfer
 * of a variable feature. Scene tags use distinct source-held evidence. */
internal class NexusOrdinaryAttributeContrast {
    private data class Key(val namespace:String,val revision:String,val family:String,val term:String,val scope:String)
    private class Counts(var positives:Long=0,var negatives:Long=0,var positiveHits:Long=0,var negativeHits:Long=0){
        fun add(positive:Boolean,matched:Boolean){
            if(positive){positives=Math.addExact(positives,1L);if(matched)positiveHits=Math.addExact(positiveHits,1L)}
            else{negatives=Math.addExact(negatives,1L);if(matched)negativeHits=Math.addExact(negativeHits,1L)}
        }
        fun merge(other:Counts){positives=Math.addExact(positives,other.positives);negatives=Math.addExact(negatives,other.negatives)
            positiveHits=Math.addExact(positiveHits,other.positiveHits);negativeHits=Math.addExact(negativeHits,other.negativeHits)}
        fun wire()=JSONObject().put("positiveSources",positives).put("negativeSources",negatives)
            .put("positiveMatches",positiveHits).put("negativeMatches",negativeHits)
    }
    private class TermStudy{
        val study=Counts();val heldImage=Counts()
        val studyPositiveIdentities=hashSetOf<String>();val studyNegativeIdentities=hashSetOf<String>()
        val heldByIdentity=linkedMapOf<String,Counts>()
        fun add(identity:String?,positive:Boolean,matched:Boolean,held:Boolean){
            if(!held){
                study.add(positive,matched)
                identity?.let{(if(positive)studyPositiveIdentities else studyNegativeIdentities).add(it)}
            }else if(identity==null)heldImage.add(positive,matched)
            else heldByIdentity.getOrPut(identity){Counts()}.add(positive,matched)
        }
    }
    private val terms=linkedMapOf<Key,TermStudy>()
    private fun isTag(term:String)=term.matches(Regex("[A-Za-z][A-Za-z0-9._:-]*"))&&
        term.takeWhile(Char::isLetter).let{it.isNotBlank()&&it !in setOf("CH","SE","RT")}
    /** Caller admits only current source/motif comparisons and source-alias
     * independent whole-view Review. No missing/unlabelled source enters. */
    fun add(evidence:JSONObject,subjectIdentity:String?,held:Boolean,matched:Boolean,reviews:List<Triple<String,String,Boolean>>){
        val taxonomy=evidence.optJSONObject("taxonomy")?:return
        val namespace=taxonomy.optString("namespace");val revision=taxonomy.optString("revision")
        if(namespace.isBlank()||!NexusCorpusProtocol.sha.matches(revision))return
        val source=evidence.optJSONObject("original")?.optString("sha256")?:return
        if(!NexusCorpusProtocol.sha.matches(source))return
        val sole=evidence.optString("interpretation")=="grounded-interpretation"&&
            evidence.optJSONArray("subjects")?.length()==1&&subjectIdentity?.matches(Regex("CH[0-9]+"))==true
        // Feedback on this learner's own suggested term cannot constitute
        // independent proof of the same source-level motif association.
        val previous=evidence.optJSONObject("ordinaryAttributeCandidates")?.optJSONArray("candidates")
        val prompted=if(previous==null)emptySet()else
            (0 until previous.length()).mapNotNull{previous.optJSONObject(it)?.optString("term")}.toSet()
        for((term,scope,positive) in reviews){
            if(!isTag(term)||term in prompted)continue
            if(scope=="subject"&&!sole||scope !in setOf("image","subject"))continue
            val key=Key(namespace,revision,term.takeWhile(Char::isLetter),term,scope)
            terms.getOrPut(key){TermStudy()}.add(if(scope=="subject")subjectIdentity else null,positive,matched,held)
        }
    }
    fun fit(motif:String):Pair<JSONArray,JSONArray>{
        val results=JSONArray();val statistics=JSONArray()
        for((key,observations) in terms){
            val a=observations.study
            val z=Counts()
            val sp=observations.studyPositiveIdentities.size;val sn=observations.studyNegativeIdentities.size
            var hp=0;var hn=0
            if(key.scope=="subject"){
                for((id,held) in observations.heldByIdentity){
                    if(id in observations.studyPositiveIdentities||id in observations.studyNegativeIdentities)continue
                    z.merge(held)
                    if(held.positives>0)hp++
                    if(held.negatives>0)hn++
                }
            }else z.merge(observations.heldImage)
            fun row()=JSONObject().put("taxonomyNamespace",key.namespace).put("taxonomyRevision",key.revision)
                .put("family",key.family).put("term",key.term).put("scope",key.scope).put("motif",motif)
                .put("study",a.wire()).put("held",z.wire())
                .put("studyPositiveCharacterCount",sp).put("studyNegativeCharacterCount",sn)
                .put("heldPositiveCharacterCount",hp).put("heldNegativeCharacterCount",hn)
                .put("identityDisjointHeld",key.scope=="subject")
            statistics.put(row())
            if(a.positives<2||a.negatives<2||a.positiveHits<2||z.positives<2||z.negatives<2||
                z.positiveHits<2||z.negatives-z.negativeHits<2)continue
            if(key.scope=="subject"&&listOf(sp,sn,hp,hn).any{it<2})continue
            val positiveRate=(a.positiveHits+0.5)/(a.positives+1.0)
            val negativeRate=(a.negativeHits+0.5)/(a.negatives+1.0)
            val likelihood=ln(positiveRate/negativeRate)
            val heldLift=z.positiveHits.toDouble()/z.positives-z.negativeHits.toDouble()/z.negatives
            if(!likelihood.isFinite()||likelihood<=0.0||heldLift<=0.0)continue
            results.put(row().put("basis","owner-reviewed-attribute-contrast").put("studyLogLikelihoodRatio",likelihood)
                .put("heldDiscrimination",heldLift).put("heldUsedByFit",false).put("sourceLevelOnly",true)
                .put("semanticLabelEstablished",false).put("confidenceCalibrated",false)
                .put("canonicalWrite",false).put("automaticFilingAuthority",false))
        }
        return results to statistics
    }
}
