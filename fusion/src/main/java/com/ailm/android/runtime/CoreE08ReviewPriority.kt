package com.ailm.android.runtime

import org.json.JSONArray

/** Only a Review ordering hint for one actual grouped subject. Previously
 * every region had to be ambiguous and supply an alternate-view hint; an
 * already independently identified agreeing region incorrectly prevented a
 * useful whole-subject suggestion. Conflicts or missing regions still defer. */
object CoreE08ReviewPriority{
    data class Hint(val identity:String,val reviewedRetrieval:Boolean,val agreeingIdentifiedRegions:Int){
        fun explanation()=if(reviewedRetrieval)"alternate viewpoint and reviewed identity evidence" else
            if(agreeingIdentifiedRegions>0)"alternate viewpoint and agreeing identified region" else "alternate viewpoint"
    }
    fun consensus(members:JSONArray):Hint?{
        if(members.length()==0)return null
        var identity:String?=null
        var reviewHints=0
        var reviewedRetrieval=false
        var identified=0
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
                if(member.optString("status")!="ambiguous"||member.optJSONObject("knownness")?.optBoolean("permitsIdentity")!=true)return null
                reviewHints++
                reviewedRetrieval=reviewedRetrieval||view.optString("basis")=="geometry-and-reviewed-retrieval"
                view.optString("identity").takeIf{it.isNotBlank()}
            }?:return null
            if(identity!=null&&identity!=chosen)return null
            identity=chosen
        }
        // Never create another Review for an already fully identified group.
        return identity?.takeIf{reviewHints>0}?.let{Hint(it,reviewedRetrieval,identified)}
    }
}
