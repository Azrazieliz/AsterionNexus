package com.ailm.android.runtime

import org.json.JSONArray
import org.json.JSONObject

/** A correction can precede the last required tag. Only an explicit, complete
 * identity decision may wait for that tag. A model observation, a similar
 * filename, or the same catalogue id never creates an authorization. */
internal object ReviewedArtworkRoute {
    data class Subject(val index: Int, val id: String, val name: String,
                       val series: String, val title: String, val prominence: Double)
    data class Decision(val key: String, val subjects: List<Subject>,val originalCharacter:Boolean=false) {
        fun encode() = JSONObject().put("key",key).put("originalCharacter",originalCharacter).put("subjects",JSONArray().apply {
            for (s in subjects) put(JSONArray(listOf(s.index,s.id,s.name,s.series,s.title,s.prominence)))
        })

        fun plan() = AutomationPathPolicy.plan(subjects.map {
            ResolvedCharacterPathInput(it.index,it.prominence,it.name,it.series,it.title)
        },originalCharacter=originalCharacter)
    }

    fun approved(key: String, workflow: Map<String,*>, current: Map<Int,String>): Decision? {
        if (workflow["accepted"] != true || workflow["manual_correction"] != true ||
            workflow["all_subjects_resolved"] != true || workflow["queued_for_review"] != false) return null
        if(workflow["original_character"]==true&&current.isEmpty()&&key.isNotBlank())return Decision(key,emptyList(),true)
        val rows = workflow["resolved_characters"] as? List<*> ?: return null
        val subjects = rows.map {
            val row = it as? Map<*,*> ?: return null
            Subject((row["subject_index"] as? Number)?.toInt() ?: return null,
                row["character_id"] as? String ?: return null, row["canonical_name"] as? String ?: return null,
                row["series_code"] as? String ?: return null, row["series_name"] as? String ?: return null,
                (row["prominence"] as? Number)?.toDouble() ?: return null)
        }
        return checked(key,subjects,current)
    }

    fun read(value: JSONObject, expected: String, current: Map<Int,String>): Decision? {
        if (value.optString("key") != expected) return null
        val rows = value.optJSONArray("subjects") ?: return null
        if(value.optBoolean("originalCharacter"))return Decision(expected,emptyList(),true).takeIf{rows.length()==0&&current.isEmpty()&&expected.isNotBlank()}
        return try {
            checked(expected,List(rows.length()) { i ->
                val row = rows.getJSONArray(i)
                Subject(row.getInt(0),row.getString(1),row.getString(2),row.getString(3),row.getString(4),row.getDouble(5))
            },current)
        } catch (_: org.json.JSONException) { null }
    }

    private fun checked(key:String, subjects:List<Subject>, current:Map<Int,String>):Decision? {
        if (key.isBlank() || subjects.isEmpty() || subjects.size != current.size ||
            subjects.associate { it.index to it.id } != current ||
            subjects.any { it.index < 0 || it.prominence !in 0.0..1.0 ||
                listOf(it.id,it.name,it.series,it.title).any(String::isBlank) }) return null
        return Decision(key,subjects.sortedBy { it.index })
    }
}
