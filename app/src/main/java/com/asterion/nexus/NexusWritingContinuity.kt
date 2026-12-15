package com.asterion.nexus

import org.json.JSONObject
import java.text.Normalizer

/** A section older than the ordinary previous-section window. Its actual
 * text comes from the current arm's draft; the independent expected phrase
 * must never be supplied to generation or to the interpreter. */
internal object NexusWritingContinuity {
    const val CONDITION="earlier-continuity"
    const val CHECK="protect-earlier-excerpt-and-exact-recall"
    const val VARIANT="Recall an earlier passage"
    const val ACTION="recall"
    const val GUIDE="For recall use at least four sections. Use recall ⇥ - ⇥ private exact phrase instead of the edit fields. The phrase must occur in the third-to-last section, then on a separate line in the conclusion as Recall: followed by the phrase. Keep the answer out of the directions."
    private fun key(text:String)=Normalizer.normalize(text,Normalizer.Form.NFC).lowercase().filterNot(Char::isWhitespace)

    fun bind(fields:List<String>,plan:JSONObject,truth:JSONObject,directions:List<String>){
        require(fields.size==12&&fields[5]==ACTION&&fields[6]=="-"&&directions.size>=3){GUIDE}
        val phrase=fields[7]
        val secret=key(phrase)
        require(secret.codePointCount(0,secret.length)>=8&&phrase.none{it in "<>=|\t\r\n"}&&
            !secret.startsWith("recall:")&&listOf(1,2,3,4,8,9,10).none{secret in key(fields[it])}&&
            directions.none{secret in key(it)}){
            "Use at least eight non-space characters. Keep the private phrase out of prompts, events and the separate relation control."
        }
        // N sections -> N - 2, one-based. Only the closing passage can
        // access this section as an earlier (not immediately prior) source.
        plan.put("earlierSection",directions.size-1)
        truth.put("recall",phrase)
    }

    /** Do not extend permission to a multi-passage selection, a parent
     * document, or a revision in combination with the recall operation. */
    fun supports(plan:NexusWritingSequence.Plan)=
        plan.parent==null&&plan.section==null&&plan.through==null&&plan.correction.isBlank()&&
            plan.directions.size>=3&&plan.earlier==listOf(plan.directions.size-1)
}
