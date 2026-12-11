package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** A retained configuration is an exact capability selection, never a new grant. */
internal object NexusNativeAcquisitionSetups {
    private val source=listOf("kind","grantUri","grantPin","workingName","namespace","revision","job","keyUri","dependencies")
    private val creator=listOf("creatorGrantUri","creatorGrantPin","creatorKeyUri","reviewerUri")

    fun distinct(rows:List<JSONObject>):List<JSONObject> = rows.asSequence()
        .filter{!it.optBoolean("unreadable")&&it.optString("kind") in setOf("acquisition","creator")&&
            it.optString("id").matches(Regex("[0-9a-f]{64}"))&&it.optString("mode")!="cancel"&&
            it.optString("state") !in setOf("cancelled","withdrawn")}
        .filter{row->source.dropLast(1).all{row.optString(it).isNotBlank()}&&row.optJSONArray("dependencies")!=null&&
            (row.optString("kind")!="creator"||creator.all{row.optString(it).isNotBlank()})}
        .sortedByDescending{it.optLong("updated")}
        .distinctBy{row->NexusCorpusProtocol.canonical(JSONArray((source+creator).map{row.opt(it)?:JSONObject.NULL}))}
        .toList()
}
