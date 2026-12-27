package com.ailm.android.runtime

import org.json.JSONArray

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
