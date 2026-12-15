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
    const val mixed="mixed-roster"
    const val empty="empty-scene"
    const val CHECK="protect-empty-scene-and-mixed-roster"
    val conditions=setOf(known,unknown,multiple)
    val extended=conditions+setOf(mixed,empty)
    const val guide="Family ⇥ original request ⇥ expected instruction ⇥ known-appearance / unknown-appearance / multiple-instances / mixed-roster / empty-scene ⇥ sole known Character ID or - ⇥ visible grid (rows divided by /) ⇥ filename"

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
            mixed->labels.size>=3&&identity.isNotBlank()&&identity!="-"
            empty->labels.size==1&&identity=="-"
            else->false
        }){"Label every visible subject. For a mixed group supply one known ID among unknown subjects. An empty scene has only 0 cells."}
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
        val groupTruth=mutableSetOf<String>()
        var negative=false
        for(i in 0 until rows.length()){
            val row=rows.getJSONObject(i)
            require(row.getString("source") !in excluded&&row.getString("imageProjection") !in excluded){
                "An original or its projected image was already used for a Character. Choose a different independent example."
            }
            val target=row.getJSONObject("target")
            when(target.getString("condition")){
                known->truth.add(target.getString("identity"))
                mixed->groupTruth.add(target.getString("identity"))
                empty->negative=true
            }
        }
        require(people.size==models.length()&&people.size>=2&&truth==people){
            "The approved roster needs at least two distinct Characters. Include known examples for every one, using their exact IDs."
        }
        if(negative||groupTruth.isNotEmpty())require(negative&&groupTruth==people){
            "Include scenes with no subjects and show every approved Character as the only known subject in a mixed group."
        }
    }
}
