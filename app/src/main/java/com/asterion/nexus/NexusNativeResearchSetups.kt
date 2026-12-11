package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Reuse exact retained document selections, never infer authority from a target
 * name or collapse distinct grants/signers/calibration scopes. */
internal object NexusNativeResearchSetups {
    private val fields=listOf("grantUri","grantPin","workingName","namespace","revision",
        "keyUri","researchHostKeyUri","dependencies","researchCalibrationUri","researchCalibrationPin")

    fun distinct(rows:List<JSONObject>):List<JSONObject> = rows.asSequence()
        .filter{it.optString("kind")=="research"&&it.optString("id").matches(Regex("[0-9a-f]{64}"))}
        .filter{row->fields.take(7).all{row.optString(it).isNotBlank()}&&row.optJSONArray("dependencies")!=null}
        .sortedByDescending{it.optLong("updated")}
        .distinctBy{row->NexusCorpusProtocol.canonical(JSONArray(fields.map{row.opt(it)?:JSONObject.NULL}))}
        .toList()
}
