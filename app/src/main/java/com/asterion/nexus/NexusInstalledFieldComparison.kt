package com.asterion.nexus

import org.json.JSONArray
import org.json.JSONObject

/** Compare only explicitly corresponding installed schema roles. Keep
 * literal identities (including suffix/case), typed nulls, original row
 * locators and both conflicting values. This is diagnostic evidence, never
 * normalization, a canonical merge, or native admission. */
internal class NexusInstalledFieldComparison {
    private val P=NexusCorpusProtocol
    private data class Mapping(val domain:String,val keys:List<String>,val fields:Map<String,String>,val fusion:Boolean)
    private data class Pairing(val fusion:MutableList<JSONObject> = ArrayList(),val knowledge:MutableList<JSONObject> = ArrayList())
    private val mappings=mapOf(
        "fusion_series" to Mapping("series",listOf("series_code"),mapOf("canonicalName" to "canonical_title"),true),
        "knowledge_series" to Mapping("series",listOf("series_code"),mapOf("canonicalName" to "canonical_name"),false),
        "fusion_characters" to Mapping("character",listOf("character_id"),mapOf("canonicalName" to "canonical_name","primarySeries" to "primary_series_code"),true),
        "knowledge_characters" to Mapping("character",listOf("character_id"),mapOf("canonicalName" to "canonical_name","primarySeries" to "primary_series_code"),false),
        "fusion_tags" to Mapping("tag",listOf("tag_id"),mapOf("canonicalName" to "canonical_name","category" to "category","parentTag" to "parent_tag_id"),true),
        "knowledge_tags" to Mapping("tag",listOf("tag_id"),mapOf("canonicalName" to "canonical_name","category" to "category","parentTag" to "parent_tag_id"),false),
        "fusion_character_features" to Mapping("character-feature",listOf("character_id","feature_id"),mapOf("canonicalWeight" to "canonical_weight"),true),
        "knowledge_character_features" to Mapping("character-feature",listOf("character_id","feature_id"),mapOf("canonicalWeight" to "canonical_weight"),false),
        "fusion_character_sheets" to Mapping("character-sheet",listOf("sheet_asset_id"),mapOf("character" to "character_id","sha256" to "sha256"),true),
        "knowledge_character_sheets" to Mapping("character-sheet",listOf("sheet_asset_id"),mapOf("character" to "character_id","sha256" to "sha256"),false)
    )
    private val pairs=java.util.TreeMap<String,Pairing>()
    private val presentTables=HashSet<String>()
    private var retainedBytes=0L
    private var records=0L
    private var finished=false
    fun accept(record:JSONObject){
        require(!finished)
        val table=record.optString("table");val mapping=mappings[table]?:return
        val source=if(mapping.fusion)"Fusion" else "ImportedKnowledge"
        require(record.getString("source")==source)
        if(record.getString("kind")=="table"){require(presentTables.add(table));return}
        if(record.getString("kind")!="row")return
        require(table in presentTables)
        val values=record.getJSONObject("values")
        val identity=JSONArray()
        for(field in mapping.keys){
            val cell=values.getJSONObject(field)
            require(cell.getString("type")=="text"&&!cell.optBoolean("chunked"))
            val value=cell.getString("value");require(value.isNotBlank())
            identity.put(value)
        }
        val index=P.canonical(JSONArray().put(mapping.domain).put(identity))
        val fields=JSONObject()
        for((role,column) in mapping.fields){
            val cell=values.optJSONObject(column)
            fields.put(role,JSONObject().put("column",column).put("cell",cell?:JSONObject.NULL))
        }
        val row=JSONObject().put("source",source).put("table",table).put("tableOrdinal",record.getLong("tableOrdinal"))
            .put("key",record.getJSONArray("key")).put("fields",fields).put("domain",mapping.domain).put("identity",identity)
        // Knowledge feature_kind is retained, not converted to a Fusion
        // feature type. More than one row for a common pair is ambiguous.
        if(table=="knowledge_character_features")row.put("featureKind",values.optJSONObject("feature_kind")?:JSONObject.NULL)
        val extent=P.utf8(P.canonical(row)).size.toLong()
        retainedBytes=Math.addExact(retainedBytes,extent)
        records=Math.addExact(records,1L)
        require(retainedBytes<=128L*1024*1024&&records<=1_000_000L){"Installed comparison exceeds bounded working memory; exact capture not declared complete"}
        val pair=pairs.getOrPut(index){Pairing()}
        (if(mapping.fusion)pair.fusion else pair.knowledge).add(row)
    }
    private fun comparable(cell:JSONObject?):Boolean=
        cell!=null&&!cell.optBoolean("chunked")&&cell.optString("type") in setOf("text","null","real64","integer")&&cell.has("value")
    private fun value(cell:JSONObject)=JSONObject().put("type",cell.getString("type")).put("value",cell.get("value"))
    fun finish(emit:(JSONObject)->Unit):JSONObject{
        require(!finished);finished=true
        var paired=0L;var conflicts=0L;var unpaired=0L;var unresolved=0L;var discrepancies=0L
        for((_,pair) in pairs){
            val sample=(pair.fusion.firstOrNull()?:pair.knowledge.first())
            val domain=sample.getString("domain")
            val sides=mappings.filterValues{it.domain==domain}.keys
            val row=JSONObject().put("domain",domain).put("identity",sample.getJSONArray("identity"))
                .put("fusion",JSONArray(pair.fusion)).put("importedKnowledge",JSONArray(pair.knowledge))
                .put("authoritySelected",false)
            when{
                !presentTables.containsAll(sides)->{unresolved++;row.put("status","counterpart-table-unavailable")}
                pair.fusion.size>1||pair.knowledge.size>1->{unresolved++;row.put("status","ambiguous-source-multiplicity")}
                pair.fusion.isEmpty()||pair.knowledge.isEmpty()->{unpaired++;row.put("status","present-in-one-source")}
                else->{
                    paired++
                    val left=pair.fusion.single().getJSONObject("fields");val right=pair.knowledge.single().getJSONObject("fields")
                    val different=JSONArray();val unknown=JSONArray()
                    for(role in left.keys().asSequence().toList().sorted()){
                        val a=left.getJSONObject(role).optJSONObject("cell");val b=right.getJSONObject(role).optJSONObject("cell")
                        if(!comparable(a)||!comparable(b)){unknown.put(role);continue}
                        if(!P.same(value(checkNotNull(a)),value(checkNotNull(b))))different.put(role)
                    }
                    if(different.length()==0&&unknown.length()==0)continue
                    conflicts=Math.addExact(conflicts,different.length().toLong())
                    if(unknown.length()>0)unresolved++
                    row.put("status",if(different.length()>0)"typed-field-discrepancy" else "comparison-unresolved")
                        .put("differingFields",different).put("unresolvedFields",unknown)
                }
            }
            emit(row);discrepancies++
        }
        return JSONObject().put("schema","nexus-installed-field-comparison/1").put("paired",paired)
            .put("fieldConflicts",conflicts).put("unpaired",unpaired).put("unresolved",unresolved).put("discrepancies",discrepancies)
            .put("mappedTables",JSONArray(mappings.keys.sorted())).put("availableMappedTables",JSONArray(presentTables.sorted()))
            .put("completeSemanticReconciliation",false).put("authoritySelected",false)
    }
}
