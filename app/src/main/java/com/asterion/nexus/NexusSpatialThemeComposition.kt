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
    private val instanceKeys=listOf("id","instanceId","objectId")
    private val relationKeys=listOf("id","relationId")
    private val endpointFields=setOf("from","to","source","target","subject","object","parent","child","owner","actor","entity","part","instance","subjectId","objectId","entityId","actorId","partId","parentId","childId","sourceId","targetId","relationId","dependsOn","participants","endpoints","members","ports")
    private val directReferenceFields=setOf("parent","child","owner","parentId","childId","subjectId","objectId","instanceId","entityId","actorId","partId","sourceId","targetId","dependsOn")
    private fun identity(value: Any): String?=(value as? JSONObject)?.optString("id")?.takeIf{it.isNotBlank()}
    data class Scoped(val scene:JSONObject,val bindings:JSONArray)
    /** A local label or canonical Character is not a shared occurrence.
     * Only the same exact declared occurrence authority in both signed
     * source constructions names one independently selected joint actor.
     * This is a declared structural correspondence, not validated physics. */
    private fun shared(row:JSONObject):String? {
        val authority=row.optJSONObject("occurrenceAuthority")?:return null
        require(authority.optString("schema")=="asterion.scene-occurrence-authority/1"&&
            listOf("namespace","revision","occurrence").all{authority.opt(it) is String&&authority.getString(it).isNotBlank()}){
            "Invalid declared Theme occurrence authority"
        }
        return "shared-"+p.digest(authority)
    }
    fun scope(scene:JSONObject,pin:JSONObject,version:String,constructionDigest:String):Scoped{
        require(version.isNotBlank()&&p.sha.matches(constructionDigest))
        val source=JSONObject().put("namespace",pin.getString("namespace")).put("revision",pin.getString("revision"))
            .put("version",version).put("constructionDigest",constructionDigest)
        pin.optString("sha256").takeIf{it.isNotBlank()}?.let{source.put("sha256",it)}
        val records=linkedMapOf<String,String>();val declarations=linkedMapOf<String,Set<String>>();val aliases=linkedMapOf<String,MutableSet<String>>();val bindings=JSONArray()
        fun collect(value:Any,at:String,field:String){
            if(field in atomicObjects||field=="occurrenceAuthority")return
            when(value){
                is JSONObject -> for(key in value.keys().asSequence().sorted())collect(value.get(key),path(at,key),key)
                is JSONArray -> for(i in 0 until value.length()){
                    val row=value.get(i);val location=path(at,i.toString())
                    if(field in identityRosters+relationRosters){
                        require(row is JSONObject){"Theme occurrence roster must contain records"}
                        val fields=if(field in relationRosters)relationKeys else instanceKeys
                        val declared=fields.mapNotNull{key->(row.opt(key) as? String)?.takeIf{it.isNotBlank()}}.firstOrNull()
                        val declarationKeys=fields.filter{key->declared!=null&&row.opt(key)==declared}.toSet()
                        val scoped=if(field in identityRosters)shared(row) else null
                        val id=scoped?:("local-"+p.digest(JSONObject().put("source",source).put("location",location).put("id",declared?:JSONObject.NULL)))
                        records[location]=id;declarations[location]=declarationKeys
                        declared?.let{aliases.getOrPut(it){linkedSetOf()}.add(id)}
                        bindings.put(JSONObject().put("location",location).put("sourceId",declared?:JSONObject.NULL).put("id",id))
                    }
                    collect(row,location,"record")
                }
            }
        }
        collect(scene,"","scene")
        fun reference(value:Any):Any=when(value){
            is String->aliases[value]?.let{if(it.size==1)it.single() else fail("ambiguous occurrence endpoint $value")}?:value
            is JSONArray->JSONArray((0 until value.length()).map{reference(value.get(it))})
            is JSONObject->JSONObject().apply{for(key in value.keys())put(key,reference(value.get(key)))}
            else->clone(value)
        }
        fun rewrite(value:Any,at:String,field:String,inRelation:Boolean=false):Any{
            if(field in atomicObjects)return clone(value)
            return when(value){
                is JSONObject->JSONObject().apply{
                    val record=records[at]
                    for(key in value.keys()){
                        val v=value.get(key)
                        put(key,when{
                            record!=null&&key in declarations[at].orEmpty()->record
                            key=="occurrenceAuthority"->clone(v)
                            (inRelation&&key in endpointFields||key in directReferenceFields)->reference(v)
                            else->rewrite(v,path(at,key),key,inRelation)
                        })
                    }
                    if(record!=null)put("id",record)
                }
                is JSONArray->JSONArray((0 until value.length()).map{i->rewrite(value.get(i),path(at,i.toString()),"record",field in relationRosters||inRelation)})
                else->clone(value)
            }
        }
        return Scoped(rewrite(scene,"","scene") as JSONObject,bindings)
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
