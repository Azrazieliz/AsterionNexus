package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Join additive native scene facts without overwriting an authored value.
 * Source authority stays attached to each independent construction, never
 * to the joined object. A physical transport or raster observation uses
 * indexed references and cannot be partially spliced without a native solver.
 */
internal object NexusSpatialThemeComposition {
    private val p = NexusCorpusProtocol
    private val atomicObjects = setOf("physicalScene", "artworkObservation")
    // These are semantic identity rosters, not ordered buffers, trajectories,
    // colour vectors, triangle arrays or arbitrary numeric native state.
    private val identityRosters = setOf("subjects", "entities", "objects", "parts", "characterInstances", "roleBindings")
    private val relationRosters = setOf("relations", "links", "dependencies")
    private fun same(a: Any, b: Any) = p.canonical(a) == p.canonical(b)
    private fun clone(value: Any): Any = when(value) {
        is JSONObject -> JSONObject(value.toString())
        is JSONArray -> JSONArray(value.toString())
        else -> value
    }
    private fun fail(path: String): Nothing = error("Selected Themes have incompatible native facts at $path. Keep the sources and select compatible versions or controls.")
    private fun path(parent: String, key: String) = "$parent/${key.replace("~", "~0").replace("/", "~1")}"
    private fun identity(value: Any): String? {
        val row = value as? JSONObject ?: return null
        // Instance IDs outrank character identity so repeated occurrences
        // of a canonical character cannot silently collapse into one.
        for (key in listOf("id", "instanceId", "objectId", "role", "characterIdentity", "identity", "subject")) {
            val id = row.opt(key) as? String ?: continue
            if(id.isNotBlank()) return "$key:$id"
        }
        return null
    }
    private fun roster(a: JSONArray, b: JSONArray, field: String, path: String): JSONArray {
        if(field in relationRosters) {
            // A relation roster without declared record identity is not a
            // keyed set: appending conflicting hard assertions would be false
            // reconciliation. Explicit relation IDs are checked below.
            if((0 until a.length()).any{identity(a.get(it)) == null} || (0 until b.length()).any{identity(b.get(it)) == null}) fail(path)
        }
        val result = JSONArray(); val seen = linkedMapOf<String, Int>()
        fun add(source: JSONArray) {
            val local = hashSetOf<String>()
            for(i in 0 until source.length()) {
                val row = source.get(i); val key = identity(row) ?: fail(path)
                if(!local.add(key)) fail(path)
                val prior = seen[key]
                if(prior == null) { seen[key] = result.length(); result.put(clone(row)) }
                else {
                    // A shared relation ID must mean the same relation; do
                    // not turn two differing endpoint assertions into one.
                    if(field in relationRosters && !same(result.get(prior), row)) fail(path(path,key))
                    result.put(prior, join(result.get(prior), row, "record", path(path,key)))
                }
            }
        }
        add(a); add(b)
        return result
    }
    private fun join(a: Any, b: Any, field: String, at: String): Any {
        if(same(a,b)) return clone(a)
        if(field in atomicObjects) fail(at)
        return when {
            a is JSONObject && b is JSONObject -> {
                val out = JSONObject(a.toString())
                for(key in b.keys()) {
                    val value = b.get(key)
                    out.put(key, if(out.has(key)) join(out.get(key), value, key, path(at,key)) else clone(value))
                }
                out
            }
            a is JSONArray && b is JSONArray && field in identityRosters + relationRosters -> roster(a,b,field,at)
            // Tags are a semantic set, never a positional list. Preserve
            // the first appearance order and all authored terms exactly.
            a is JSONArray && b is JSONArray && field == "tags" -> {
                val terms = linkedSetOf<String>()
                for(source in listOf(a,b)) for(i in 0 until source.length()) terms.add(source.get(i) as? String ?: fail(at))
                JSONArray(terms.toList())
            }
            else -> fail(at)
        }
    }
    fun selectionWire(selections:Map<String,NexusArtworkPlan.ThemeSelection>)=JSONObject().apply{
        selections.toSortedMap().forEach{(key,value)->put(key,value.wire())}
    }
    fun selections(raw:JSONObject?):Map<String,NexusArtworkPlan.ThemeSelection> = raw?.let{wire->
        wire.keys().asSequence().associateWith{NexusArtworkPlan.ThemeSelection.fromWire(wire.getJSONObject(it))}
    }.orEmpty()
    fun combine(a: JSONObject,b: JSONObject): JSONObject = join(a,b,"scene","") as JSONObject
}
