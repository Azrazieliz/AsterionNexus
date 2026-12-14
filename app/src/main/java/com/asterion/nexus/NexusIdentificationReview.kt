package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** A complete, independent visible-support annotation. The grid spans the
 * original pixel frame, from top left, without clipping uncertain cells.
 * An out-of-roster judgement must be explicitly supplied by the reviewer. */
internal object NexusIdentificationReview {
    const val known="known-appearance"
    const val unknown="unknown-appearance"
    const val multiple="multiple-instances"
    val conditions=setOf(known,unknown,multiple)
    const val guide="Family ⇥ original request ⇥ expected instruction ⇥ known-appearance / unknown-appearance / multiple-instances ⇥ known Character ID or - ⇥ visible grid (rows divided by /) ⇥ filename"

    fun target(condition:String,identity:String,encoded:String):JSONObject{
        val grid=encoded.split('/').map{it.trim()}
        require(grid.size>=2&&grid.first().length>=2&&grid.all{line->
            line.length==grid.first().length&&line.all{it in '0'..'9'||it in 'A'..'Z'}
        }){"Use equal rows of 0 for background, 1–9 or A–Z for separate visible subjects."}
        val labels=grid.flatMap{it.toSet()}.toSet()
        require('0' in labels&&when(condition){
            known->labels.size==2&&identity.isNotBlank()&&identity!="-"
            unknown->labels.size==2&&identity=="-"
            multiple->labels.size>=3&&identity=="-"
            else->false
        }){"Label background plus one known, one unknown, or at least two separate visible subjects."}
        return JSONObject().put("condition",condition).put("identity",identity).put("grid",JSONArray(grid))
    }
    fun verify(rows:JSONArray,edition:JSONObject){
        fun roster(side:String)=edition.getJSONObject(side)
        fun sources(side:String):Set<String>{
            val list=roster(side).getJSONArray("comparisonEvidence")
            return List(list.length()){list.getString(it)}.toSet()
        }
        val excluded=sources("baseline")+sources("candidate")
        val models=roster("candidate").getJSONArray("operators")
        val people=List(models.length()){models.getJSONObject(it).getJSONObject("model").getString("identity")}.toSet()
        val truth=mutableSetOf<String>()
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i)
            require(row.getString("source") !in excluded&&row.getString("imageProjection") !in excluded){
                "An original or its projected image was already used for a Character. Choose a different independent example."
            }
            val target=row.getJSONObject("target")
            if(target.getString("condition")==known)truth.add(target.getString("identity"))
        }
        require(people.size==models.length()&&people.size>=2&&truth==people){
            "The approved roster needs at least two distinct Characters. Include known examples for every one, using their exact IDs."
        }
    }
}
